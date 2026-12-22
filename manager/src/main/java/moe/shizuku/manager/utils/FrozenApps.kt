package moe.shizuku.manager.utils

import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import rikka.shizuku.Tsuyu
import rikka.shizuku.server.ops.HiddenMethod
import rikka.shizuku.server.ops.PackageShim

/**
 * An app that a tool suspended, disabled or hid. Android remembers who suspended or disabled it, so this also
 * works after the tool is gone. The names are "adb", "root" or the package of the tool.
 */
data class FrozenApp(
    val packageName: String,
    val userId: Int,
    val suspendedBy: Set<String> = emptySet(),
    val disabledBy: String? = null,
    /** Disabled in the way that only root and the system can, and undo. */
    val disabledByRoot: Boolean = false,
    val hidden: Boolean = false,
) {
    /** The shell may not show hidden apps, and it only undoes what it can do itself. */
    val needsRoot get() = hidden || disabledByRoot || suspendedBy.any { it != FrozenApps.ADB && it != FrozenApps.UNKNOWN }
}

object FrozenApps {

    const val ADB = "adb"
    const val ROOT = "root"

    /** Before Android 9, nothing says who suspended an app, and everyone who may suspend can lift it. */
    const val UNKNOWN = ""

    // All of the packages takes a while on a phone with many apps.
    private const val LOAD_TIMEOUT_S = 20L

    // Only the lines that parse() reads: all of it is several megabytes on a phone with many apps. By itself
    // dumpsys gives up after ten seconds, and a list cut off there would look complete.
    private const val COMMAND = "dumpsys -t 60 package packages | " +
        "grep -E '^[A-Z]|^  Package \\[|^ *flags=\\[|^ *User [0-9]+:|suspendingPackage=|lastDisabledCaller:'"

    private val PACKAGE = Regex("^ {2}Package \\[(.+?)]")
    private val USER = Regex("^ *User (\\d+):.* installed=true ")
    private val SUSPENDER = Regex("suspendingPackage=(?:<\\d+>)?(\\S+)")
    private val DISABLED = Regex(" enabled=([23])\\b")

    /** Null when no server answers. Not on the main thread. */
    fun load(): List<FrozenApp>? = ServerShell.run("sh", "-c", COMMAND, timeoutSeconds = LOAD_TIMEOUT_S)?.let(::parse)

    /** Undoes everything tools did to the app. Not on the main thread. */
    fun restore(app: FrozenApp) {
        val (name, user) = app.packageName to app.userId
        if (app.hidden) runCatching { Tsuyu.setAppHidden(name, false, user, 0) }
        if (app.disabledBy != null) runCatching { Tsuyu.setAppEnabled(name, true, user, 0) }
        app.suspendedBy.forEach { by -> runCatching { unsuspend(app, by) } }
    }

    // Android keeps a suspension for each name that made it, and only the same name lifts it.
    private fun unsuspend(app: FrozenApp, by: String) {
        val method = PackageShim.SET_SUSPENDED
        val packages = HiddenMethod.asInterface(PackageShim.PACKAGE_MANAGER, ShizukuBinderWrapper(SystemServiceHelper.getSystemService("package")))
        method.callOn(packages, *PackageShim.suspendArgs(
            method.variant(), arrayOf(app.packageName), false, if (by == ADB) PackageShim.SHELL else by, app.userId))
    }

    /**
     * Reads the output of "dumpsys package packages". What Android, its settings or another preinstalled app
     * turned off is left out: that is no leftover, and it can be found where it was turned off.
     */
    internal fun parse(dump: String): List<FrozenApp> {
        val found = ArrayList<FrozenApp>()
        val system = HashSet<String>()
        var name: String? = null
        var app: FrozenApp? = null
        var disabled: String? = null
        var suspended = false
        fun next() {
            app?.let { found += if (suspended && it.suspendedBy.isEmpty()) it.copy(suspendedBy = setOf(UNKNOWN)) else it }
            app = null
            disabled = null
            suspended = false
        }
        for (line in dump.lineSequence()) {
            val start = PACKAGE.find(line)
            when {
                // Updated system apps are listed once more, as they came with the device.
                line.startsWith("Hidden system packages:") -> break
                start != null -> {
                    next()
                    name = start.groupValues[1]
                }
                name == null -> {}
                line.trimStart().startsWith("flags=[") -> if (" SYSTEM " in line) system += name!!
                line.trimStart().startsWith("User ") -> {
                    next()
                    val user = USER.find(line) ?: continue
                    app = FrozenApp(name!!, user.groupValues[1].toInt(), hidden = " hidden=true " in line)
                    disabled = DISABLED.find(line)?.groupValues?.get(1)
                    suspended = " suspended=true " in line
                }
            }
            // Until Android 10 on the line of the user, later on a line of its own.
            app = app?.let { it.copy(suspendedBy = it.suspendedBy + SUSPENDER.findAll(line).map { m -> caller(m.groupValues[1]) }) }
            if (disabled != null && "lastDisabledCaller:" in line)
                app = app?.copy(disabledBy = caller(line.substringAfter("lastDisabledCaller:").trim()), disabledByRoot = disabled == "2")
        }
        next()
        fun isTool(name: String) = name == ADB || name == ROOT || name == UNKNOWN || (name.contains('.') && name !in system)
        return found.map { app ->
            // An app that turned itself off did so on purpose.
            val disabledBy = app.disabledBy?.takeIf { isTool(it) && it != app.packageName }
            app.copy(
                suspendedBy = app.suspendedBy.filterTo(HashSet(), ::isTool),
                disabledBy = disabledBy,
                disabledByRoot = app.disabledByRoot && disabledBy != null,
            )
        }.filter { it.hidden || it.disabledBy != null || it.suspendedBy.isNotEmpty() }
    }

    /** "pm" calls itself "shell:" and the UID, tools use their own package or the UID. */
    private fun caller(name: String) = when (name) {
        "com.android.shell", "shell:2000", "2000" -> ADB
        "root", "shell:0", "0" -> ROOT
        else -> if (name.startsWith("shell:")) ADB else name
    }
}
