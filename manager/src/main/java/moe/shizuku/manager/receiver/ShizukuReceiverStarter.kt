package moe.shizuku.manager.receiver

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.WorkManager
import com.topjohnwu.superuser.Shell
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import moe.shizuku.manager.R
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.ShortcutActivity
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.LaunchMethod
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.BootLog
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.StartReason
import moe.shizuku.manager.utils.UpdateRestart
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.worker.AdbStartWorker

object ShizukuReceiverStarter {

    const val NOTIFICATION_ID = 1447
    const val REMINDER_ID = 1449
    private const val REMINDER_CHANNEL_ID = "start_reminder"
    private const val CHANNEL_ID = "AdbStartWorker"
    private const val ROOT_BINDER_WAIT_MS = 30_000L

    enum class WorkerState {
        AWAITING_WIFI,
        WIRELESS_LOCKED,
        AWAITING_RETRY,
        RUNNING,
        STOPPED
    }

    /** The kind of start that a notification is about. Its actions carry it, so "Attempt now" repeats the same one. */
    data class Kind(val prepareOnly: Boolean, val force: Boolean) {
        fun write(put: (String, Boolean) -> Unit) {
            put("prepare_only", prepareOnly)
            put("force", force)
        }

        companion object {
            fun read(get: (String) -> Boolean) = Kind(prepareOnly = get("prepare_only"), force = get("force"))
        }
    }

