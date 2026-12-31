package moe.shizuku.manager.utils

import moe.shizuku.manager.ShizukuSettings

/**
 * Why and when the server was last started without the user, for the status card. Kept in the local
 * preferences, so it does not depend on the activity log. A start by the user forgets it.
 */
object StartReason {

    enum class Reason { BOOT, UPDATE, WATCHDOG, APP, UNRESPONSIVE }

    /** [detail] is the package of the opened app for [Reason.APP]. */
    data class Entry(val reason: Reason, val time: Long, val detail: String)

    private const val KEY = "start_reason"
    private const val KEY_PENDING = "start_reason_pending"

    /** The PID of the server that sent its binder, 0 while unknown. */
    @Volatile
    var serverPid = 0

    private val prefs get() = ShizukuSettings.getLocalPreferences()

    /** A start begins: an automatic one names its [reason], one by the user (null) only forgets the last. */
    fun onStart(reason: Reason? = null, detail: String = "") {
        val edit = prefs.edit().remove(KEY).remove(KEY_PENDING)
        if (reason != null) edit.putString(KEY_PENDING, "${reason.name}\t$detail")
        edit.apply()
        // The trigger is the first entry of the attempt.
        ActivityLog.startBegins()
        when (reason) {
            Reason.WATCHDOG -> ActivityLog.Event.WATCHDOG_RESTART
            Reason.UPDATE -> ActivityLog.Event.UPDATE_RESTART
            Reason.UNRESPONSIVE -> ActivityLog.Event.UNRESPONSIVE
            else -> null
        }?.let { ActivityLog.add(it) }
    }

    /** Whether a start with this [reason] has not come up yet, as it may wait for Wi-Fi. */
    fun isPending(reason: Reason): Boolean = prefs.getString(KEY_PENDING, null)?.startsWith("${reason.name}\t") == true

    /** The start that named its reason brought up no server, so the reason must not stick to another one. */
    fun onFailed() = prefs.edit().remove(KEY_PENDING).apply()

    /** The server came up: a start that named its reason becomes the entry of this server run. */
    fun onRunning() {
        val pending = prefs.getString(KEY_PENDING, null) ?: return
        val edit = prefs.edit().remove(KEY_PENDING)
        run()?.let { edit.putString(KEY, "$it\t${System.currentTimeMillis()}\t$pending") }
        edit.apply()
    }

    /** The automatic start that brought up the server running now, if any. */
    fun current(): Entry? = parse(prefs.getString(KEY, null), run())

    // A PID is unique only within one boot.
    internal fun run(): String? = serverPid.takeIf { it > 0 }?.let { "${ShizukuStateMachine.currentBoot()}/$it" }

    /** The entry stored in [raw], if it belongs to the server run [run]. */
    internal fun parse(raw: String?, run: String?): Entry? {
        val parts = raw?.split('\t', limit = 4) ?: return null
        if (run == null || parts.size < 4 || parts[0] != run) return null
        val reason = runCatching { Reason.valueOf(parts[2]) }.getOrNull() ?: return null
        return Entry(reason, parts[1].toLongOrNull() ?: return null, parts[3])
    }
}
