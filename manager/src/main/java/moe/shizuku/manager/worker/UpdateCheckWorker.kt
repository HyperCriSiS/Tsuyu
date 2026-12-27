package moe.shizuku.manager.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.UpdateHelper
import java.util.concurrent.TimeUnit

/** Looks for updates in the background at the interval chosen in Settings. */
class UpdateCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (UpdateHelper.isCheckForUpdatesEnabled()) UpdateHelper.backgroundCheck()
        return Result.success()
    }

    companion object {
        const val KEY_ENABLED = "update_background"
        const val KEY_INTERVAL = "update_interval"
        const val KEY_INTERVAL_CUSTOM = "update_interval_custom"
        const val CUSTOM = 0
        private const val WORK = "update_check"

        private val prefs get() = ShizukuSettings.getPreferences()

        fun intervalHours(): Int {
            val value = prefs.getInt(KEY_INTERVAL, 24)
            return if (value == CUSTOM) prefs.getInt(KEY_INTERVAL_CUSTOM, 24) else value
        }

        fun isEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, false)

        /** Starts, changes or stops the periodic check to match the settings. */
        fun schedule(context: Context) {
            val wm = WorkManager.getInstance(context)
            if (!isEnabled() || !UpdateHelper.isCheckForUpdatesEnabled()) {
                wm.cancelUniqueWork(WORK)
                return
            }
            val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(intervalHours().toLong(), TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
