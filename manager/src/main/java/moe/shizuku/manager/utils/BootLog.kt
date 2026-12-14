package moe.shizuku.manager.utils

import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.receiver.ShizukuReceiverStarter

/**
 * Records the steps of the last automatic start, so the app can show why a start on boot worked or failed.
 * A new boot clears the log. Kept short: one line per step, at most [MAX_ENTRIES].
 */
object BootLog {

    enum class Event { BOOT, ATTEMPT, WAITING_WIFI, PORT_FOUND, STARTED, FAILED }

    data class Entry(val time: Long, val event: Event, val detail: String)

    private const val KEY = "boot_log"
    private const val MAX_ENTRIES = 30

    fun startBoot() {
        ShizukuSettings.getPreferences().edit().remove(KEY).apply()
        add(Event.BOOT, ShizukuStateMachine.currentBoot().toString())
    }

    @Synchronized
    fun add(event: Event, detail: String = "") {
        val current = if (event == Event.BOOT) emptyList() else ofBoot(entries(), ShizukuStateMachine.currentBoot())
        if (!accepts(current.map { it.event }, event)) return
        val lines = raw().lines().filter { it.isNotEmpty() }.takeLast(MAX_ENTRIES - 1)
        val line = "${System.currentTimeMillis()}\t${event.name}\t${detail.replace('\n', ' ').replace('\t', ' ')}"
        ShizukuSettings.getPreferences().edit().putString(KEY, (lines + line).joinToString("\n")).apply()
        when (event) {
            Event.ATTEMPT -> ActivityLog.Event.BOOT_ATTEMPT
            Event.WAITING_WIFI -> ActivityLog.Event.BOOT_WAITING_WIFI
            Event.PORT_FOUND -> ActivityLog.Event.BOOT_PORT
            Event.FAILED -> ActivityLog.Event.BOOT_FAILED
            // The boot and the start are recorded where they happen.
            Event.BOOT, Event.STARTED -> null
        }?.let { ActivityLog.add(it, detail) }
        // Reached once per boot at most, see accepts().
        if (event == Event.FAILED) ShizukuReceiverStarter.remind(ShizukuApplication.appContext)
    }

    /**
     * Only the start after a boot is recorded: the log must begin with [Event.BOOT] and the start must not have
     * finished yet. Later restarts (watchdog, manual) are not automatic boot starts.
     */
    internal fun accepts(current: List<Event>, event: Event) = event == Event.BOOT ||
        (current.firstOrNull() == Event.BOOT && Event.STARTED !in current && Event.FAILED !in current)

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
