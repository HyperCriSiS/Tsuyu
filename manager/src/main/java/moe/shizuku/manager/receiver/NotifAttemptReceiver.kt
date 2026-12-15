package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.StartReason
import moe.shizuku.manager.worker.AdbStartWorker

class NotifAttemptReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Root has no worker: run the start again.
        if (ShizukuSettings.getLastLaunchMode() == ShizukuSettings.LaunchMethod.ROOT) ShizukuReceiverStarter.start(context, forceStart = true)
        else {
            StartReason.onStart()
            AdbStartWorker.enqueue(context, prepareOnly = intent.getBooleanExtra(ShizukuReceiverStarter.EXTRA_PREPARE_ONLY, false))
        }
    }
}
