package moe.shizuku.manager.worker

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.Backup
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

/** Writes a backup into the chosen folder at the interval chosen in Settings. */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!Backup.hasAccess(applicationContext)) return Result.success()
        // Only the running server knows the grants, so the backup waits for it.
        if (!Shizuku.pingBinder()) return Result.retry()
        val prefs = ShizukuSettings.getLocalPreferences()
        if (runCatching { Backup.write(applicationContext) }.isSuccess) {
            prefs.edit().remove(KEY_TOLD).apply()
            return Result.success()
        }
        // A folder in the cloud may only be away for a moment. Once for each time it stops working.
        if (runAttemptCount >= 2 && !prefs.getBoolean(KEY_TOLD, false)) {
            prefs.edit().putBoolean(KEY_TOLD, true).apply()
            tellFailed()
        }
        return Result.retry()
    }

    @SuppressLint("MissingPermission")
    private fun tellFailed() {
        val context = applicationContext
        val nm = NotificationManagerCompat.from(context)
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(context.getString(R.string.settings_category_backup)).build()
        )
        val text = context.getString(R.string.backup_failed)
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(context.getString(R.string.settings_backup_auto))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // Fails without the notification permission.
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    companion object {
        private const val WORK = "backup"
        private const val CHANNEL = "backup"
        private const val KEY_TOLD = "backup_failure_told"
        private const val NOTIFICATION_ID = 1453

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
