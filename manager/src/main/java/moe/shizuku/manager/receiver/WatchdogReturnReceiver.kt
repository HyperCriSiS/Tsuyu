package moe.shizuku.manager.receiver

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import android.os.SystemClock
import kotlin.concurrent.thread
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.StartReason

/**
 * After the user turned USB debugging off, and the watchdog with it: turns it on again when the user chose to in the
 * notification. A time also ends with a reboot. Without a choice the watchdog stays off.
 */
class WatchdogReturnReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CHOOSE) return check(context)
        val minutes = intent.getIntExtra(EXTRA_MINUTES, AFTER_REBOOT)
        ShizukuSettings.getLocalPreferences().edit()
            .putInt(KEY_BOOT, ShizukuStateMachine.currentBoot())
            .putLong(KEY_AT, if (minutes == AFTER_REBOOT) Long.MAX_VALUE else SystemClock.elapsedRealtime() + minutes * 60_000L)
            .putBoolean(KEY_START, minutes != AFTER_REBOOT)
            .apply()
        BootReminderReceiver.sync(context)
        check(context)
        WatchdogService.showTurnedOff(context, label(context, minutes))
    }

    companion object {
        const val AFTER_REBOOT = 0
        /** What the notification offers. */
        val CHOICES = listOf(30, 180, AFTER_REBOOT)
        private const val ACTION_CHOOSE = "CHOOSE"
        private const val EXTRA_MINUTES = "minutes"
        private const val KEY_BOOT = "watchdog_return_boot"
        private const val KEY_AT = "watchdog_return_at"
        private const val KEY_START = "watchdog_return_start"

        fun isPending(): Boolean = ShizukuSettings.getLocalPreferences().contains(KEY_AT)

        /** The alarm is gone after a reboot and a force stop, so each start of the process looks as well. */
        fun check(context: Context) {
            val prefs = ShizukuSettings.getLocalPreferences()
            if (!isPending()) return
            val at = prefs.getLong(KEY_AT, 0)
            val rebooted = ShizukuStateMachine.currentBoot() != prefs.getInt(KEY_BOOT, -1)
            if (!isDue(rebooted, SystemClock.elapsedRealtime(), at)) {
                if (at != Long.MAX_VALUE) context.getSystemService(AlarmManager::class.java)
                    .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, alarm(context))
                return
            }
            // After a reboot only start on boot starts the server.
            val start = !rebooted && prefs.getBoolean(KEY_START, false)
            // Forgets the choice, too.
            ShizukuSettings.setWatchdog(context, true)
            BootReminderReceiver.sync(context)
            WatchdogService.cancelTurnedOff(context)
            if (start && ShizukuStateMachine.isDead()) thread {
                ShizukuReceiverStarter.start(context.applicationContext, reason = StartReason.Reason.WATCHDOG)
            }
        }

        internal fun isDue(rebooted: Boolean, now: Long, at: Long): Boolean = rebooted || now >= at

        /** The user decided about the watchdog in another way. */
        @JvmStatic
        fun forget(context: Context) {
            if (!isPending()) return
            ShizukuSettings.getLocalPreferences().edit().remove(KEY_BOOT).remove(KEY_AT).remove(KEY_START).apply()
            context.getSystemService(AlarmManager::class.java).cancel(alarm(context))
        }

        /** After a stop on purpose only the watchdog comes back, not the server. */
        fun onStopByUser() {
            if (isPending()) ShizukuSettings.getLocalPreferences().edit().putBoolean(KEY_START, false).apply()
        }

        private fun alarm(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 0, Intent(context, WatchdogReturnReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        fun choose(context: Context, minutes: Int): PendingIntent = PendingIntent.getBroadcast(
            context, minutes, Intent(context, WatchdogReturnReceiver::class.java).setAction(ACTION_CHOOSE).putExtra(EXTRA_MINUTES, minutes),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        fun label(context: Context, minutes: Int): String {
            if (minutes == AFTER_REBOOT) return context.getString(R.string.watchdog_after_reboot)
            val hours = minutes >= 60
            return RelativeDateTimeFormatter.getInstance(
                ULocale.forLocale(context.resources.configuration.locales[0]), null,
                RelativeDateTimeFormatter.Style.LONG, DisplayContext.CAPITALIZATION_FOR_BEGINNING_OF_SENTENCE
            ).format(
                (if (hours) minutes / 60 else minutes).toDouble(), RelativeDateTimeFormatter.Direction.NEXT,
                if (hours) RelativeDateTimeFormatter.RelativeUnit.HOURS else RelativeDateTimeFormatter.RelativeUnit.MINUTES
            )
        }
    }
}
