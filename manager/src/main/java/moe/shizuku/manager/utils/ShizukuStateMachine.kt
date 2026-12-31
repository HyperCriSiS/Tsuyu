package moe.shizuku.manager.utils

import moe.shizuku.manager.receiver.WatchdogReturnReceiver
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.utils.UserHandleCompat
import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbPairingService
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.worker.AdbStartWorker
import rikka.shizuku.Shizuku
import rikka.shizuku.server.ServerConstants

private val appContext = ShizukuApplication.appContext

object ShizukuStateMachine {

    enum class State {
        STARTING, RUNNING, STOPPING, STOPPED, CRASHED;

        /** The state after the server died. [idle]: it said before that it exits because nothing used it. */
        internal fun afterDeath(idle: Boolean): State = when (this) {
            // Not through STOPPING: USB debugging stays on, so that a later start needs no computer.
            RUNNING -> if (idle) STOPPED else CRASHED
            STOPPING -> STOPPED
            else -> this
        }

        /** Whether the death of the server ends a stop by the user. Closing the TCP port goes through STOPPING as well. */
        internal fun endsStopByUser(byUser: Boolean): Boolean = this == STOPPING && byUser
    }

    const val ACTION_STATE_CHANGED = "moe.shizuku.privileged.api.STATE_CHANGED"

    private var state = AtomicReference<State>(State.STOPPED)
    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()

    /** Of the last server that this process has had. */
    @Volatile
    private var lastBinder: IBinder? = null
    private const val OLD_SERVER_MS = 10_000L

    init {
        Shizuku.addBinderReceivedListenerSticky(
            Shizuku.OnBinderReceivedListener {
                // During a start the binder may still be the one of the server that the start replaces.
                val starting = get() == State.STARTING
                if (SystemClock.elapsedRealtime() < stopStartUntil) {
                    stopStartUntil = 0
                    ActivityLog.add(ActivityLog.Event.SERVICE_STOPPED, "stopped during start")
                    set(State.STOPPING, byUser = true)
                    runCatching { Shizuku.exit() }
                    return@OnBinderReceivedListener
                }
                // Not whenever the state gets RUNNING: a failed start gives it back to the server from before.
                StartReason.onRunning()
                set(State.RUNNING)
                // A process that has just started gets the server that was there before, and a server may send itself again.
                val binder = Shizuku.getBinder()
                val isNew = binder !== lastBinder &&
                    (lastBinder != null || SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime() > OLD_SERVER_MS)
                lastBinder = binder
                thread {
                    runCatching { AdbStartWorker.cancelWaiting(appContext, isNew) }
                    if (!starting) UpdateRestart.check(appContext)
                }
            }
        )
        Shizuku.addBinderDeadListener(
            Shizuku.OnBinderDeadListener { setDead() }
        )
    }

    fun get(): State = state.get()

    // transform may run more than once, so it must not do anything else. Returns the state from before.
    private fun transition(transform: (State) -> State): State {
        val oldState = state.getAndUpdate(transform)
        val newState = transform(oldState)
        // For automation apps: "running", "stopped" or "crashed", and nothing else.
        if (ActivityLog.onServiceState(newState) && ShizukuSettings.getAnnounceState()) {
            appContext.sendBroadcast(Intent(ACTION_STATE_CHANGED).putExtra("state", newState.name.lowercase()))
        }
        if(oldState != newState) {
            if (newState == State.RUNNING) {
                ShizukuSettings.setServerExpectedBoot(currentBoot())
                // The server forgets the timeout when it stops. A fresh one has none, like the setting when off.
                if (ShizukuSettings.getIdleStop() > 0) sendIdleTimeout()
                idleStopAt = 0
                appContext.getSystemService(NotificationManager::class.java).run {
                    // Each of them says that Tsuyu does not run, and starts it with a tap, also over one that does.
                    cancel(ShizukuReceiverStarter.REMINDER_ID)
                    cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
                    cancel(AdbStartWorker.NOTIFICATION_ID)
                    cancel(AdbPairingService.NOTIFICATION_ID)
                }
            }
            listeners.forEach { it(newState) }
            Log.d("ShizukuStateMachine", newState.toString())
        }
        return oldState
    }

    // Whether STOPPING is a stop by the user, see State.endsStopByUser.
    @Volatile
    private var stoppingByUser = false

    fun set(newState: State, byUser: Boolean = false) {
        if (newState == State.STARTING) stopStartUntil = 0
        stoppingByUser = byUser
        transition { newState }
    }

    private val starts = AtomicInteger()

    /** A start begins. Returns its number for [startEnded]. */
    fun startBegins(): Int {
        val start = starts.incrementAndGet()
        set(State.STARTING)
        return start
    }

    /** A start ended: gives STARTING back, unless a newer start owns the state by now. */
    fun startEnded(start: Int) {
        if (starts.get() != start) return
        // Not pinged: the server that the start was to replace may hang.
        if (get() == State.STARTING) set(if (Shizuku.getBinder()?.isBinderAlive == true) State.RUNNING else State.STOPPED)
    }

