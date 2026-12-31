package moe.shizuku.manager.utils

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import moe.shizuku.manager.R
import moe.shizuku.manager.service.WatchdogService

/**
 * Why a server started with adb likely died: the system restarts or stops adbd, and the server goes with it.
 * Named only when a signal was seen at the time of death, and kept as the detail of the crash log entry.
 */
enum class DeathCause(val title: Int) {
    USB_DEBUGGING_OFF(R.string.home_check_death_usb_debugging),
    USB_CHANGED(R.string.home_check_death_usb_changed),
    SCREEN_OFF(R.string.home_check_death_screen_off);

    /**
     * The one thing to change on this device, or null when the title says it all.
     *
     * @param usbSwitches see [UsbDefault.switches]. When it is true the home screen has a row of its own for it.
     */
    fun fix(manufacturer: String, sdk: Int, usbSwitches: Boolean?): Int? = when {
        usbSwitches == true && this != USB_DEBUGGING_OFF -> null
        // USB stays as it is when the screen locks, so this is about wireless debugging and the background.
        this == SCREEN_OFF -> R.string.home_check_death_fix_screen_off
        // Auto Blocker came with One UI 6 (Android 14).
        manufacturer.equals("samsung", true) && sdk >= 34 -> R.string.home_check_death_fix_samsung
        this == USB_DEBUGGING_OFF -> null
        manufacturer.lowercase() in XIAOMI -> R.string.home_check_death_fix_xiaomi
        usbSwitches == false -> null
        else -> R.string.home_check_death_fix_usb_config
    }

    companion object {
        /** How long after a USB change or screen off a death still counts as its result. */
        const val WINDOW_MS = 15_000L
        private const val OWN_CHANGE_MS = 2_000L
        private const val USB_STATE = "android.hardware.usb.action.USB_STATE"
        private val XIAOMI = setOf("xiaomi", "redmi", "poco")

        // Uptime of the last event, or a value far in the past. Only known while the app process lives.
        @Volatile private var usbChangedAt = Long.MIN_VALUE / 2
        @Volatile private var screenOffAt = Long.MIN_VALUE / 2
        @Volatile private var usbDebuggingChangedAt = Long.MIN_VALUE / 2
        @Volatile private var ownChangeAt = Long.MIN_VALUE / 2
        @Volatile private var watchedSince = Long.MAX_VALUE / 2

        /** Tsuyu itself is about to switch USB debugging. */
        fun onOwnUsbDebuggingChange() {
            ownChangeAt = SystemClock.elapsedRealtime()
        }

        /**
         * Whether the server ended because someone just switched USB debugging off. Android and manufacturers switch
         * it, too, but hardly while the device is in use. [on] is null where Android hides the setting. Wireless
         * debugging does not count: Android turns that off whenever the Wi-Fi is gone.
         */
        internal fun isTurnedOffByUser(on: Boolean?, inUse: Boolean, now: Long, changedAt: Long): Boolean =
            on != true && inUse && now - changedAt in 0..WINDOW_MS

        fun isTurnedOffByUser(context: Context): Boolean = isTurnedOffByUser(
            SettingsHelper.isUsbOn(context),
            context.getSystemService(PowerManager::class.java).isInteractive &&
                !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked,
            SystemClock.elapsedRealtime(), usbDebuggingChangedAt
        )

        /**
         * [watched] is whether the app process was kept alive up to the death. A cached process gets its
         * broadcasts and the binder death late and together, which would look like a cause.
         */
        fun detect(adb: Boolean, watched: Boolean, adbEnabled: Boolean, now: Long, usbChangedAt: Long, screenOffAt: Long): DeathCause? = when {
            !adb || !watched -> null
            !adbEnabled -> USB_DEBUGGING_OFF
            now - usbChangedAt in 0..WINDOW_MS -> USB_CHANGED
            now - screenOffAt in 0..WINDOW_MS -> SCREEN_OFF
            else -> null
        }

        /** Notes screen off and USB changes from now on. */
        fun watch(context: Context) {
            watchedSince = SystemClock.elapsedRealtime()
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val now = SystemClock.elapsedRealtime()
                    // USB_STATE is sticky: the copy delivered on registration is no change.
                    if (intent.action == Intent.ACTION_SCREEN_OFF) screenOffAt = now
                    else if (!isInitialStickyBroadcast) usbChangedAt = now
                }
            }
            context.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ADB_ENABLED), false,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - ownChangeAt > OWN_CHANGE_MS) usbDebuggingChangedAt = now
                    }
                })
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(USB_STATE) }
            // Both are protected system broadcasts. Below Android 13 the AndroidX helper would demand a
            // permission the manifest removes, so use the plain call there.
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else context.registerReceiver(receiver, filter)
        }

        fun now(context: Context, adb: Boolean): DeathCause? {
            val now = SystemClock.elapsedRealtime()
            return detect(
                adb,
                // Only the watchdog keeps the process alive, and a death right after its start is old news.
                WatchdogService.isRunning() && now - watchedSince > WINDOW_MS,
                // Wireless debugging alone leaves adb_enabled at 0, and Android 17 hides it (always "on" here).
                SettingsHelper.isAdbEnabled(context) || Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1,
                now, usbChangedAt, screenOffAt,
            )
        }

        /**
         * The cause of the last crash, unless the server started or the device rebooted since.
         * With the log off no start is recorded, so an old crash entry says nothing.
         */
        fun last(): DeathCause? = if (!ActivityLog.isEnabled() || ShizukuStateMachine.isRunning()) null else ActivityLog.entries().lastOrNull {
            it.event == ActivityLog.Event.SERVICE_CRASHED || it.event == ActivityLog.Event.SERVICE_STARTED ||
                it.event == ActivityLog.Event.SERVICE_STOPPED || it.event == ActivityLog.Event.DEVICE_BOOT
        }?.takeIf { it.event == ActivityLog.Event.SERVICE_CRASHED }?.let { of(it.detail) }

        fun of(detail: String): DeathCause? = entries.firstOrNull { it.name == detail }
    }
}
