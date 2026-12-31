package moe.shizuku.manager.worker

import moe.shizuku.manager.utils.StartReason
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
import android.net.Network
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
import moe.shizuku.manager.home.StartActions
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.Kind
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.updateNotification
import moe.shizuku.manager.receiver.WifiAvailableReceiver
import moe.shizuku.manager.starter.NoBinderException
import moe.shizuku.manager.starter.StartFailure
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.AdbEnvironment
import moe.shizuku.manager.utils.BootLog
import moe.shizuku.manager.utils.isPortListening
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.TrustedWifi
import moe.shizuku.manager.utils.UpdateRestart
import rikka.shizuku.Shizuku

class AdbStartWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    /** Wireless debugging is off, and only the user can turn it on, see [SettingsHelper.needsWirelessOn]. */
    private class WirelessLockedException(message: String) : Exception(message)

    /** Without access to the local network Android 17 asks the user for every search, and the answer was no. */
    private class SearchRefusedException : Exception("Android ended the search for wireless debugging")

    override suspend fun doWork(): Result {
        // The attempt may go on in a new process, or as a retry.
        val startId = inputData.getString(KEY_START_ID).orEmpty()
        ActivityLog.startId = startId
        return attempt().also { if (it != Result.retry() && ActivityLog.startId == startId) ActivityLog.startId = "" }
    }

    private suspend fun attempt(): Result {
        val prepareOnly = inputData.getBoolean(KEY_PREPARE_ONLY, false)
        val force = inputData.getBoolean(KEY_FORCE, false)
        val kind = Kind(prepareOnly, force)
        var start: Int? = null
        // WorkManager keeps a start that waits over a reboot. Then only "Start on boot" may start, with one of its own.
        val boot = ShizukuStateMachine.currentBoot()
        if (inputData.getInt(KEY_BOOT, boot) != boot && !ShizukuSettings.getStartOnBoot(applicationContext)) {
            StartReason.onFailed()
            return Result.failure()
        }
        // A cold process gets the binder of a running server a moment after it starts.
        while (!force && !Shizuku.pingBinder() && SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime() < BINDER_WAIT_MS) delay(100)
        // Read before the binder: a server that exits in between would look like one that runs.
        val stopping = ShizukuStateMachine.get() == ShizukuStateMachine.State.STOPPING
        // The server from before this attempt, if any. Only another one proves a start. Not pinged: a server
        // that hangs, which a restart on purpose may be for, would never answer.
        val oldBinder = Shizuku.getBinder()?.takeIf { it.isBinderAlive }
        // Queued while the server was down, it may have been started in another way since. Starting again
        // would kill it and cut off its apps, so only a restart on purpose goes on, or if it is about to exit.
        if (oldBinder != null && !force && !stopping) {
            BootLog.add(BootLog.Event.STARTED, "already running")
            (applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
            return Result.success()
        }
        if (lacksWifi(applicationContext)) return waitForWifi(kind)
        try {
            BootLog.add(BootLog.Event.ATTEMPT, (runAttemptCount + 1).toString())
            updateNotification(
                applicationContext,
                WorkerState.RUNNING,
                kind
            )

            val cr = applicationContext.contentResolver

            // Probe before enabling ADB: a redundant adb_enabled write restarts adbd on some ROMs.
            var env = AdbEnvironment.probe(applicationContext)
            if (env.startStep() == AdbEnvironment.Step.ENABLE_ADB) {
                SettingsHelper.putGlobal(applicationContext, Settings.Global.ADB_ENABLED, 1)
                // adbd needs a moment after being enabled. A port that stays closed is a stale property
                // left over from before a reboot.
                env = env.copy(
                    listeningPort = env.tcpProperty.takeIf { it > 0 && isPortListening(it, waitMs = 5_000) },
                )
            }
            env.listeningPort?.let {
                if (!env.tcpMode && ShizukuSettings.getCloseTcpPort()) AdbStarter.stopTcp(applicationContext, it)
            }

            val port = env.tcpPort ?: callbackFlow {
                // Where Android hides the state, a search that finds nothing leaves it on only if it may stay on anywhere.
                // It may also be on from a search whose process ended before it could turn it off.
                val wifiWasOn = (SettingsHelper.isWirelessOn(applicationContext) ?: (TrustedWifi.mode() == TrustedWifi.Mode.ALWAYS)) &&
                    !ShizukuSettings.getWirelessOnForSearch()
                var locked = false
                fun timeout() = if (locked) WirelessLockedException(applicationContext.getString(R.string.wireless_debugging_locked))
                    else TimeoutException("Timed out during mDNS port discovery")
                val found = AtomicBoolean(false)
                fun newMdns() = AdbMdns(applicationContext, AdbMdns.TLS_CONNECT, onEnded = {
                    close(if (StartActions.isLocalNetworkMissing(applicationContext)) SearchRefusedException() else timeout())
                }) { p ->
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
                        // Off through a server that this start replaces could not be taken back.
                        if (locked || SettingsHelper.needsWirelessOn(applicationContext) || togglesLeft-- <= 0) {
                            close(timeout())
                            return@launch
                        }
                        ignoreOff.set(true)
                        adbMdns.stop()
                        // Discovery stops asynchronously, so use a fresh listener next time.
                        adbMdns = newMdns()
                        if (!SettingsHelper.setWireless(applicationContext, false)) {
                            close(timeout())
                            return@launch
                        }
                        try {
                            delay(3_000)
                        } finally {
                            // Any later 0 comes from the system (network not trusted) and must be handled.
                            ignoreOff.set(false)
                            restartPending.set(true)
                            // A canceled search only gives back what was on before.
                            if (isActive || wifiWasOn) SettingsHelper.setWireless(applicationContext, true)
                        }
                        // The observer restarts discovery on 1; restart here if it did not fire.
                        delay(5_000)
                        if (restartPending.compareAndSet(true, false)) startDiscoveryWithTimeout()
                    }
                }

                fun handleAuth() {
                    val km = applicationContext.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                    if (!km.isKeyguardLocked) awaitingAuth = true
                    // Off once more while still locked: one receiver is enough, and only one is unregistered in the end.
                    else if (unlockReceiver == null) {
                        val notification = ShizukuReceiverStarter.buildNotification(
                            applicationContext,
                            null,
                            kind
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
                                    if (!SettingsHelper.setWireless(context, true)) {
                                        // Nothing would end the wait: only the user can turn it on.
                                        locked = SettingsHelper.needsWirelessOn(context)
                                        close(timeout())
                                    }
                                }
                            }
                        }
                        applicationContext.registerReceiver(unlockReceiver, filter)
                    }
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
                        // Unknown where Android hides it: then only the port search and its timeout decide.
                        when (SettingsHelper.isWirelessOn(applicationContext)) {
                            false -> if (ignoreOff.get()) {
                                // Our own toggle; discovery restarts once it is back on.
                            } else if (awaitingAuth) {
                                close(SecurityException("Network is not authorized for wireless debugging"))
                            } else handleAuth()
                            true -> if (!restartPending.get() || restartPending.compareAndSet(true, false)) {
                                startDiscoveryWithTimeout()
                            }
                            null -> Unit
                        }
                    }
                }

                // Queued while there was a Wi-Fi, the worker is not stopped when it goes.
                val connectivity = applicationContext.getSystemService(ConnectivityManager::class.java)
                val serverWatch: (ShizukuStateMachine.State) -> Unit = {
                    if (it == ShizukuStateMachine.State.RUNNING && isNewServer(oldBinder, Shizuku.getBinder())) close(startedElsewhere())
                }
                val wifiLost = object : ConnectivityManager.NetworkCallback() {
                    override fun onLost(network: Network) {
                        launch {
                            // Android lists the network for a moment longer.
                            delay(1_000)
                            if (!TrustedWifi.isOnWifi(applicationContext)) close(timeout())
                        }
                    }
                }
                connectivity.registerNetworkCallback(anyWifi(), wifiLost)
                ShizukuStateMachine.addListener(serverWatch)

                if (!wifiWasOn) TrustedWifi.onSearch()
                if (!SettingsHelper.setWireless(applicationContext, true)) {
                    // It may be on already, so the search goes on.
                    if (SettingsHelper.needsWirelessOn(applicationContext)) locked = true
                    else close(IllegalStateException("Cannot enable wireless debugging"))
                }
                cr.registerContentObserver(Settings.Global.getUriFor("adb_wifi_enabled"), false, observer)
                startDiscoveryWithTimeout()

                awaitClose {
                    adbMdns.stop()
                    timeoutJob?.cancel()
                    cr.unregisterContentObserver(observer)
                    connectivity.unregisterNetworkCallback(wifiLost)
                    ShizukuStateMachine.removeListener(serverWatch)
                    unlockReceiver?.let { applicationContext.unregisterReceiver(it) }
                    // Without a port the start never comes to switch wireless debugging off again.
                    if (turnsOffAfterSearch(found.get(), wifiWasOn)) SettingsHelper.setWireless(applicationContext, false)
                    if (!found.get()) ShizukuSettings.setWirelessOnForSearch(false)
                }
            }.first()
            
            BootLog.add(BootLog.Event.PORT_FOUND, port.toString())
            if (isNewServer(oldBinder, Shizuku.getBinder()?.takeIf { it.isBinderAlive })) {
                if (ShizukuSettings.getWirelessOnForSearch()) TrustedWifi.afterStart(applicationContext)
                throw startedElsewhere()
            }
            start = AdbStarter.startAdb(applicationContext, port, prepareOnly = prepareOnly)
            if (prepareOnly) {
                // The server stays down. Later starts find the open port and need no Wi-Fi.
                if (!isPortListening(ShizukuSettings.getTcpPort(), waitMs = 5_000)) {
                    throw IllegalStateException("The TCP port did not open")
                }
                // No server came of it that the reason could belong to.
                StartReason.onFailed()
            } else {
                Starter.waitForBinder()
                BootLog.add(BootLog.Event.STARTED)
            }

            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
            nm.cancel(NOTIFICATION_ID)

            return Result.success()
        } catch (e: CancellationException) {
            val state = when {
                isCanceled() -> WorkerState.STOPPED
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && stopReason == WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY ->
                    WorkerState.AWAITING_WIFI
                else -> WorkerState.AWAITING_RETRY
            }
            // Its Wi-Fi may only be no longer the default network. Queued again, the start goes on with it.
            if (state == WorkerState.AWAITING_WIFI) waitForWifi(kind) else updateNotification(applicationContext, state, kind)
            // Canceled while waiting for the binder: nothing else would end STARTING.
            start?.let { ShizukuStateMachine.startEnded(it) }

            throw e
        } catch (e: Exception) {
            val ignored = listOf(
                EOFException::class,
                SecurityException::class,
                TimeoutException::class,
                WirelessLockedException::class
            )
            // A server that answers counts only when it is not the one this attempt was to replace.
            // Checked first: asking an old server that hangs would wait forever.
            if (isNewServer(oldBinder, Shizuku.getBinder()) && ShizukuStateMachine.update() == ShizukuStateMachine.State.RUNNING) {
                BootLog.add(BootLog.Event.STARTED)
                (applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
                return Result.success()
            } else {
                start?.let { ShizukuStateMachine.startEnded(it) }
                // A connection that fails only now went on after that.
                if (isCanceled()) return Result.failure()
                if (lacksWifi(applicationContext)) return waitForWifi(kind)
                if (e is SearchRefusedException) {
                    // Another attempt would only ask again, so the next one is up to the user.
                    applicationContext.getSystemService(NotificationManager::class.java).cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
                    showErrorNotification(applicationContext, e)
                    BootLog.add(BootLog.Event.FAILED, e.message.orEmpty())
                    UpdateRestart.onStartFailed()
                    return Result.failure()
                }
                // Twice in vain in a Wi-Fi that has no internet, as one with a login page. Each further attempt would ask
                // for that network again, and the wait before it gets long. In a Wi-Fi that Android prefers the start goes
                // on at once.
                if (runAttemptCount >= 1 && e !is WirelessLockedException && AdbEnvironment.readForWifi(applicationContext).wifiRequired &&
                    TrustedWifi.isWifiSecondary(applicationContext)
                ) return waitForWifi(kind, preferred = true)
                if (e is NoBinderException || ignored.none { it.isInstance(e) }) showErrorNotification(applicationContext, e)
                // Not FAILED: that ends the log, and the retry that follows may still succeed.
                BootLog.add(BootLog.Event.RETRY, e.message ?: e.javaClass.simpleName)
                updateNotification(
                    applicationContext,
                    if (e is WirelessLockedException) WorkerState.WIRELESS_LOCKED else WorkerState.AWAITING_RETRY,
                    kind
                )
                return Result.retry()
            }
        }
    }

    /** A server came up in another way meanwhile. Going on would end it, so this ends the attempt, which then counts as a success. */
    private fun startedElsewhere() = TimeoutException("Tsuyu was started in another way")

    /** Whether the user stopped this start, or another one took its place. Then it has no say in the notification any more. */
    private fun isCanceled() =
        WorkManager.getInstance(applicationContext).getWorkInfoById(id).get()?.state?.isFinished != false

    /** Wi-Fi is gone since this start was queued: queued again as it was, it waits for the next one. [preferred]: see [enqueue]. */
    private fun waitForWifi(kind: Kind, preferred: Boolean = false): Result {
        updateNotification(applicationContext, WorkerState.AWAITING_WIFI, kind)
        enqueue(applicationContext, kind.prepareOnly, kind.force, inputData.getString(KEY_START_ID).orEmpty(), preferredWifi = preferred)
        return Result.retry()
    }

    private fun showErrorNotification(context: Context, e: Exception) {
        ShizukuReceiverStarter.createChannel(context, CHANNEL_ID, context.getString(R.string.wadb_notification_title), NotificationManager.IMPORTANCE_LOW)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val nb = NotificationCompat.Builder(context, CHANNEL_ID)

        // The technical text is in the log of the app.
        val failure = StartFailure.of(e)
        val msgNotif = context.getString(failure.message)
        val intent = (failure.remedy ?: StartFailure.Remedy.DIAGNOSTICS).intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pendingIntent = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = nb
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(context.getString(R.string.notification_service_start_failed))
            .setContentText(msgNotif)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setSilent(true)
            .setStyle(NotificationCompat.BigTextStyle().bigText(msgNotif))
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }

    companion object {
        // force: restart a running server. Without it the worker leaves a server alone that came up meanwhile.
        // watchWifi: without Wi-Fi, ask the system to call WifiAvailableReceiver once it is there.
        // preferredWifi: wait until Wi-Fi is the default network, also while another one is connected.
        fun enqueue(
            context: Context, prepareOnly: Boolean = false, force: Boolean = false,
            startId: String = ActivityLog.startId, watchWifi: Boolean = true, preferredWifi: Boolean = false,
        ) {
            val cb = Constraints.Builder()
            // Also for a restart after an update: with no TCP port open, the search over Wi-Fi has to wait for it.
            if (preferredWifi || lacksWifi(context)) {
                cb.setRequiredNetworkRequest(anyWifi(), NetworkType.UNMETERED)
                // Only a start on boot is recorded, see BootLog.accepts.
                if (BootLog.entries().lastOrNull()?.event != BootLog.Event.WAITING_WIFI) BootLog.add(BootLog.Event.WAITING_WIFI)
                // The constraint alone looks at the default network only, which a Wi-Fi without internet is not next
                // to mobile data, and can leave the start in its backoff or delay once Wi-Fi is back.
                // The system keeps this watch even when the process dies. A Wi-Fi that is there would set it off at once.
                if (watchWifi && !preferredWifi) runCatching {
                    context.getSystemService(ConnectivityManager::class.java)
                        .registerNetworkCallback(anyWifi(), WifiAvailableReceiver.pendingIntent(context, prepareOnly, force, startId))
                }.onFailure { Log.w(AppConstants.TAG, "Cannot watch for Wi-Fi", it) }
            }
            val constraints = cb.build()

            val request = OneTimeWorkRequestBuilder<AdbStartWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_PREPARE_ONLY to prepareOnly, KEY_FORCE to force, KEY_START_ID to startId,
                    KEY_BOOT to ShizukuStateMachine.currentBoot()))
                .apply { if (force) addTag(KEY_FORCE) }
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                "adb_start_worker",
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        /** Any Wi-Fi works for wireless debugging, including metered hotspots and those without internet, see [TrustedWifi.isOnWifi]. */
        fun anyWifi(): NetworkRequest = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        /** A start needs a Wi-Fi, and none is connected. */
        private fun lacksWifi(context: Context) = AdbEnvironment.readForWifi(context).wifiRequired && !TrustedWifi.isOnWifi(context)

        /** Tells whenever a start in the background is queued, runs or ends. */
        fun changes(context: Context) = WorkManager.getInstance(context).getWorkInfosForUniqueWorkLiveData("adb_start_worker")

        // Blocks briefly on the WorkManager database; callers run off any hot path.
        fun isPending(context: Context): Boolean =
            WorkManager.getInstance(context).getWorkInfosForUniqueWork("adb_start_worker").get()
                .any { !it.state.isFinished }

        /** A start waits for Wi-Fi, the only constraint there is. Blocks briefly on the WorkManager database. */
        fun isWaitingForWifi(context: Context): Boolean =
            WorkManager.getInstance(context).getWorkInfosForUniqueWork("adb_start_worker").get().any {
                (it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED) && it.constraints != Constraints.NONE
            } && !TrustedWifi.isOnWifi(context)

        /**
         * A server came up. A start that still waits would bring it back after a stop, or replace it. Blocks briefly on the
         * WorkManager database. [isNew]: it is not the one that a waiting restart is to replace.
         */
        fun cancelWaiting(context: Context, isNew: Boolean) {
            val manager = WorkManager.getInstance(context)
            val waiting = manager.getWorkInfosForUniqueWork("adb_start_worker").get().filter { !it.state.isFinished }
            if (!isObsolete(waiting.map { it.state }, force = waiting.any { KEY_FORCE in it.tags }, isNew = isNew)) return
            manager.cancelUniqueWork("adb_start_worker")
            BootLog.add(BootLog.Event.STARTED, "already running")
        }

        /** One that runs ends by itself, and may be what brought the server up. */
        internal fun isObsolete(states: List<WorkInfo.State>, force: Boolean, isNew: Boolean): Boolean =
            states.isNotEmpty() && WorkInfo.State.RUNNING !in states && (isNew || !force)

        internal fun turnsOffAfterSearch(found: Boolean, wasOn: Boolean): Boolean = !found && !wasOn

        internal fun isNewServer(before: Any?, now: Any?): Boolean = now != null && now !== before

        /** Wi-Fi is back: run a waiting start now, but never over a running attempt or a server that needs no restart. */
        internal fun shouldRestart(states: List<WorkInfo.State>, serverRunning: Boolean, force: Boolean): Boolean =
            (force || !serverRunning) && WorkInfo.State.RUNNING !in states &&
                states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }

        private const val KEY_PREPARE_ONLY = "prepare_only"
        private const val KEY_FORCE = "force"
        private const val KEY_START_ID = "start_id"
        private const val KEY_BOOT = "boot"
        private const val BINDER_WAIT_MS = 2_000L
        private const val MAX_WADB_TOGGLES = 2
        private const val AUTH_TIMEOUT_MS = 120_000L
        const val CHANNEL_ID = "AdbStartWorker"
        const val NOTIFICATION_ID = 1448
    }
}