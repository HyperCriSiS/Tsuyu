package moe.shizuku.manager.utils

import moe.shizuku.manager.ShizukuSettings

/**
 * Records the steps of the last automatic start, so the app can show why a start on boot worked or failed.
 * A new boot clears the log. Kept short: one line per step, at most [MAX_ENTRIES].
 */
object BootLog {

    // RETRY is a failed attempt that will be repeated, FAILED the end of the start.
    enum class Event { BOOT, ATTEMPT, WAITING_WIFI, PORT_FOUND, STARTED, FAILED, RETRY }

    data class Entry(val time: Long, val event: Event, val detail: String)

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
        if (!accepts(current.map { it.event }, event)) return false
        val line = "${System.currentTimeMillis()}\t${event.name}\t${detail.replace('\n', ' ').replace('\t', ' ')}"
        val lines = trim(raw().lines().filter { it.isNotEmpty() } + line)
        ShizukuSettings.getPreferences().edit().putString(KEY, lines.joinToString("\n")).apply()
        when (event) {
            Event.ATTEMPT -> ActivityLog.Event.BOOT_ATTEMPT
            Event.WAITING_WIFI -> ActivityLog.Event.BOOT_WAITING_WIFI
            Event.PORT_FOUND -> ActivityLog.Event.BOOT_PORT
            Event.FAILED, Event.RETRY -> ActivityLog.Event.BOOT_FAILED
            // The boot and the start are recorded where they happen.
            Event.BOOT, Event.STARTED -> null
        }?.let { ActivityLog.add(it, detail) }
        return true
    }

    /**
     * Only the start after a boot is recorded: the log must begin with [Event.BOOT] and the start must not have
     * finished yet. Later restarts (watchdog, manual) are not automatic boot starts.
     */
    internal fun accepts(current: List<Event>, event: Event) = event == Event.BOOT ||
        (current.firstOrNull() == Event.BOOT && Event.STARTED !in current && Event.FAILED !in current)

    /** Drops the oldest steps, but never the first line: without [Event.BOOT] and its boot count the log would end. */
    internal fun <T> trim(lines: List<T>): List<T> =
        if (lines.size <= MAX_ENTRIES) lines else lines.take(1) + lines.takeLast(MAX_ENTRIES - 1)

    /** A log left over from an earlier boot says nothing about this one: [Event.BOOT] carries the boot count. */
    internal fun ofBoot(entries: List<Entry>, boot: Int) =
        entries.takeIf { it.firstOrNull()?.detail == boot.toString() }.orEmpty()

    fun entries(): List<Entry> = raw().lines().mapNotNull { line ->
        val parts = line.split('\t', limit = 3)
        if (parts.size < 2) return@mapNotNull null
        val time = parts[0].toLongOrNull() ?: return@mapNotNull null
        val event = runCatching { Event.valueOf(parts[1]) }.getOrNull() ?: return@mapNotNull null
        Entry(time, event, parts.getOrElse(2) { "" })
    }

    private fun raw(): String = ShizukuSettings.getPreferences().getString(KEY, null) ?: ""
}
