package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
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
        ShizukuReceiverStarter.start(context, prepareOnly = ShizukuSettings.getBootPrepareOnly(), reason = StartReason.Reason.BOOT)
        if(ShizukuSettings.getWatchdog()) WatchdogService.start(context)
    }
}