package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.ShizukuSettings

/** Without start on boot nothing brings the server back after a reboot, so remind the user. */
class BootReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Start on boot reports its own problems. It may hear of the boot after this, and has to find it new then.
        if (ShizukuSettings.getStartOnBoot(context) || !isBoot(intent)) return
        ShizukuSettings.setBootHandled()
        ShizukuReceiverStarter.remind(context)
    }
}
