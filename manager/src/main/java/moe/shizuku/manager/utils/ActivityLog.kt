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
        SERVICE_STARTED, SERVICE_STOPPED, SERVICE_CRASHED, WATCHDOG_RESTART, UNRESPONSIVE, PAIRED, PAIRING_FAILED, APP_UPDATED, UPDATE_RESTART,
        UPDATE_FOUND, UPDATE_FAILED,
        REQUEST_ALLOWED, REQUEST_DENIED, ACCESS_GRANTED, ACCESS_REVOKED, ACCESS_REVOKED_UNUSED, APPS_PAUSED, APPS_RESUMED;

        val category: Category
            get() = when (this) {
                DEVICE_BOOT, BOOT_ATTEMPT, BOOT_WAITING_WIFI, BOOT_PORT, BOOT_FAILED -> Category.BOOT
                REQUEST_ALLOWED, REQUEST_DENIED, ACCESS_GRANTED, ACCESS_REVOKED, ACCESS_REVOKED_UNUSED,
                APPS_PAUSED, APPS_RESUMED -> Category.APPS
                else -> Category.SERVICE
            }
    }

    enum class Category { SERVICE, BOOT, APPS }

    data class Entry(val time: Long, val event: Event, val detail: String)

    const val KEY_ENABLED = "activity_log"
    /** Detail of [Event.SERVICE_STOPPED] when the server stopped itself after being idle. */
    const val DETAIL_IDLE = "idle"
    private const val KEY = "activity_log_entries"
    private const val KEY_RUNNING = "activity_log_running"
    private const val KEY_ADB = "activity_log_adb"
    private const val KEY_VERSION = "activity_log_version"
    private const val MAX_ENTRIES = 200

    private val prefs get() = ShizukuSettings.getPreferences()

    fun isEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)

    @Synchronized
    fun add(event: Event, detail: String = "") {
        if (!isEnabled()) return
        val lines = raw().lines().filter { it.isNotEmpty() }.takeLast(MAX_ENTRIES - 1)
        val line = "${System.currentTimeMillis()}\t${event.name}\t${detail.replace('\n', ' ').replace('\t', ' ')}"
        prefs.edit().putString(KEY, (lines + line).joinToString("\n")).apply()
    }

    /** The server cannot survive a reboot, so the next start is new even without a "stopped" entry. */
    fun onBoot() {
        prefs.edit().putBoolean(KEY_RUNNING, false).apply()
        add(Event.DEVICE_BOOT)
    }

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
        if (prefs.getBoolean(KEY_RUNNING, false) == running) return false
        prefs.edit().putBoolean(KEY_RUNNING, running).apply()
        when (state) {
            ShizukuStateMachine.State.RUNNING -> {
                val mode = runCatching { if (Shizuku.getUid() == 0) "root" else "adb" }.getOrDefault("")
                prefs.edit().putBoolean(KEY_ADB, mode == "adb").apply()
                add(Event.SERVICE_STARTED, mode)
            }
            ShizukuStateMachine.State.CRASHED -> add(
                Event.SERVICE_CRASHED,
                runCatching { DeathCause.now(ShizukuApplication.appContext, prefs.getBoolean(KEY_ADB, false)) }.getOrNull()?.name.orEmpty(),
            )
            else -> add(Event.SERVICE_STOPPED, if (ShizukuStateMachine.isIdleStop()) DETAIL_IDLE else "")
        }
        return true
    }

    /** Called on every app start; records the first start after an update. */
    fun onAppStart(version: String) {
        val last = prefs.getString(KEY_VERSION, null)
        if (last == version) return
        prefs.edit().putString(KEY_VERSION, version).apply()
        if (last != null) add(Event.APP_UPDATED, version)
    }

    fun clear() = prefs.edit().remove(KEY).apply()

    fun entries(): List<Entry> = raw().lines().mapNotNull { line ->
        val parts = line.split('\t', limit = 3)
        if (parts.size < 2) return@mapNotNull null
        val time = parts[0].toLongOrNull() ?: return@mapNotNull null
        val event = runCatching { Event.valueOf(parts[1]) }.getOrNull() ?: return@mapNotNull null
        Entry(time, event, parts.getOrElse(2) { "" })
    }

    private fun raw(): String = prefs.getString(KEY, null) ?: ""
}
