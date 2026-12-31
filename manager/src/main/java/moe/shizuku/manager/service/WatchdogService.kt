package moe.shizuku.manager.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import moe.shizuku.manager.R
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.utils.LivenessProbe
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.StartOnApp
import moe.shizuku.manager.utils.StartReason
import moe.shizuku.manager.worker.AdbStartWorker
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class WatchdogService : Service() {

    private val handler = Handler(Looper.getMainLooper())

    // A manager restarted after the server died never sees RUNNING -> CRASHED, so check once on start.
    // Only recover a server that ran during this boot and was not stopped on purpose.
    private val startupCheck = Runnable {
        worker.execute {
            val state = ShizukuStateMachine.get()
            val boot = ShizukuStateMachine.currentBoot()
            if (boot < 0 || ShizukuSettings.getServerExpectedBoot() != boot ||
                state == ShizukuStateMachine.State.STARTING ||
                state == ShizukuStateMachine.State.STOPPING ||
                AdbStartWorker.isPending(applicationContext)
            ) return@execute
            // Not pinged: a server that hangs never answers, and the liveness check restarts it on this thread.
            if (Shizuku.getBinder()?.isBinderAlive == true) return@execute
            if (ShizukuStateMachine.update() != ShizukuStateMachine.State.RUNNING) {
                ShizukuReceiverStarter.start(applicationContext, reason = StartReason.Reason.WATCHDOG)
            }
        }
    }

    // Looks for a chosen app that came to the foreground. Runs only while the setting is on, the
    // server is down and the screen is on; state and screen changes arm it again.
    private var appOpenSince = 0L
    private val appOpenCheck = object : Runnable {
        override fun run() {
            handler.postDelayed(this, APP_OPEN_CHECK_MS)
            val since = appOpenSince
            val until = System.currentTimeMillis()
            appOpenSince = until
            worker.execute {
                val opened = StartOnApp.openedApps(applicationContext, since, until)
                val chosen = ShizukuSettings.getStartOnAppPackages()
                val start = StartOnApp.shouldStart(
                    ShizukuSettings.getStartOnApp(),
                    ShizukuStateMachine.isDead(),
                    ShizukuReceiverStarter.canStartInBackground(applicationContext),
                    opened,
                    chosen
                )
                if (start && !AdbStartWorker.isPending(applicationContext)) ShizukuReceiverStarter.start(
                    applicationContext, reason = StartReason.Reason.APP, detail = opened.first { it in chosen }
                )
            }
        }
    }

    private fun armAppOpenCheck(delay: Long = APP_OPEN_CHECK_MS) {
        handler.removeCallbacks(appOpenCheck)
        if (ShizukuSettings.getStartOnApp() && ShizukuStateMachine.isDead() &&
            getSystemService(PowerManager::class.java).isInteractive
        ) {
            appOpenSince = System.currentTimeMillis()
            handler.postDelayed(appOpenCheck, delay)
        }
    }

    // Asks the server for its version every few minutes. Runs only while the setting is on, the server
    // is running and the screen is on; state and screen changes arm it again. A server that fails
    // twice in a row is restarted. The count starts anew when the screen turns off, unless the checks
    // go on then: an alarm wakes the device for them at the chosen interval.
    private val liveness = LivenessProbe()
    private var livenessRun = 0
    private var lastLivenessCheck = SystemClock.elapsedRealtime()
    private val livenessCheck = object : Runnable {
        override fun run() {
            handler.postDelayed(this, LIVENESS_CHECK_MS)
            lastLivenessCheck = SystemClock.elapsedRealtime()
            if (!getSystemService(PowerManager::class.java).isDeviceIdleMode) probeLiveness()
        }
    }

    private fun probeLiveness() {
        val binder = Shizuku.getBinder() ?: return
        val run = ++livenessRun
        // The last call to this server never returned and still holds its thread. Another one would only add a thread.
        if (probing.getAndSet(binder) === binder) {
            onLivenessResult(run, false)
            return
        }
        // A real call: Shizuku.getVersion() answers from its cache. A hung server never returns.
        thread(isDaemon = true) {
            val ok = runCatching { IShizukuService.Stub.asInterface(binder).version }.isSuccess
            probing.compareAndSet(binder, null)
            handler.post { onLivenessResult(run, ok) }
        }
        handler.postDelayed({ onLivenessResult(run, false) }, LIVENESS_TIMEOUT_MS)
    }

    // Takes the first answer of the current run only: the call or its timeout, and none after the check was armed again.
    private fun onLivenessResult(run: Int, ok: Boolean) {
        if (run != livenessRun) return
        livenessRun++
        if (!liveness.onResult(ok)) return
        worker.execute {
            // Never while a start is in progress.
            if (!ShizukuStateMachine.isRunning() || AdbStartWorker.isPending(applicationContext)) return@execute
            // The starter kills the old server itself, as after an app update.
            ShizukuReceiverStarter.start(applicationContext, true, reason = StartReason.Reason.UNRESPONSIVE)
        }
    }

    private fun armLivenessCheck() {
        handler.removeCallbacks(livenessCheck)
        livenessRun++
        val interactive = getSystemService(PowerManager::class.java).isInteractive
        val screenOff = ShizukuSettings.getLivenessScreenOff()
        if (!ShizukuStateMachine.isRunning() || (!interactive && !screenOff)) liveness.reset()
        val armed = ShizukuSettings.getLivenessProbe() && ShizukuStateMachine.isRunning() &&
            ShizukuReceiverStarter.canStartInBackground(applicationContext)
        if (armed && interactive) handler.postDelayed(
            livenessCheck,
            LivenessProbe.nextDelay(LIVENESS_CHECK_MS, lastLivenessCheck, SystemClock.elapsedRealtime())
        )
        val alarms = getSystemService(AlarmManager::class.java)
        if (armed && !interactive && screenOff) alarms.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + ShizukuSettings.getLivenessIntervalMinutes() * 60_000L,
            livenessAlarm()
        ) else alarms.cancel(livenessAlarm())
    }

    private fun livenessAlarm(): PendingIntent = PendingIntent.getService(
        this, 2, Intent(this, WatchdogService::class.java).setAction(ACTION_LIVENESS),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            armAppOpenCheck()
            armLivenessCheck()
        }
    }

    // A crash whose restart has not come up yet. The notification says "restarted", so it waits for the new server.
    @Volatile
    private var recovering = false

    private val stateListener: (ShizukuStateMachine.State) -> Unit = {
        armAppOpenCheck()
        armLivenessCheck()
        if (it == ShizukuStateMachine.State.CRASHED) {
            recovering = true
            getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tsuyu:crash")
                .acquire(REPLACED_LIMIT_MS + 2_000)
            worker.execute {
                // A start from a computer ends the server that runs, and its own one comes a moment later.
                val limit = SystemClock.elapsedRealtime() + REPLACED_LIMIT_MS
                while (ShizukuStateMachine.get() == ShizukuStateMachine.State.CRASHED && SystemClock.elapsedRealtime() < limit) Thread.sleep(100)
                if (ShizukuStateMachine.get() == ShizukuStateMachine.State.CRASHED) {
                    ShizukuReceiverStarter.start(applicationContext, reason = StartReason.Reason.WATCHDOG)
                }
            }
        } else if (it == ShizukuStateMachine.State.RUNNING && recovering) {
            recovering = false
            // Not when the user started it in the end.
            if (StartReason.current()?.reason == StartReason.Reason.WATCHDOG) showCrashNotification()
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning.set(true)
        ShizukuStateMachine.addListener(stateListener)
        registerReceiver(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "ACTION_STOP_SERVICE") {
            // Clear the running flag first so the settings switch reads the new state.
            isRunning.set(false)
            ShizukuSettings.setWatchdog(applicationContext, false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_LIVENESS) {
            // Arms the next alarm first: arming again drops the answer of a check that runs.
            armLivenessCheck()
            // The alarm keeps the device awake only until here. The call and its timeout need longer.
            getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tsuyu:liveness")
                .acquire(LIVENESS_TIMEOUT_MS + 5_000)
            probeLiveness()
            return START_STICKY
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID_WATCHDOG,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(
                NOTIFICATION_ID_WATCHDOG,
                buildNotification()
            )
        }
        handler.removeCallbacks(startupCheck)
        handler.postDelayed(startupCheck, STARTUP_CHECK_DELAY_MS)
        // A freshly started manager may not have the binder of a running server yet.
        armAppOpenCheck(STARTUP_CHECK_DELAY_MS)
        armLivenessCheck()
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(startupCheck)
        handler.removeCallbacks(appOpenCheck)
        handler.removeCallbacks(livenessCheck)
        getSystemService(AlarmManager::class.java).cancel(livenessAlarm())
        livenessRun++
        unregisterReceiver(screenReceiver)
        ShizukuStateMachine.removeListener(stateListener)
        isRunning.set(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val channelId = "shizuku_watchdog"
        ShizukuReceiverStarter.createChannel(this, channelId, "Watchdog", NotificationManager.IMPORTANCE_LOW)

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or 
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        val launchPendingIntent = PendingIntent.getActivity(
            this, 0, launchIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, WatchdogService::class.java).apply {
            action = "ACTION_STOP_SERVICE"
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.watchdog_running))
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentIntent(launchPendingIntent)
            .addAction(
                R.drawable.ic_close_24,
                getString(R.string.watchdog_turn_off),
                stopPendingIntent
            )
            .setOngoing(true)
            .build()
    }

    private fun showCrashNotification() {
        val channelId = CRASH_CHANNEL_ID
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ShizukuReceiverStarter.createChannel(this, channelId, "Crash Reports", NotificationManager.IMPORTANCE_DEFAULT)

        val learnMoreIntent = Intent(Intent.ACTION_VIEW).apply {
            setData(Uri.parse("https://github.com/HyperCriSiS/Tsuyu/blob/master/HELP.md#tsuyu-keeps-stopping"))
        }
        val learnMorePendingIntent = PendingIntent.getActivity(this, 0, learnMoreIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        val disableIntent = SettingsPage.Notifications.NotificationChannel.buildIntent(applicationContext)
        val disablePendingIntent = PendingIntent.getActivity(this, 0, disableIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.watchdog_shizuku_crashed_title))
            .setContentText(getString(R.string.watchdog_shizuku_crashed_text))
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentIntent(learnMorePendingIntent)
            .setAutoCancel(true)
            .addAction(0, getString(R.string.watchdog_shizuku_crashed_action_turn_off_alerts), disablePendingIntent)
            .build()

        nm.notify(NOTIFICATION_ID_CRASH, notification)
    }

    companion object {
        private const val TAG = "ShizukuWatchdog"
        // Gives the server time to hand its binder to a freshly started manager.
        private const val STARTUP_CHECK_DELAY_MS = 10_000L
        private const val APP_OPEN_CHECK_MS = 2_000L
        private const val LIVENESS_CHECK_MS = 5 * 60_000L
        private const val LIVENESS_TIMEOUT_MS = 20_000L
        private const val ACTION_LIVENESS = "ACTION_LIVENESS"
        private const val NOTIFICATION_ID_WATCHDOG = 1001
        private const val NOTIFICATION_ID_CRASH = 1002
        const val CRASH_CHANNEL_ID = "crash_reports"

        private val isRunning = AtomicBoolean(false)

        // The checks and starts block (root shell, WorkManager database, usage events), so they stay
        // off the main thread, and run one after another so that two of them never start twice.
        private val worker = Executors.newSingleThreadExecutor()

        /** How long a server that replaces the one that ended may take to come up. */
        private const val REPLACED_LIMIT_MS = 3_000L

        // The server whose liveness call has not returned yet. Outlives the service, like the thread of the call.
        private val probing = AtomicReference<IBinder?>()

        @JvmStatic
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, WatchdogService::class.java))
            } catch (e: Exception) {
                Log.e("ShizukuApplication", "Failed to start WatchdogService: ${e.message}" )
            }
        }

        @JvmStatic
        fun stop(context: Context) {
            context.stopService(Intent(context, WatchdogService::class.java))
        }

        @JvmStatic
        fun isRunning(): Boolean = isRunning.get()
    }
}