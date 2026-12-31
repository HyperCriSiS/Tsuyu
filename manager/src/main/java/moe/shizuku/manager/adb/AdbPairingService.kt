package moe.shizuku.manager.adb

import moe.shizuku.manager.utils.ActivityLog
import android.annotation.TargetApi
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.Observer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.home.HomeActivity
import moe.shizuku.manager.settings.DiagnosticsActivity
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UpdateHelper
import rikka.core.ktx.unsafeLazy
import java.net.ConnectException
import java.net.SocketTimeoutException

@TargetApi(Build.VERSION_CODES.R)
class AdbPairingService : Service() {

    companion object {

        const val NOTIFICATION_CHANNEL = "adb_pairing"
        const val NOTIFICATION_ID = 1

        // Long enough for a busy phone. After that the result is shown in any case.
        private const val DETACH_MS = 2_000L

        private const val tag = "AdbPairingService"

        private const val replyRequestId = 1
        private const val stopRequestId = 2
        private const val retryRequestId = 3
        private const val launchRequestId = 4
        private const val startRequestId = 5
        private const val diagnosticsRequestId = 6
        private const val startAction = "start"
        private const val stopAction = "stop"
        private const val replyAction = "reply"
        private const val remoteInputResultKey = "paring_code"
        private const val portKey = "port"
        private const val hostKey = "pairing_host"

        fun startIntent(context: Context): Intent {
            return Intent(context, AdbPairingService::class.java).setAction(startAction)
        }

        private fun stopIntent(context: Context): Intent {
            return Intent(context, AdbPairingService::class.java).setAction(stopAction)
        }

        private fun replyIntent(context: Context, host: String, port: Int): Intent {
            return Intent(context, AdbPairingService::class.java).setAction(replyAction)
                .putExtra(hostKey, host).putExtra(portKey, port)
        }
    }

    private var adbMdns: AdbMdns? = null

    private val observer = Observer<Pair<String, Int>> { (host, port) ->
        Log.i(tag, "Pairing service host: $host, port: $port")
        // Since the service could be killed before user finishing input,
        // we need to put the host and port into Intent
        // Without a port the pairing dialog of Android was closed. The search goes on for the next one.
        update(if (port > 0) createInputNotification(host, port) else searchNotification(), hint = false)
    }

    // The search has found nothing so far.
    private var hintDue = false
    private var hintJob: Job? = null

    /** The hint of a search without result must never replace the field for the code. */
    @Synchronized
    private fun update(notification: Notification, hint: Boolean) {
        // A resolve that was under way when the search ended must not ask for the code again.
        if (!started || hint && !hintDue) return
        hintDue = false
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
    }

    @Volatile
    private var started = false

