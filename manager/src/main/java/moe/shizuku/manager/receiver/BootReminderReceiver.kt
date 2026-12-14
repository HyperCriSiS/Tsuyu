package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.ShizukuSettings

/** Without start on boot nothing brings the server back after a reboot, so remind the user. */
class BootReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        // Start on boot reports its own problems.
        if (!ShizukuSettings.getStartOnBoot(context)) ShizukuReceiverStarter.remind(context)
    }
}
