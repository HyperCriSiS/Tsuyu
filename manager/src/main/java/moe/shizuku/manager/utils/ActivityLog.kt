package moe.shizuku.manager.utils

import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import rikka.shizuku.Shizuku

/**
 * What Tsuyu did, for the Log tab: starts and stops, start on boot, and access requests and changes.
 * Kept in the settings, at most [MAX_ENTRIES] lines. Recording can be turned off in Settings.
 */
object ActivityLog {

    enum class Event {
        DEVICE_BOOT, BOOT_ATTEMPT, BOOT_WAITING_WIFI, BOOT_PORT, BOOT_FAILED,
        START_FAILED, START_RETRY, SERVICE_STARTED, SERVICE_STOPPED, SERVICE_CRASHED, WATCHDOG_RESTART, UNRESPONSIVE, PAIRED, PAIRING_FAILED, APP_UPDATED, UPDATE_RESTART,
        UPDATE_FOUND, UPDATE_FAILED,
        REQUEST_ALLOWED, REQUEST_DENIED, REQUEST_BLOCKED, ACCESS_GRANTED, ACCESS_REVOKED, ACCESS_REVOKED_UNUSED, ACCESS_LOST, APPS_PAUSED, APPS_RESUMED,
        USER_SERVICE_FAILED;

        val category: Category
            get() = when (this) {
                DEVICE_BOOT, BOOT_ATTEMPT, BOOT_WAITING_WIFI, BOOT_PORT, BOOT_FAILED -> Category.BOOT
                REQUEST_ALLOWED, REQUEST_DENIED, REQUEST_BLOCKED, ACCESS_GRANTED, ACCESS_REVOKED, ACCESS_REVOKED_UNUSED, ACCESS_LOST,
                APPS_PAUSED, APPS_RESUMED, USER_SERVICE_FAILED -> Category.APPS
                else -> Category.SERVICE
            }
    }

    enum class Category { SERVICE, BOOT, APPS }

    /** [start] is the ID of the start attempt the entry belongs to, empty for none and in older logs. */
    data class Entry(val time: Long, val event: Event, val detail: String, val start: String = "")

    // What a start attempt records: its trigger, its steps and its outcome.
    private val OF_START = setOf(
        Event.BOOT_ATTEMPT, Event.BOOT_WAITING_WIFI, Event.BOOT_PORT, Event.BOOT_FAILED, Event.START_FAILED, Event.START_RETRY,
        Event.SERVICE_STARTED, Event.WATCHDOG_RESTART, Event.UNRESPONSIVE, Event.UPDATE_RESTART,
    )
    private val ENDS_START = setOf(Event.BOOT_FAILED, Event.START_FAILED, Event.SERVICE_STARTED)

    /** Whether the entry carries the ID of the start going on, and whether it is the outcome that ends it. */
    internal fun ofStart(event: Event) = event in OF_START
    internal fun endsStart(event: Event) = event in ENDS_START

    const val KEY_ENABLED = "activity_log"
    /** Detail of [Event.SERVICE_STOPPED] when the server stopped itself after being idle. */
    const val DETAIL_IDLE = "idle"
    private const val KEY = "activity_log_entries"
    private const val KEY_RUNNING = "activity_log_running"
    private const val KEY_RUN = "activity_log_run"
    private const val KEY_ADB = "activity_log_adb"
    private const val KEY_VERSION = "activity_log_version"
    private const val KEY_START_ID = "activity_log_start_id"
    private const val MAX_ENTRIES = 200

    private val prefs get() = ShizukuSettings.getPreferences()

