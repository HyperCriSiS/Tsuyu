package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.concurrent.thread
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.BootLog
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.StartReason

/**
 * From Android 15 on, an app gets BOOT_COMPLETED again when it is opened after a force stop. That is a boot only if
 * the device restarted since the last one: [count] is how often it has, -1 if unknown, and [handled] the count then.
 */
internal fun isNewBoot(count: Int, handled: Int): Boolean = count < 0 || count != handled

/** Whoever acts on it notes that with [ShizukuSettings.setBootHandled]. */
internal fun isBoot(intent: Intent): Boolean = intent.action == Intent.ACTION_BOOT_COMPLETED &&
    isNewBoot(ShizukuStateMachine.currentBoot(), ShizukuSettings.getHandledBoot())

class BootCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!isBoot(intent)) return
        ShizukuSettings.setBootHandled()

        ActivityLog.onBoot()
        if (ShizukuSettings.getStartOnBoot(context)) BootLog.startBoot()
        // A root start blocks on the shell for longer than a receiver may run, so it runs on its own thread.
        val appContext = context.applicationContext
        thread {
            ShizukuReceiverStarter.start(appContext, prepareOnly = ShizukuSettings.getBootPrepareOnly(), reason = StartReason.Reason.BOOT)
        }
        if(ShizukuSettings.getWatchdog()) WatchdogService.start(context)
    }
}