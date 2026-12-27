package moe.shizuku.manager.utils

import moe.shizuku.manager.ShizukuSettings

/**
 * Records the steps of the last automatic start, so the app can show why a start on boot worked or failed.
 * A new boot clears the log. Kept short: one line per step, at most [MAX_ENTRIES].
 */
object BootLog {

    // RETRY is a failed attempt that will be repeated, FAILED the end of the start.
    enum class Event { BOOT, ATTEMPT, WAITING_WIFI, PORT_FOUND, STARTED, FAILED, RETRY }

    /** [start] is the ID of the start attempt, see [ActivityLog.startId]. Empty in older logs. */
    data class Entry(val time: Long, val event: Event, val detail: String, val start: String = "")

    private const val KEY = "boot_log"
    private const val MAX_ENTRIES = 30

    fun startBoot() {
        ShizukuSettings.getPreferences().edit().remove(KEY).apply()
        add(Event.BOOT, ShizukuStateMachine.currentBoot().toString())
    }

    /** Returns whether the step was recorded, see [accepts]. */
    @Synchronized
    fun add(event: Event, detail: String = ""): Boolean {
        val current = if (event == Event.BOOT) emptyList() else ofBoot(entries(), ShizukuStateMachine.currentBoot())
        if (!accepts(current.map { it.event }, event)) {
            // Not the start on boot. The Log tab still gets the failure of the attempt.
            activityEvent(event, boot = false)?.let { ActivityLog.add(it, detail) }
            return false
        }
        val line = logLine(System.currentTimeMillis(), event.name, detail, if (event == Event.BOOT) "" else ActivityLog.startId)
        val lines = trim(raw().lines().filter { it.isNotEmpty() } + line)
        ShizukuSettings.getPreferences().edit().putString(KEY, lines.joinToString("\n")).apply()
        activityEvent(event, boot = true)?.let { ActivityLog.add(it, detail) }
        return true
    }

    /**
     * What the Log tab gets for a step, null for none. [boot]: the step belongs to the start on boot. A
     * retry is no outcome: the start goes on, and what follows belongs to the same attempt.
     */
    internal fun activityEvent(event: Event, boot: Boolean) = when (event) {
        Event.RETRY -> ActivityLog.Event.START_RETRY
        Event.FAILED -> if (boot) ActivityLog.Event.BOOT_FAILED else ActivityLog.Event.START_FAILED
        Event.ATTEMPT -> ActivityLog.Event.BOOT_ATTEMPT.takeIf { boot }
        Event.WAITING_WIFI -> ActivityLog.Event.BOOT_WAITING_WIFI.takeIf { boot }
        Event.PORT_FOUND -> ActivityLog.Event.BOOT_PORT.takeIf { boot }
        // The boot and the start are recorded where they happen.
        Event.BOOT, Event.STARTED -> null
    }

    /**
     * Only the start after a boot is recorded: the log must begin with [Event.BOOT] and the start must not have
     * finished yet. Later restarts (watchdog, manual) are not automatic boot starts.
     */
    internal fun accepts(current: List<Event>, event: Event) = event == Event.BOOT || isUnderWay(current)

    /** The start on boot has neither worked nor failed for good yet. */
    internal fun isUnderWay(current: List<Event>) =
        current.firstOrNull() == Event.BOOT && Event.STARTED !in current && Event.FAILED !in current

    /** The user ended the start. If that was the one on boot, it has no outcome to show, and a later start is another one. */
    @Synchronized
    fun cancel() {
        if (isUnderWay(entries().map { it.event })) ShizukuSettings.getPreferences().edit().remove(KEY).apply()
    }

    /** Drops the oldest steps, but never the first line: without [Event.BOOT] and its boot count the log would end. */
    internal fun <T> trim(lines: List<T>): List<T> =
        if (lines.size <= MAX_ENTRIES) lines else lines.take(1) + lines.takeLast(MAX_ENTRIES - 1)

    /** A log left over from an earlier boot says nothing about this one: [Event.BOOT] carries the boot count. */
    internal fun ofBoot(entries: List<Entry>, boot: Int) =
        entries.takeIf { it.firstOrNull()?.detail == boot.toString() }.orEmpty()

    fun entries(): List<Entry> = raw().lines().mapNotNull { line ->
        parseLogLine(line) { time, event, detail, start ->
            runCatching { Event.valueOf(event) }.getOrNull()?.let { Entry(time, it, detail, start) }
        }
    }

    private fun raw(): String = ShizukuSettings.getPreferences().getString(KEY, null) ?: ""
}
