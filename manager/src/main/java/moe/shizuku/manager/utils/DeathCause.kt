package moe.shizuku.manager.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import moe.shizuku.manager.R

/**
 * Why a server started with adb likely died: the system restarts or stops adbd, and the server goes with it.
 * Named only when a signal was seen at the time of death, and kept as the detail of the crash log entry.
 */
enum class DeathCause(val title: Int) {
    USB_DEBUGGING_OFF(R.string.home_check_death_usb_debugging),
    USB_CHANGED(R.string.home_check_death_usb_changed),
    SCREEN_OFF(R.string.home_check_death_screen_off);

    /** The one setting to change on this device, or null when the title says it all. */
    fun fix(manufacturer: String): Int? = when {
        manufacturer.equals("samsung", true) -> R.string.home_check_death_fix_samsung
        this == USB_DEBUGGING_OFF -> null
        manufacturer.lowercase() in XIAOMI -> R.string.home_check_death_fix_xiaomi
        else -> R.string.home_check_death_fix_usb_config
    }

    companion object {
        /** How long after a USB change or screen off a death still counts as its result. */
        const val WINDOW_MS = 15_000L
        private const val USB_STATE = "android.hardware.usb.action.USB_STATE"
        private val XIAOMI = setOf("xiaomi", "redmi", "poco")

        // Uptime of the last event, or a value far in the past. Only known while the app process lives.
        @Volatile private var usbChangedAt = Long.MIN_VALUE / 2
        @Volatile private var screenOffAt = Long.MIN_VALUE / 2

        fun detect(adb: Boolean, adbEnabled: Boolean, now: Long, usbChangedAt: Long, screenOffAt: Long): DeathCause? = when {
            !adb -> null
            !adbEnabled -> USB_DEBUGGING_OFF
            now - usbChangedAt in 0..WINDOW_MS -> USB_CHANGED
            now - screenOffAt in 0..WINDOW_MS -> SCREEN_OFF
            else -> null
        }

        /** Notes screen off and USB changes from now on. */
        fun watch(context: Context) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val now = SystemClock.elapsedRealtime()
                    // USB_STATE is sticky: the copy delivered on registration is no change.
                    if (intent.action == Intent.ACTION_SCREEN_OFF) screenOffAt = now
                    else if (!isInitialStickyBroadcast) usbChangedAt = now
                }
            }
            ContextCompat.registerReceiver(
                context, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(USB_STATE) },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }

        fun now(context: Context, adb: Boolean): DeathCause? = detect(
            adb,
            Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1,
            SystemClock.elapsedRealtime(), usbChangedAt, screenOffAt,
        )

        /** The cause of the last crash, unless the server started or the device rebooted since. */
        fun last(): DeathCause? = ActivityLog.entries().lastOrNull {
            it.event == ActivityLog.Event.SERVICE_CRASHED || it.event == ActivityLog.Event.SERVICE_STARTED ||
                it.event == ActivityLog.Event.SERVICE_STOPPED || it.event == ActivityLog.Event.DEVICE_BOOT
        }?.takeIf { it.event == ActivityLog.Event.SERVICE_CRASHED }?.let { of(it.detail) }

        fun of(detail: String): DeathCause? = entries.firstOrNull { it.name == detail }
    }
}
