package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class NotifRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ShizukuReceiverStarter.updateNotification(
            context,
            ShizukuReceiverStarter.WorkerState.RUNNING,
            intent.getBooleanExtra(ShizukuReceiverStarter.EXTRA_PREPARE_ONLY, false)
        )
    }
}