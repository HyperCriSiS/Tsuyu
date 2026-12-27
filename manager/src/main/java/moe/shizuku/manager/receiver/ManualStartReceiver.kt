package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.utils.ShizukuStateMachine

class ManualStartReceiver : AuthenticatedReceiver() {
    override fun onAuthenticated(context: Context, intent: Intent) {
        val applicationId = BuildConfig.APPLICATION_ID
        if (intent.action != "${applicationId}.START") return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        thread {
            // Without the binder a start with root would replace a running server.
            ShizukuStateMachine.awaitBinder(BINDER_WAIT_MS)
            ContextCompat.getMainExecutor(appContext).execute {
                ShizukuReceiverStarter.start(appContext)
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val BINDER_WAIT_MS = 3_000L
    }
}