    // Ends with the service, so a pairing cut short closes its socket and reports nothing.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()

        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL,
                getString(R.string.notification_channel_adb_pairing),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setSound(null, null)
                setShowBadge(false)
                setAllowBubbles(false)
            })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = when (intent?.action) {
            startAction -> {
                onStart()
            }
            replyAction -> {
                val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(remoteInputResultKey)?.toString()?.trim() ?: ""
                val host = intent.getStringExtra(hostKey) ?: "127.0.0.1"
                val port = intent.getIntExtra(portKey, -1)
                if (port != -1) {
                    onInput(code.toString(), host, port)
                } else {
                    onStart()
                }
            }
            stopAction -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                null
            }
            else -> {
                return START_NOT_STICKY
            }
        }
        if (notification != null) {
            try {
                startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST)
            } catch (e: Throwable) {
                Log.e(tag, "startForeground failed", e)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && e is ForegroundServiceStartNotAllowedException) {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
                }
            }
        }
        return START_REDELIVER_INTENT
    }

    override fun onTimeout(startId: Int) {
        Toast.makeText(this, R.string.toast_pairing_timeout, Toast.LENGTH_SHORT).show()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startSearch() {
        synchronized(this) { hintDue = true }
        if (started) {
            // Another tap on "Pair". The search before may be over, after a "no" to the device picker of Android, or find
            // nothing: without access to the local network Android tells only the picker, also once the access is there.
            adbMdns?.stop()
        } else {
            started = true
            adbMdns = AdbMdns(this, AdbMdns.TLS_PAIRING, onEnded = ::showHint, observer = observer)
        }
        adbMdns?.start()
        hintJob?.cancel()
        hintJob = scope.launch {
            delay(SEARCH_HINT_MS)
            showHint()
        }
    }

    private fun showHint() =
        update(searchNotification(getString(searchHint(this) ?: R.string.search_hint_pairing)), hint = true)

    private fun stopSearch() {
        if (!started) return
        started = false
        hintJob?.cancel()
        synchronized(this) { hintDue = false }
        adbMdns?.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopSearch()
        scope.cancel()
    }

    private fun onStart(): Notification {
        startSearch()
        return searchNotification()
    }

    private fun onInput(code: String, host: String, port: Int): Notification {
        // The search has done its part. Left running, it would replace the notification of this attempt.
        stopSearch()

        scope.launch {
            val key = try {
                AdbKey(PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizuku", forPairing = true)
            } catch (e: Throwable) {
                e.printStackTrace()
                handleResult(false, AdbKeyException(e))
                return@launch
            }

            val result = runCatching {
                AdbPairingClient(host, port, code, key).use { it.start() }
            }
            ensureActive()
            result.onFailure {
                handleResult(false, it)
            }.onSuccess {
                handleResult(it, null)
            }
        }

        return workingNotification
    }

    private suspend fun handleResult(success: Boolean, exception: Throwable?) {
        detachNotification()
        ActivityLog.addPairing(success, exception)

        val title: String
        val text: String

        var autoStarted = false
        if (success) {
            Log.i(tag, "Pair succeed")

            title = getString(R.string.notification_adb_pairing_succeed_title)
            text = getString(R.string.notification_adb_pairing_succeed_text)

            // Start right away where the app can do so on its own; otherwise the notification offers it.
            autoStarted = !ShizukuStateMachine.isRunning() &&
                ShizukuSettings.getLastLaunchMode() == ShizukuSettings.LaunchMethod.ADB &&
                ShizukuReceiverStarter.canStartInBackground(this)
            if (autoStarted) ShizukuReceiverStarter.start(applicationContext)
        } else {
            title = getString(R.string.notification_adb_pairing_failed_title)

            text = when (exception) {
                is ConnectException, is SocketTimeoutException -> {
                    getString(R.string.cannot_connect_port)
                }
                is AdbInvalidPairingCodeException -> {
                    getString(R.string.paring_code_is_wrong)
                }
                is AdbKeyException -> {
                    getString(R.string.adb_error_key_store)
                }
                else -> {
                    // The technical text is in the log of the app.
                    getString(R.string.start_failed_other)
                }
            }

            if (exception != null) {
                Log.w(tag, "Pair failed", exception)
            } else {
                Log.w(tag, "Pair failed")
            }
        }

        getSystemService(NotificationManager::class.java).notify(
            NOTIFICATION_ID,
            Notification.Builder(this, NOTIFICATION_CHANNEL)
                .setColor(getColor(R.color.notification))
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .apply {
                    if (!success) {
                        setContentIntent(diagnosticsPendingIntent)
                        addAction(retryNotificationAction)
                    } else {
                        setContentIntent(launchPendingIntent)
                        if (!autoStarted && !ShizukuStateMachine.isRunning()) addAction(startNotificationAction)
                        setAutoCancel(true)
                    }
                }
                .build()
        )
        stopSelf()
    }

    /**
     * Android posts the notification of the service once more to make it a normal one, a moment after this call. A result
     * that is posted before that is lost to it, and the pairing seems to go on forever.
     */
    private suspend fun detachNotification() {
        stopForeground(STOP_FOREGROUND_DETACH)
        val manager = getSystemService(NotificationManager::class.java)
        withTimeoutOrNull(DETACH_MS) {
            while (manager.activeNotifications.any {
                    it.id == NOTIFICATION_ID && it.notification.flags and Notification.FLAG_FOREGROUND_SERVICE != 0
                }) delay(20)
        }
    }

    private val launchIntent by unsafeLazy {
        Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or 
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
    }

    private val launchPendingIntent by unsafeLazy {
        PendingIntent.getActivity(
            this, launchRequestId, launchIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private val diagnosticsPendingIntent by unsafeLazy {
        PendingIntent.getActivity(
            this, diagnosticsRequestId, Intent(this, DiagnosticsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE
        )
    }

    private val startNotificationAction by unsafeLazy {
        val startIntent = Intent(launchIntent)
            .putExtra(HomeActivity.EXTRA_START_SERVICE_VIA_WADB, UpdateHelper.requestSecret)

        val pendingIntent = PendingIntent.getActivity(
            this, startRequestId, startIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        Notification.Action.Builder(
            null,
            getString(R.string.home_root_button_start),
            pendingIntent
        )
            .build()
    }

    private val stopNotificationAction by unsafeLazy {
        val pendingIntent = PendingIntent.getService(
            this,
            stopRequestId,
            stopIntent(this),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                PendingIntent.FLAG_IMMUTABLE
            else
                0
        )

        Notification.Action.Builder(
            null,
            getString(R.string.notification_adb_pairing_stop_searching),
            pendingIntent
        )
            .build()
    }

    private val retryNotificationAction by unsafeLazy {
        val pendingIntent = PendingIntent.getService(
            this,
            retryRequestId,
            startIntent(this),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                PendingIntent.FLAG_IMMUTABLE
            else
                0
        )

        Notification.Action.Builder(
            null,
            getString(R.string.notification_adb_pairing_retry),
            pendingIntent
        )
            .build()
    }

    private val replyNotificationAction by unsafeLazy {
        val remoteInput = RemoteInput.Builder(remoteInputResultKey).run {
            setLabel(getString(R.string.dialog_adb_pairing_paring_code))
            build()
        }

        val pendingIntent = PendingIntent.getForegroundService(
            this,
            replyRequestId,
            replyIntent(this, "127.0.0.1", -1),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            else
                PendingIntent.FLAG_UPDATE_CURRENT
        )

        Notification.Action.Builder(
            null,
            getString(R.string.notification_adb_pairing_input_paring_code),
            pendingIntent
        )
            .addRemoteInput(remoteInput)
            .build()
    }

    private fun replyNotificationAction(host: String, port: Int): Notification.Action {
        // Ensure pending intent is created
        val action = replyNotificationAction

        PendingIntent.getForegroundService(
            this,
            replyRequestId,
            replyIntent(this, host, port),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            else
                PendingIntent.FLAG_UPDATE_CURRENT
        )

        return action
    }

    private fun searchNotification(hint: String? = null): Notification =
        Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setColor(getColor(R.color.notification))
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(getString(R.string.notification_adb_pairing_searching_for_service_title))
            .apply { if (hint != null) setContentText(hint).setStyle(Notification.BigTextStyle().bigText(hint)) }
            .addAction(stopNotificationAction)
            .build()

    private fun createInputNotification(host: String, port: Int): Notification {
        return Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setColor(getColor(R.color.notification))
            .setContentTitle(getString(R.string.notification_adb_pairing_service_found_title))
            .setSmallIcon(R.drawable.ic_system_icon)
            .addAction(replyNotificationAction(host, port))
            .build()
    }

    private val workingNotification by unsafeLazy {
        Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setColor(getColor(R.color.notification))
            .setContentTitle(getString(R.string.notification_adb_pairing_working_title))
            .setSmallIcon(R.drawable.ic_system_icon)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }
}
