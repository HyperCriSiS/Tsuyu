package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlin.concurrent.thread
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.BootLog
import moe.shizuku.manager.utils.StartReason

class BootCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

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