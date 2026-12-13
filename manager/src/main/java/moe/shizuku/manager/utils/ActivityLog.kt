package moe.shizuku.manager.utils

import moe.shizuku.manager.ShizukuSettings

/**
 * What Tsuyu did, for the Log tab: starts and stops, start on boot, and access requests and changes.
 * Kept in the settings, at most [MAX_ENTRIES] lines. Recording can be turned off in Settings.
 */
object ActivityLog {

    enum class Event {
        DEVICE_BOOT, BOOT_ATTEMPT, BOOT_WAITING_WIFI, BOOT_PORT, BOOT_FAILED,
        SERVICE_STARTED, SERVICE_STOPPED, SERVICE_CRASHED,
        REQUEST_ALLOWED, REQUEST_DENIED, ACCESS_GRANTED, ACCESS_REVOKED,
    }

    data class Entry(val time: Long, val event: Event, val detail: String)

    const val KEY_ENABLED = "activity_log"
    private const val KEY = "activity_log_entries"
    private const val KEY_RUNNING = "activity_log_running"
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
     * server again on every launch, and sees a stop only while it runs.
     */
    @Synchronized
    fun onServiceState(state: ShizukuStateMachine.State) {
        val running = when (state) {
            ShizukuStateMachine.State.RUNNING -> true
            ShizukuStateMachine.State.STOPPED, ShizukuStateMachine.State.CRASHED -> false
            else -> return
        }
        if (prefs.getBoolean(KEY_RUNNING, false) == running) return
        prefs.edit().putBoolean(KEY_RUNNING, running).apply()
        add(
            when (state) {
                ShizukuStateMachine.State.RUNNING -> Event.SERVICE_STARTED
                ShizukuStateMachine.State.CRASHED -> Event.SERVICE_CRASHED
                else -> Event.SERVICE_STOPPED
            }
        )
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