    /** Channels exist since Android 8; before that this does nothing. */
    fun createChannel(context: Context, id: String, name: String, importance: Int) =
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(id, importance).setName(name).build()
        )

    // Whether start() can bring the server up without the app in the foreground.
    fun canStartInBackground(context: Context, allowConfiguredTcp: Boolean = false): Boolean = when (ShizukuSettings.getLastLaunchMode()) {
        LaunchMethod.ROOT -> true
        LaunchMethod.ADB ->
            (canSwitchDebugging(context) || canConnectNow(context)) &&
                (allowConfiguredTcp || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || EnvironmentUtils.isTelevision() || EnvironmentUtils.getAdbTcpPort() > 0)
        else -> false
    }

    private fun canSwitchDebugging(context: Context) =
        context.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    // Some manufacturers keep adb from granting the permission. What is on already can still be used.
    private fun canConnectNow(context: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        (SettingsHelper.mayBeWireless(context) || (ShizukuSettings.getTcpMode() && EnvironmentUtils.getAdbTcpPort() > 0))

    // prepareOnly: open the TCP port and leave the server down. Root has no port to prepare and starts as usual.
    // reason: why an automatic start happens, null for a start by the user.
    fun start(
        context: Context, forceStart: Boolean = false, prepareOnly: Boolean = false,
        reason: StartReason.Reason? = null, detail: String = ""
    ) {
        // The service is the one of the main user, so only that one starts it, also after a restore of the settings.
        if (UserHandleCompat.myUserId() > 0 || ShizukuStateMachine.isRunning() && !forceStart) return
        StartReason.onStart(reason, detail)

        val preferTcp = reason == StartReason.Reason.UPDATE && ShizukuSettings.getTcpMode()
        if (ShizukuSettings.getLastLaunchMode() == LaunchMethod.ROOT) {
            // A root start blocks until the binder of the server is here, and that arrives on the main thread.
            if (Looper.myLooper() == Looper.getMainLooper()) thread { rootStart(context, reason) } else rootStart(context, reason)
        } else if ((preferTcp || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || EnvironmentUtils.isTelevision() || EnvironmentUtils.getAdbTcpPort() > 0)
            && ShizukuSettings.getLastLaunchMode() == LaunchMethod.ADB) {
                // Without the permission the worker uses what is on, and otherwise asks to turn wireless debugging on.
                if (canSwitchDebugging(context) || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    AdbStartWorker.enqueue(context, prepareOnly = prepareOnly, force = forceStart)
                    updateNotification(context, WorkerState.AWAITING_WIFI, Kind(prepareOnly, forceStart))
                } else {
                    UpdateRestart.onStartFailed()
                    BootLog.add(BootLog.Event.FAILED, WRITE_SECURE_SETTINGS)
                    showPermissionErrorNotification(context)
                }
        } else {
            bootFailed(context, "background start not supported", root = false, reason)
            Log.w(AppConstants.TAG, "Background start not supported")
        }
    }

    /** Ends a start in the background, whether it runs or waits, and what tells about it. */
    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork("adb_start_worker")
        StartReason.onFailed()
        BootLog.cancel()
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
    }

    /** The opt-in reminder after a reboot: the server is down, with an action that starts it. */
    fun remind(context: Context) {
        if (!ShizukuSettings.getRemindAfterBoot() || UserHandleCompat.myUserId() > 0) return

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createChannel(context, REMINDER_CHANNEL_ID, context.getString(R.string.settings_remind_after_boot), NotificationManager.IMPORTANCE_DEFAULT)
        fun activity(intent: Intent) = PendingIntent.getActivity(
            context, 0, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE
        )
        val start = Intent(context, ShortcutActivity::class.java).setAction(ShortcutActivity.ACTION_START)

        nm.notify(
            REMINDER_ID,
            NotificationCompat.Builder(context, REMINDER_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentTitle(context.getString(R.string.home_status_service_not_running, context.getString(R.string.app_name)))
                .setContentIntent(activity(Intent(context, MainActivity::class.java)))
                .setAutoCancel(true)
                .addAction(R.drawable.ic_server_start_24dp, context.getString(R.string.start), activity(start))
                .build()
        )
    }

    fun buildNotification(context: Context, msg: String?, kind: Kind, tap: SettingsPage = SettingsPage.InternetPanel): Notification {
        createChannel(context, CHANNEL_ID, context.getString(R.string.wadb_notification_title), NotificationManager.IMPORTANCE_LOW)

        val cancelIntent = Intent(context, NotifCancelReceiver::class.java)
        val cancelPendingIntent = PendingIntent.getBroadcast(
            context, 0, cancelIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val attemptNowIntent = Intent(context, NotifAttemptReceiver::class.java).apply { kind.write(::putExtra) }
        val attemptNowPendingIntent = PendingIntent.getBroadcast(
            context, 0, attemptNowIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val restoreIntent = Intent(context, NotifRestoreReceiver::class.java).apply { kind.write(::putExtra) }
        val restorePendingIntent = PendingIntent.getBroadcast(
            context, 0, restoreIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tapPendingIntent = PendingIntent.getActivity(
            context, 0, tap.buildIntent(context), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val nb = NotificationCompat.Builder(context, CHANNEL_ID)
        
        if (msg != null) nb.setContentText(msg).setStyle(NotificationCompat.BigTextStyle().bigText(msg))

        return nb
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(context.getString(R.string.wadb_notification_title))
            .setOngoing(true)
            .setSilent(true)
            .addAction(R.drawable.ic_server_restart, context.getString(R.string.wadb_notification_attempt_now), attemptNowPendingIntent)
            .addAction(R.drawable.ic_close_24, context.getString(android.R.string.cancel), cancelPendingIntent)
            .setDeleteIntent(restorePendingIntent)
            .setContentIntent(tapPendingIntent)
            .build()
    }

    fun updateNotification(context: Context, state: WorkerState, kind: Kind) {
        if (state == WorkerState.STOPPED) return
        val msgId = when (state) {
            WorkerState.AWAITING_WIFI -> R.string.wadb_notification_wifi_required
            WorkerState.WIRELESS_LOCKED -> R.string.wireless_debugging_locked
            WorkerState.AWAITING_RETRY -> R.string.wadb_notification_retry
            else -> null
        }
        val msg = if (msgId != null) context.getString(msgId) else null
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val tap = if (state == WorkerState.WIRELESS_LOCKED) SettingsPage.Developer.HighlightWirelessDebugging else SettingsPage.InternetPanel
        nm.notify(NOTIFICATION_ID, buildNotification(context, msg, kind, tap))
    }

    /**
     * A boot start that ends without a worker to retry it says so. "Attempt now" repeats a root start;
     * without root only the app itself can start the server, so it opens the app. The same goes for the watchdog.
     */
    private fun bootFailed(context: Context, detail: String, root: Boolean, reason: StartReason.Reason?) {
        UpdateRestart.onStartFailed()
        if (!BootLog.add(BootLog.Event.FAILED, detail) && reason != StartReason.Reason.WATCHDOG) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createChannel(context, CHANNEL_ID, context.getString(R.string.wadb_notification_title), NotificationManager.IMPORTANCE_LOW)
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE
        )
        val attempt = if (!root) open else PendingIntent.getBroadcast(
            context, 0, Intent(context, NotifAttemptReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val msg = context.getString(if (root) R.string.notification_service_start_no_root else R.string.notification_service_start_open_app)
        nm.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentTitle(context.getString(R.string.notification_service_start_failed))
                .setContentText(msg)
                .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                .setContentIntent(open)
                .setAutoCancel(true)
                .addAction(R.drawable.ic_server_restart, context.getString(R.string.wadb_notification_attempt_now), attempt)
                .build()
        )
    }

    private val rootStarting = AtomicBoolean()

    private fun rootStart(context: Context, reason: StartReason.Reason?) {
        // One at a time: a second request while this one runs wants the same server, also after a stop in between.
        if (!rootStarting.compareAndSet(false, true)) {
            ShizukuStateMachine.keepNextServer()
            Log.i(AppConstants.TAG, "Root start already running, request dropped")
            return
        }
        try {
            rootStartLocked(context, reason)
        } finally {
            rootStarting.set(false)
        }
    }

    private fun rootStartLocked(context: Context, reason: StartReason.Reason?) {
        val startId = ActivityLog.startId
        if (!Shell.getShell().isRoot) {
            bootFailed(context, "no root", root = true, reason)
            //NotificationHelper.notify(context, AppConstants.NOTIFICATION_ID_STATUS, AppConstants.NOTIFICATION_CHANNEL_STATUS, R.string.notification_service_start_no_root)
            Shell.getCachedShell()?.close()
            return
        }

        val start = ShizukuStateMachine.startBegins()
        ShizukuSettings.setServerOverAdbRoot(false)
        try {
            val result = Shell.cmd(Starter.internalCommand).exec()
            if (!result.isSuccess) throw IllegalStateException(result.err.joinToString(" ").ifEmpty { "su exit ${result.code}" })
            // The starter returns before the server runs, so only the binder of the server proves the start.
            val deadline = SystemClock.elapsedRealtime() + ROOT_BINDER_WAIT_MS
            while (ShizukuStateMachine.get() == ShizukuStateMachine.State.STARTING && SystemClock.elapsedRealtime() < deadline) Thread.sleep(250)
            when (ShizukuStateMachine.get()) {
                ShizukuStateMachine.State.RUNNING -> {
                    BootLog.add(BootLog.Event.STARTED, "root")
                    (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
                }
                ShizukuStateMachine.State.STARTING -> throw IllegalStateException("no binder from the server")
                // Stopped by the user meanwhile.
                else -> Unit
            }
        } catch (e: Exception) {
            bootFailed(context, e.message ?: e.javaClass.simpleName, root = true, reason)
            Log.e(AppConstants.TAG, "Failed to start Shizuku with root", e)
        } finally {
            EnvironmentUtils.closeRootShell()
            ShizukuStateMachine.startEnded(start)
            // Another start may have begun meanwhile, and its ID is not this one's to clear.
            if (ActivityLog.startId == startId) ActivityLog.startId = ""
        }
    }

    private fun showPermissionErrorNotification(context: Context) {
        createChannel(context, CHANNEL_ID, context.getString(R.string.wadb_notification_title), NotificationManager.IMPORTANCE_LOW)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val webpageIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/HyperCriSiS/Tsuyu/blob/master/HELP.md#start-on-boot"))
        val pendingWebpageIntent = PendingIntent.getActivity(
            context, 0, webpageIntent, PendingIntent.FLAG_IMMUTABLE
        )

        val msg = context.getString(R.string.wadb_permission_error_notification_content)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(context.getString(R.string.wadb_permission_error_notification_title))
            .setContentText(msg)
            .setSilent(true)
            .setContentIntent(pendingWebpageIntent)
            .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }
}