    fun isEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)

    /**
     * The start attempt going on, empty for none. Its entries here and in [BootLog] carry it, so the log
     * can show one attempt together. A worker that goes on in a new process sets it again.
     */
    @Volatile
    var startId = ""

    /** How the attempt of Tsuyu reached adb, for the entry of the start. Empty for a start from elsewhere. */
    @Volatile
    var startPath = ""

    /** A start begins: every attempt gets its own ID. */
    @Synchronized
    fun startBegins() {
        val id = prefs.getInt(KEY_START_ID, 0) + 1
        prefs.edit().putInt(KEY_START_ID, id).apply()
        startId = id.toString()
        startPath = ""
    }

    @Synchronized
    fun add(event: Event, detail: String = "") {
        val start = if (ofStart(event)) startId else ""
        // The outcome ends the attempt. A retry sets its ID again. The path is used up as well, so a server
        // started outside of Tsuyu later does not show the path of this one.
        if (endsStart(event)) {
            startId = ""
            startPath = ""
        }
        if (!isEnabled()) return
        val lines = raw().lines().filter { it.isNotEmpty() }.takeLast(MAX_ENTRIES - 1)
        val line = logLine(System.currentTimeMillis(), event.name, detail, start)
        prefs.edit().putString(KEY, (lines + line).joinToString("\n")).apply()
    }

    /** Every way to pair notes here how it ended. */
    fun addPairing(success: Boolean, error: Throwable?) =
        if (success) add(Event.PAIRED) else add(Event.PAIRING_FAILED, error?.message ?: error?.javaClass?.simpleName ?: "")

    /** The server cannot survive a reboot, so the next start is new even without a "stopped" entry. */
    fun onBoot() {
        prefs.edit().putBoolean(KEY_RUNNING, false).apply()
        add(Event.DEVICE_BOOT)
    }

    /**
     * Whether the state of the server is news. While the app does not run, one server may end and another one come,
     * which only [run] tells, the server run now as in [StartReason]. [known] is the one from before, null if there is none.
     */
    internal fun isNews(wasRunning: Boolean, running: Boolean, known: String?, run: String?): Boolean =
        running != wasRunning || (running && known != null && run != null && run != known)

    /**
     * Records a start or stop once, however often the app learns about it: the app sees the running
     * server again on every launch, and sees a stop only while it runs. Returns whether this was news.
     */
    @Synchronized
    fun onServiceState(state: ShizukuStateMachine.State): Boolean {
        val running = when (state) {
            ShizukuStateMachine.State.RUNNING -> true
            ShizukuStateMachine.State.STOPPED, ShizukuStateMachine.State.CRASHED -> false
            else -> return false
        }
        val run = if (running) StartReason.run() else null
        val news = isNews(prefs.getBoolean(KEY_RUNNING, false), running, prefs.getString(KEY_RUN, null), run)
        prefs.edit().putBoolean(KEY_RUNNING, running).apply { if (run != null) putString(KEY_RUN, run) }.apply()
        if (!news) return false
        when (state) {
            ShizukuStateMachine.State.RUNNING -> {
                val mode = runCatching { if (Shizuku.getUid() == 0) "root" else "adb" }.getOrDefault("")
                prefs.edit().putBoolean(KEY_ADB, mode == "adb").apply()
                add(Event.SERVICE_STARTED, if (startPath.isNotEmpty()) "$mode $startPath" else mode)
            }
            ShizukuStateMachine.State.CRASHED -> add(
                Event.SERVICE_CRASHED,
                runCatching { DeathCause.now(ShizukuApplication.appContext, prefs.getBoolean(KEY_ADB, false)) }.getOrNull()?.name.orEmpty(),
            )
            else -> add(Event.SERVICE_STOPPED, if (ShizukuStateMachine.isIdleStop()) DETAIL_IDLE else "")
        }
        return true
    }

    /** The running server died during a start that replaces it (after an update, or forced): the next one counts as started. */
    fun onServerReplaced() = prefs.edit().putBoolean(KEY_RUNNING, false).apply()

    /** Called on every app start; records the first start after an update. */
    fun onAppStart(version: String) {
        val last = prefs.getString(KEY_VERSION, null)
        if (last == version) return
        prefs.edit().putString(KEY_VERSION, version).apply()
        if (last != null) add(Event.APP_UPDATED, version)
    }

    fun clear() = prefs.edit().remove(KEY).apply()

    fun entries(): List<Entry> = raw().lines().mapNotNull { line ->
        parseLogLine(line) { time, event, detail, start ->
            runCatching { Event.valueOf(event) }.getOrNull()?.let { Entry(time, it, detail, start) }
        }
    }

    private fun raw(): String = prefs.getString(KEY, null) ?: ""
}

/** One stored line of [ActivityLog] or [BootLog]: time, event, detail and, for an entry of a start attempt, its ID. */
internal fun logLine(time: Long, event: String, detail: String, start: String = ""): String =
    "$time\t$event\t${detail.replace('\n', ' ').replace('\t', ' ')}" + if (start.isEmpty()) "" else "\t$start"

/** Reads a line of [logLine]. Lines from before start IDs existed end after the detail, or after the event. */
internal fun <T> parseLogLine(line: String, entry: (time: Long, event: String, detail: String, start: String) -> T?): T? {
    val parts = line.split('\t', limit = 4)
    if (parts.size < 2) return null
    return entry(parts[0].toLongOrNull() ?: return null, parts[1], parts.getOrElse(2) { "" }, parts.getOrElse(3) { "" })
}
