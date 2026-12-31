package moe.shizuku.manager.receiver

import moe.shizuku.manager.ktx.setComponentEnabled
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.ShizukuSettings

/**
 * Without start on boot nothing brings the server back after a reboot, so remind the user. It also brings up this
 * process, and with it the watchdog, which waits for the chosen apps.
 */
class BootReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Start on boot reports its own problems. It may hear of the boot after this, and has to find it new then.
        if (ShizukuSettings.getStartOnBoot(context) || !isBoot(intent)) return
        ShizukuSettings.setBootHandled()
        ShizukuReceiverStarter.remind(context)
    }

    companion object {
        /** The settings travel with a backup, the component state does not. */
        fun sync(context: Context, remind: Boolean = ShizukuSettings.getRemindAfterBoot()) = context.packageManager.setComponentEnabled(
            ComponentName(context, BootReminderReceiver::class.java),
            !ShizukuSettings.getStartOnBoot(context) && 
                (remind || ShizukuSettings.getStartOnApp() && ShizukuSettings.getWatchdog() || WatchdogReturnReceiver.isPending())
        )
    }
}
