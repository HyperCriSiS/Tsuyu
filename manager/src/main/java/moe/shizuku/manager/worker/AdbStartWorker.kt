package moe.shizuku.manager.worker

import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.asFlow
import androidx.work.*
import java.io.EOFException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbMdns
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.updateNotification
import moe.shizuku.manager.receiver.WifiAvailableReceiver
import moe.shizuku.manager.settings.BugReportDialogActivity
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.AdbEnvironment
import moe.shizuku.manager.utils.BootLog
import moe.shizuku.manager.utils.isPortListening
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.TrustedWifi
import rikka.shizuku.Shizuku

class AdbStartWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    // Wireless debugging stays off outside trusted networks. Look again later: once the delay is over,
    // a new Wi-Fi connection runs the check right away.
    private fun waitForTrustedWifi(prepareOnly: Boolean, force: Boolean): Result {
        val unreadable = TrustedWifi.currentSsid(applicationContext) == null
        if (BootLog.entries().lastOrNull()?.event != BootLog.Event.WAITING_WIFI) {
            BootLog.add(BootLog.Event.WAITING_WIFI, if (unreadable) "network name unreadable, allow location all the time" else "trusted network")
        }
        val state = if (unreadable) WorkerState.AWAITING_WIFI_NAME else WorkerState.AWAITING_TRUSTED_WIFI
        updateNotification(applicationContext, state, prepareOnly)
        // Once the old server is gone, a server of any start will do. No new Wi-Fi watch: on a Wi-Fi that is
        // not the default network it would fire at once and run this check in a loop.
        enqueue(applicationContext, TRUSTED_WIFI_RECHECK_MINUTES, prepareOnly, force && Shizuku.pingBinder(), watchWifi = false)
        return Result.success()
    }

    override suspend fun doWork(): Result {
        // The attempt may go on in a new process, or as a retry.
        val startId = inputData.getString(KEY_START_ID).orEmpty()
        ActivityLog.startId = startId
        return attempt().also { if (it != Result.retry() && ActivityLog.startId == startId) ActivityLog.startId = "" }
    }

    private suspend fun attempt(): Result {
        val prepareOnly = inputData.getBoolean(KEY_PREPARE_ONLY, false)
        val force = inputData.getBoolean(KEY_FORCE, false)
        var start: Int? = null
        // A cold process gets the binder of a running server a moment after it starts.
        while (!force && !Shizuku.pingBinder() && SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime() < BINDER_WAIT_MS) delay(100)
        // The server from before this attempt, if any. Only another one proves a start.
        val oldBinder = Shizuku.getBinder()?.takeIf { it.pingBinder() }
        // Queued while the server was down, it may have been started in another way since. Starting again
        // would kill it and cut off its apps, so only a restart on purpose goes on.
        if (oldBinder != null && !force) {
            BootLog.add(BootLog.Event.STARTED, "already running")
            (applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
            return Result.success()
        }
        try {
            BootLog.add(BootLog.Event.ATTEMPT, (runAttemptCount + 1).toString())
            updateNotification(
                applicationContext,
                WorkerState.RUNNING,
                prepareOnly
            )

            val cr = applicationContext.contentResolver

            // Probe before enabling ADB: a redundant adb_enabled write restarts adbd on some ROMs.
            var env = AdbEnvironment.probe(applicationContext)
            var step = env.startStep()
            if (step == AdbEnvironment.Step.ENABLE_ADB) {
                SettingsHelper.putGlobal(applicationContext, Settings.Global.ADB_ENABLED, 1)
                // adbd needs a moment after being enabled. A port that stays closed is a stale property
                // left over from before a reboot.
                env = env.copy(
                    listeningPort = env.tcpProperty.takeIf { it > 0 && isPortListening(it, waitMs = 5_000) },
                    trustedWifi = TrustedWifi.mayEnable(applicationContext),
                )
                step = env.startStep(adbEnsured = true)
            }
            // Without a TCP port to use, only wireless debugging is left: change no setting while it must stay off.
            if (step == AdbEnvironment.Step.WAIT_TRUSTED_WIFI) return waitForTrustedWifi(prepareOnly, force)
            env.listeningPort?.let {
                if (!env.tcpMode && ShizukuSettings.getCloseTcpPort()) AdbStarter.stopTcp(applicationContext, it)
            }

            val port = env.tcpPort ?: callbackFlow {
                val wifiWasOn = Settings.Global.getInt(cr, "adb_wifi_enabled", 0) == 1
                val found = AtomicBoolean(false)
                fun newMdns() = AdbMdns(applicationContext, AdbMdns.TLS_CONNECT) { p ->
                    if (p.second > 0) {
                        found.set(true)
                        trySend(p.second)
                    }
                }
                var adbMdns = newMdns()

                var awaitingAuth = false
                var timeoutJob: Job? = null
                var unlockReceiver: BroadcastReceiver? = null

                // Right after boot adbd sometimes does not advertise its port until wireless
                // debugging is switched off and on again, so do that before giving up. Only the
                // first attempt toggles: later ones would just drop other wireless adb sessions.
                var togglesLeft = if (runAttemptCount == 0) MAX_WADB_TOGGLES else 0
                val ignoreOff = AtomicBoolean(false)
                val restartPending = AtomicBoolean(false)

                fun startDiscoveryWithTimeout() {
                    if (isClosedForSend) return
                    adbMdns.start()
                    timeoutJob?.cancel()
                    timeoutJob = launch {
                        delay(15_000)
                        if (togglesLeft-- <= 0) {
                            close(TimeoutException("Timed out during mDNS port discovery"))
                            return@launch
                        }
                        ignoreOff.set(true)
                        adbMdns.stop()
                        // Discovery stops asynchronously, so use a fresh listener next time.
                        adbMdns = newMdns()
                        if (!SettingsHelper.putGlobal(applicationContext, "adb_wifi_enabled", 0)) {
                            close(TimeoutException("Timed out during mDNS port discovery"))
                            return@launch
                        }
                        try {
                            delay(3_000)
                        } finally {
                            // Any later 0 comes from the system (network not trusted) and must be handled.
                            ignoreOff.set(false)
                            restartPending.set(true)
                            // A canceled search only gives back what was on before, and nothing goes on outside a trusted network.
                            if (turnsBackOn(isActive, wifiWasOn, TrustedWifi.mayEnable(applicationContext))) {
                                SettingsHelper.putGlobal(applicationContext, "adb_wifi_enabled", 1)
                            } else if (isActive) close(TimeoutException("Left the trusted network during the port search"))
                        }
                        // The observer restarts discovery on 1; restart here if it did not fire.
                        delay(5_000)
                        if (restartPending.compareAndSet(true, false)) startDiscoveryWithTimeout()
                    }
                }

                fun handleAuth() {
                    val km = applicationContext.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                    if (km.isKeyguardLocked) {
                        val notification = ShizukuReceiverStarter.buildNotification(
                            applicationContext,
                            null,
                            prepareOnly
                        )
                        // Android 14 refuses a foreground service without a type.
                        val foregroundInfo = ForegroundInfo(
                            ShizukuReceiverStarter.NOTIFICATION_ID,
                            notification,
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
                        )
                        setForegroundAsync(foregroundInfo)

                        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
                        unlockReceiver = object : BroadcastReceiver() {
                            override fun onReceive(context: Context, intent: Intent) {
                                if (intent.action == Intent.ACTION_USER_PRESENT) {
                                    context.unregisterReceiver(this)
                                    unlockReceiver = null
                                    // The device may have left the trusted network while it was locked.
                                    if (TrustedWifi.mayEnable(context)) SettingsHelper.putGlobal(context, "adb_wifi_enabled", 1)
                                    else close(TimeoutException("Left the trusted network while locked"))
                                }
                            }
                        }
                        applicationContext.registerReceiver(unlockReceiver, filter)
                    } else awaitingAuth = true
                    timeoutJob?.cancel()
                    adbMdns.stop()
                    // Android asks whether to allow the network. Without an answer nothing else ends the wait.
                    if (awaitingAuth) timeoutJob = launch {
                        delay(AUTH_TIMEOUT_MS)
                        close(TimeoutException("Timed out waiting for wireless debugging to be allowed"))
                    }
                }

                val observer = object : ContentObserver(null) {
                    override fun onChange(selfChange: Boolean) {
                        when (Settings.Global.getInt(cr, "adb_wifi_enabled", 0)) {
                            0 -> if (ignoreOff.get()) {
                                // Our own toggle; discovery restarts once it is back on.
                            } else if (awaitingAuth) {
                                close(SecurityException("Network is not authorized for wireless debugging"))
                            } else handleAuth()
                            1 -> if (!restartPending.get() || restartPending.compareAndSet(true, false)) {
                                startDiscoveryWithTimeout()
                            }
                        }
                    }
                }

                if (!SettingsHelper.putGlobal(applicationContext, "adb_wifi_enabled", 1)) {
                    close(IllegalStateException("Cannot enable wireless debugging"))
                }
                cr.registerContentObserver(Settings.Global.getUriFor("adb_wifi_enabled"), false, observer)
                startDiscoveryWithTimeout()

                awaitClose {
                    adbMdns.stop()
                    timeoutJob?.cancel()
                    cr.unregisterContentObserver(observer)
                    unlockReceiver?.let { applicationContext.unregisterReceiver(it) }
                    // Without a port the start never comes to switch wireless debugging off again.
                    if (turnsOffAfterSearch(found.get(), wifiWasOn)) SettingsHelper.putGlobal(applicationContext, "adb_wifi_enabled", 0)
                }
            }.first()
            
            BootLog.add(BootLog.Event.PORT_FOUND, port.toString())
            start = AdbStarter.startAdb(applicationContext, port, prepareOnly = prepareOnly)
            if (prepareOnly) {
                // The server stays down. Later starts find the open port and need no Wi-Fi.
                if (!isPortListening(ShizukuSettings.getTcpPort(), waitMs = 5_000)) {
                    throw IllegalStateException("The TCP port did not open")
                }
            } else {
                Starter.waitForBinder()
                BootLog.add(BootLog.Event.STARTED)
            }

            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)

            return Result.success()
        } catch (e: CancellationException) {
            val state = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                WorkerState.AWAITING_RETRY
            } else {
                when (stopReason) {
                    WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> WorkerState.AWAITING_WIFI
                    WorkInfo.STOP_REASON_CANCELLED_BY_APP -> WorkerState.STOPPED
                    else -> WorkerState.AWAITING_RETRY
                }
            }
            if (state == WorkerState.AWAITING_WIFI) BootLog.add(BootLog.Event.WAITING_WIFI)
            updateNotification(applicationContext, state, prepareOnly)
            // Canceled while waiting for the binder: nothing else would end STARTING.
            start?.let { ShizukuStateMachine.startEnded(it) }

            throw e
        } catch (e: Exception) {
            val ignored = listOf(
                EOFException::class,
                SecurityException::class,
                TimeoutException::class
            )
            if (ignored.none { it.isInstance(e) }) showErrorNotification(applicationContext, e)

            // A server that answers counts only when it is not the one this attempt was to replace.
            if (ShizukuStateMachine.update() == ShizukuStateMachine.State.RUNNING && isNewServer(oldBinder, Shizuku.getBinder())) {
                BootLog.add(BootLog.Event.STARTED)
                (applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
                return Result.success()
            } else {
                // Not FAILED: that ends the log, and the retry that follows may still succeed.
                BootLog.add(BootLog.Event.RETRY, e.message ?: e.javaClass.simpleName)
                updateNotification(
                    applicationContext,
                    WorkerState.AWAITING_RETRY,
                    prepareOnly
                )
                return Result.retry()
            }
        }
    }

    private fun showErrorNotification(context: Context, e: Exception) {
        ShizukuReceiverStarter.createChannel(context, CHANNEL_ID, context.getString(R.string.wadb_notification_title), NotificationManager.IMPORTANCE_LOW)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val nb = NotificationCompat.Builder(context, CHANNEL_ID)

        val msgNotif = "$e. ${context.getString(R.string.wadb_error_notify_dev)}"

        val intent = Intent(context, BugReportDialogActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = nb
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(context.getString(R.string.wadb_error_title))
            .setContentText(msgNotif)
            .setContentIntent(pendingIntent)
            .setSilent(true)
            .setStyle(NotificationCompat.BigTextStyle().bigText(msgNotif))
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }

    companion object {
        // A delayed request waits behind the running one instead of canceling it.
        // force: restart a running server. Without it the worker leaves a server alone that came up meanwhile.
        // watchWifi: without Wi-Fi, ask the system to call WifiAvailableReceiver once it is there.
        fun enqueue(
            context: Context, delayMinutes: Long = 0, prepareOnly: Boolean = false, force: Boolean = false,
            startId: String = ActivityLog.startId, watchWifi: Boolean = true,
        ) {
            val cb = Constraints.Builder()
            // Also for a restart after an update: with no TCP port open, the search over Wi-Fi has to wait for it.
            if (AdbEnvironment.readForWifi(context).wifiRequired) {
                // Any Wi-Fi works for wireless debugging, including metered hotspots and networks without internet.
                val wifi = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                cb.setRequiredNetworkRequest(wifi, NetworkType.UNMETERED)
                // Only a start on boot is recorded, see BootLog.accepts.
                val onWifi = TrustedWifi.isOnWifi(context)
                if (!onWifi && BootLog.entries().lastOrNull()?.event != BootLog.Event.WAITING_WIFI) {
                    BootLog.add(BootLog.Event.WAITING_WIFI)
                }
                // The constraint alone can leave the start in its backoff or delay once Wi-Fi is back.
                // The system keeps this watch even when the process dies.
                if (!onWifi && watchWifi) runCatching {
                    context.getSystemService(ConnectivityManager::class.java)
                        .registerNetworkCallback(wifi, WifiAvailableReceiver.pendingIntent(context, prepareOnly, force, startId))
                }.onFailure { Log.w(AppConstants.TAG, "Cannot watch for Wi-Fi", it) }
            }
            val constraints = cb.build()

            val request = OneTimeWorkRequestBuilder<AdbStartWorker>()
                .setConstraints(constraints)
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .setInputData(workDataOf(KEY_PREPARE_ONLY to prepareOnly, KEY_FORCE to force, KEY_START_ID to startId))
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                "adb_start_worker",
                if (delayMinutes > 0) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,
                request
            )
        }
        // Blocks briefly on the WorkManager database; callers run off any hot path.
        fun isPending(context: Context): Boolean =
            WorkManager.getInstance(context).getWorkInfosForUniqueWork("adb_start_worker").get()
                .any { !it.state.isFinished }

        /** A start waits for its Wi-Fi constraint. Blocks briefly on the WorkManager database. */
        fun isWaitingForWifi(context: Context): Boolean =
            WorkManager.getInstance(context).getWorkInfosForUniqueWork("adb_start_worker").get().any {
                (it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED) &&
                    it.constraints.requiredNetworkType == NetworkType.UNMETERED
            } && !TrustedWifi.isOnWifi(context)

        /** After the search switched wireless debugging off for a moment. [active]: the search still runs. */
        internal fun turnsBackOn(active: Boolean, wasOn: Boolean, trusted: Boolean): Boolean = (active || wasOn) && trusted

        internal fun turnsOffAfterSearch(found: Boolean, wasOn: Boolean): Boolean = !found && !wasOn

        internal fun isNewServer(before: Any?, now: Any?): Boolean = now != null && now !== before

        /** Wi-Fi is back: run a waiting start now, but never over a running attempt or a server that needs no restart. */
        internal fun shouldRestart(states: List<WorkInfo.State>, serverRunning: Boolean, force: Boolean): Boolean =
            (force || !serverRunning) && WorkInfo.State.RUNNING !in states &&
                states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }

        private const val KEY_PREPARE_ONLY = "prepare_only"
        private const val KEY_FORCE = "force"
        private const val KEY_START_ID = "start_id"
        private const val BINDER_WAIT_MS = 2_000L
        private const val MAX_WADB_TOGGLES = 2
        private const val AUTH_TIMEOUT_MS = 120_000L
        private const val TRUSTED_WIFI_RECHECK_MINUTES = 15L
        const val CHANNEL_ID = "AdbStartWorker"
        const val NOTIFICATION_ID = 1448
    }
}