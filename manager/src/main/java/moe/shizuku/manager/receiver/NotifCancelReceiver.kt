package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.utils.ShizukuStateMachine

class NotifCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // As a stop, so that neither the watchdog nor a command on its way brings up what was canceled.
        if (ShizukuStateMachine.isRunning()) ShizukuReceiverStarter.cancel(context) else ShizukuStateMachine.stopByUser()
    }
}
