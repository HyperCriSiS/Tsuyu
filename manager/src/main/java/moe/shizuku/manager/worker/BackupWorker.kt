package moe.shizuku.manager.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import moe.shizuku.manager.utils.Backup
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

/** Writes a backup into the chosen folder at the interval chosen in Settings. */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!Backup.hasAccess(applicationContext)) return Result.success()
        // Only the running server knows the grants, so the backup waits for it.
        if (!Shizuku.pingBinder()) return Result.retry()
        return if (runCatching { Backup.write(applicationContext) }.isSuccess) Result.success() else Result.retry()
    }

    companion object {
        private const val WORK = "backup"

        /** Starts, changes or stops the periodic backup to match the settings. */
        fun schedule(context: Context) {
            val wm = WorkManager.getInstance(context)
            val days = Backup.intervalDays()
            if (days <= 0) {
                wm.cancelUniqueWork(WORK)
                return
            }
            val request = PeriodicWorkRequestBuilder<BackupWorker>(days.toLong(), TimeUnit.DAYS).build()
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
