package moe.shizuku.manager.receiver

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import kotlin.concurrent.thread
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UserHandleCompat

/** After an app update the running server still executes the old code, so replace it. */
class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (UserHandleCompat.myUserId() > 0 || !ShizukuSettings.getRestartAfterUpdate()) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        thread {
            try {
                // A running server hands its binder to the new app process shortly after it starts.
                // No binder means no server, and a stopped server stays stopped.
                val deadline = SystemClock.elapsedRealtime() + BINDER_WAIT_MS
                while (!ShizukuStateMachine.isRunning() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(250)
                if (!ShizukuStateMachine.isRunning() || !canStartInBackground(appContext)) return@thread

                ActivityLog.add(ActivityLog.Event.UPDATE_RESTART)
                // The starter kills the old server itself. Both start paths switch to STARTING first,
                // so its death is not taken for a crash.
                ShizukuReceiverStarter.start(appContext, true)
            } finally {
                pendingResult.finish()
            }
        }
    }

    // Without a headless start path the old server keeps running; an error notification would mislead.
    private fun canStartInBackground(context: Context): Boolean = when (ShizukuSettings.getLastLaunchMode()) {
        ShizukuSettings.LaunchMethod.ROOT -> true
        ShizukuSettings.LaunchMethod.ADB ->
            context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED &&
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || EnvironmentUtils.isTelevision() || EnvironmentUtils.getAdbTcpPort() > 0)
        else -> false
    }

    private companion object {
        const val BINDER_WAIT_MS = 8_000L
    }
}