    fun currentBoot(): Int = Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)

    // A deliberate stop: the watchdog must not bring the server back.
    fun stopByUser() {
        // The server refuses it from a work profile or another user, so nothing may change before either.
        if (UserHandleCompat.myUserId() != 0) return
        ShizukuSettings.setServerExpectedBoot(-1)
        // Read before the start is canceled, which ends STARTING on another thread.
        if (get() == State.STARTING) stopStartUntil = SystemClock.elapsedRealtime() + STOP_START_LIMIT_MS
        // A pending start (after a boot or an update) must not bring it back either.
        ShizukuReceiverStarter.cancel(appContext)
        WatchdogService.onStopByUser(appContext)
        WatchdogReturnReceiver.onStopByUser()
        // Not pinged, and not asked to exit on this thread: a server that hangs would never answer.
        if (Shizuku.getBinder()?.isBinderAlive != true) {
            // Without a server no death would ever end STOPPING.
            set(State.STOPPED)
            return
        }
        stopAskedAt = SystemClock.elapsedRealtime()
        set(State.STOPPING, byUser = true)
        thread {
            // Android 18 denies this to the app and only the server can do it, so before it exits and not in setDead.
            if (ShizukuSettings.getAutoDisableUsbDebugging() && Build.VERSION.SDK_INT >= 37) {
                SettingsHelper.putGlobal(appContext, Settings.Global.ADB_ENABLED, 0)
            }
            runCatching { Shizuku.exit() }.onFailure {
                // In a work profile or for another user the server refuses and goes on.
                if (it is SecurityException) set(State.RUNNING)
            }
        }
    }

    @Volatile
    private var stopAskedAt = 0L
    private const val STOP_LIMIT_MS = 5_000L

    /** The user stopped the server, and it still lives: it hangs, and only a start that replaces it leads on. */
    fun isStopStuck(): Boolean =
        get() == State.STOPPING && stoppingByUser && SystemClock.elapsedRealtime() - stopAskedAt >= STOP_LIMIT_MS

    // Until when a server that comes up is told to exit again: a stop during a start cannot take back
    // a start command that is already on its way. Its server may come after the end of that start, so only
    // a new start ends this.
    @Volatile
    private var stopStartUntil = 0L
    private const val STOP_START_LIMIT_MS = 60_000L

    /** The server of a start that was stopped is wanted after all. */
    fun keepNextServer() {
        stopStartUntil = 0
    }

    /** Tells the server after how long without use it stops itself, 0 for never. */
    fun sendIdleTimeout() {
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuService")
            data.writeLong(ShizukuSettings.getIdleStop() * 60_000L)
            Shizuku.getBinder()?.transact(ServerConstants.BINDER_TRANSACTION_setIdleTimeout, data, null, IBinder.FLAG_ONEWAY)
        } catch (e: Throwable) {
            Log.w("ShizukuStateMachine", "Failed to send the idle timeout", e)
        } finally {
            data.recycle()
        }
    }

    // When the server said that it exits because it was idle, 0 for not at all. Its death then is a
    // deliberate stop. Holds once and not for long, so that a later crash is not taken for one.
    @Volatile
    private var idleStopAt = 0L
    private const val IDLE_STOP_LIMIT_MS = 60_000L

    fun isIdleStop(): Boolean = idleStopAt.let { it != 0L && SystemClock.elapsedRealtime() - it < IDLE_STOP_LIMIT_MS }

    /** Called by the server right before it exits because it was idle, or when it stays after all. */
    fun onIdleStop(canceled: Boolean) {
        idleStopAt = if (canceled) 0 else SystemClock.elapsedRealtime()
        // A manager that never got the binder sees no death.
        if (!canceled && !Shizuku.pingBinder() && isDead()) {
            ShizukuSettings.setServerExpectedBoot(-1)
            set(State.STOPPED)
        }
    }

    fun setDead() {
        // Read once: the transition may ask twice.
        val idle = isIdleStop()
        // As after a stop by the user: the watchdog must not bring the server back.
        if (idle) ShizukuSettings.setServerExpectedBoot(-1)
        val before = transition { it.afterDeath(idle) }
        // A start replaces the server that died here, so the one that comes up is a start of its own for the log.
        if (before == State.STARTING) ActivityLog.onServerReplaced()
        // Once, and only for the stop that ended here.
        if (before.endsStopByUser(stoppingByUser)) {
            try {
                val permissionGranted = appContext.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
                val shouldDisableUsbDebugging = permissionGranted && ShizukuSettings.getAutoDisableUsbDebugging()
                if (shouldDisableUsbDebugging) {
                    Settings.Global.putInt(appContext.contentResolver, Settings.Global.ADB_ENABLED, 0)
                }
            } catch (e: Exception) {
                Log.w("ShizukuStateMachine", "Failed to disable USB debugging", e)
            }
        }
        idleStopAt = 0
    }
    fun update(): State {
        val state = if (Shizuku.pingBinder()) State.RUNNING else State.STOPPED
        set(state)
        return state
    }

    fun isRunning(): Boolean {
        return get() == State.RUNNING
    }

    /**
     * A process that has just started gets the binder of a running server a moment later. Waits for it until the
     * process is [ms] old, so in an older one not at all. Not for the main thread, which receives the binder.
     */
    fun awaitBinder(ms: Long) {
        while (!isRunning() && SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime() < ms) Thread.sleep(50)
    }

    fun isDead(): Boolean {
        return (get() == State.STOPPED || get() == State.CRASHED) 
    }

    fun addListener(listener: (State) -> Unit) {
        listeners.add(listener)
        listener(state.get())
    }

    fun removeListener(listener: (State) -> Unit) {
        listeners.remove(listener)
    }

    fun asFlow(): Flow<State> = callbackFlow {
        val listener: (State) -> Unit = { trySend(it).isSuccess }
        addListener(listener)
        awaitClose { removeListener(listener) }
    }

}