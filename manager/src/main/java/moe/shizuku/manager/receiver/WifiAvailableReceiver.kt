package moe.shizuku.manager.receiver

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import androidx.work.WorkManager
import kotlin.concurrent.thread
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.worker.AdbStartWorker

/**
 * Called by the system once Wi-Fi is available, even after the process died. A pending start may sit in
 * its retry backoff or in a long delay by then, so it is queued again to run now.
 */
class WifiAvailableReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        runCatching { appContext.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(pendingIntent(appContext)) }
        val prepareOnly = intent.getBooleanExtra(EXTRA_PREPARE_ONLY, false)
        val force = intent.getBooleanExtra(EXTRA_FORCE, false)
        val startId = intent.getStringExtra(EXTRA_START_ID).orEmpty()
        val pendingResult = goAsync()
        thread {
            try {
                val states = WorkManager.getInstance(appContext).getWorkInfosForUniqueWork("adb_start_worker").get().map { it.state }
                if (AdbStartWorker.shouldRestart(states, ShizukuStateMachine.isRunning(), force)) {
                    // Without a new watch: if Android did not list the Wi-Fi that it calls about, this would be called again at once.
                    AdbStartWorker.enqueue(appContext, prepareOnly = prepareOnly, force = force, startId = startId, watchWifi = false)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val REQUEST_CODE = 1450
        private const val EXTRA_PREPARE_ONLY = "prepare_only"
        private const val EXTRA_FORCE = "force"
        private const val EXTRA_START_ID = "start_id"

        // Mutable: the system adds the network to the explicit intent. The same request code replaces an older watch.
        fun pendingIntent(context: Context, prepareOnly: Boolean = false, force: Boolean = false, startId: String = ""): PendingIntent {
            val intent = Intent(context, WifiAvailableReceiver::class.java)
                .putExtra(EXTRA_PREPARE_ONLY, prepareOnly)
                .putExtra(EXTRA_FORCE, force)
                .putExtra(EXTRA_START_ID, startId)
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
        }
    }
}
