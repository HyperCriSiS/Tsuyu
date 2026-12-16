package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import kotlin.concurrent.thread
import moe.shizuku.manager.service.StateTileService

class ManualStopReceiver : AuthenticatedReceiver() {
    override fun onAuthenticated(context: Context, intent: Intent) {
        val applicationId = BuildConfig.APPLICATION_ID
        if (intent.action != "${applicationId}.STOP") return

        // Also without a running server: the stop ends a start that is queued or on its way.
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        thread {
            try {
                StateTileService.switchServer(appContext, false) {}
            } finally {
                pendingResult.finish()
            }
        }
    }
}