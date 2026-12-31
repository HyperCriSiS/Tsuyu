package moe.shizuku.manager.utils

import android.content.Context
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.starter.Starter
import rikka.shizuku.Shizuku
import rikka.shizuku.server.ServerConstants

/** After an app update the running server still executes the old code, so replace it, once per app version. */
object UpdateRestart {

    private const val KEY = "update_restart_version"
    private const val KEY_RETRIED = "update_restart_retried"
    private const val STARTER_WAIT_S = 20L
    private const val DEATH_WAIT_MS = 2_000L
    private const val SUCCESSOR_WAIT_MS = 20_000L

    /**
     * [serverVersion] is the app version the server was built with, null for a server too old to tell.
     * [restartedFor] is the app version of the last restart, which keeps a failed one from looping.
     */
    internal fun shouldRestart(appVersion: Int, serverVersion: Int?, restartedFor: Int): Boolean =
        serverVersion != appVersion && restartedFor != appVersion

    /** Whether the failed restart for [appVersion] may be tried again: once, so a start that always fails does not loop. */
    internal fun mayRetry(appVersion: Int, restartedFor: Int, retriedFor: Int): Boolean =
        restartedFor == appVersion && retriedFor != appVersion

    /** The name of the app version with [code], as build.gradle makes it, without "-tsuyu". Null before 14.2.1, which counted otherwise. */
    internal fun versionName(code: Int): String? {
        if (code < 1_402_010_000) return null
        val version = code / 10000
        return "${version / 10000}.${version / 100 % 100}.${version % 100}" + if (code % 10000 < 5000) "-beta" else ""
    }

    /** A start by root or by adb replaces only a server of its own kind, not one started in another way. */
    internal fun sameKind(serverUid: Int, root: Boolean): Boolean = serverUid == if (root) 0 else 2000

    /** Null for a server that does not know the transaction. Throws when the answer is not readable. */
    internal fun serverVersion(): Int? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuService")
            if (!Shizuku.getBinder()!!.transact(ServerConstants.BINDER_TRANSACTION_getManagerVersionCode, data, reply, 0)) return null
            reply.readException()
            reply.readInt()
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** A replace event may recover a server lost during the update if it was expected to run. */
    internal fun mayRecoverMissingServer(
        afterPackageReplaced: Boolean, currentBoot: Int, expectedBoot: Int, tcpMode: Boolean,
    ): Boolean = afterPackageReplaced && currentBoot >= 0 && currentBoot == expectedBoot && tcpMode

    /** Checks the old server or its TCP transport on a background thread. */
    @Synchronized
    fun check(context: Context, afterPackageReplaced: Boolean = false) {
        if (UserHandleCompat.myUserId() > 0 || !ShizukuSettings.getRestartAfterUpdate()) return
        val prefs = ShizukuSettings.getLocalPreferences()
        val restartedFor = prefs.getInt(KEY, 0)
        if (restartedFor == BuildConfig.VERSION_CODE) return

        val launchMode = ShizukuSettings.getLastLaunchMode()
        val tcpMode = launchMode == ShizukuSettings.LaunchMethod.ADB && ShizukuSettings.getTcpMode()
        val hasLiveTcpPort by lazy { tcpMode && runBlocking { findListeningAdbTcpPort() } != null }
        val canStart by lazy {
            ShizukuReceiverStarter.canStartInBackground(context) ||
                (ShizukuReceiverStarter.canStartInBackground(context, allowConfiguredTcp = tcpMode) && hasLiveTcpPort)
        }

        val state = ShizukuStateMachine.get()
        val serverVersion = when (state) {
            ShizukuStateMachine.State.RUNNING -> try {
                serverVersion()
            } catch (e: Exception) {
                return
            }
            ShizukuStateMachine.State.STOPPED, ShizukuStateMachine.State.CRASHED -> {
                val boot = ShizukuStateMachine.currentBoot()
                if (!canStart || !mayRecoverMissingServer(afterPackageReplaced, boot, ShizukuSettings.getServerExpectedBoot(), tcpMode) ||
                    !hasLiveTcpPort) return
                // A manual stop or start may have happened while probing.
                if (ShizukuStateMachine.get() != state || ShizukuSettings.getServerExpectedBoot() != boot) return
                null
            }
            else -> return
        }
        if (!shouldRestart(BuildConfig.VERSION_CODE, serverVersion, restartedFor)) return

        val old = Shizuku.getBinder()
        if (state == ShizukuStateMachine.State.RUNNING && old == null) return
        prefs.edit().putInt(KEY, BuildConfig.VERSION_CODE).apply()
        if (state == ShizukuStateMachine.State.RUNNING) {
            val sameKind = runCatching { sameKind(Shizuku.getUid(), launchMode == ShizukuSettings.LaunchMethod.ROOT || ShizukuSettings.isServerOverAdbRoot()) }.getOrDefault(false)
            StartReason.onStart(StartReason.Reason.UPDATE)
            if (replaceThroughServer(old!!)) return
            // Stopped by the user meanwhile.
            if (ShizukuSettings.getServerExpectedBoot() != ShizukuStateMachine.currentBoot()) return
            if (!old.isBinderAlive) {
                // Not forced: the successor may still come, only later than expected.
                ShizukuReceiverStarter.start(context, reason = StartReason.Reason.UPDATE)
                return
            }
            if (!sameKind || !canStart) {
                ActivityLog.add(ActivityLog.Event.START_FAILED, "the server did not start a new one")
                return onStartFailed()
            }
        }
        // The starter kills the old server itself. Both start paths switch to STARTING first,
        // so its death is not taken for a crash.
        ShizukuReceiverStarter.start(context, true, reason = StartReason.Reason.UPDATE)
    }

    /**
     * The running server starts its successor, which ends it. Unlike a start over adb this needs no network,
     * no open port and no permission. False when no new server came.
     */
    private fun replaceThroughServer(old: IBinder): Boolean {
        val start = ShizukuStateMachine.startBegins()
        try {
            // Without output: the server that would pass it on dies in the middle.
            ServerShell.run("sh", "-c", "exec ${Starter.internalCommand} >/dev/null 2>&1", timeoutSeconds = STARTER_WAIT_S)
            // The news of its death may come after the end of the command.
            val death = SystemClock.elapsedRealtime() + DEATH_WAIT_MS
            while (old.isBinderAlive && SystemClock.elapsedRealtime() < death) Thread.sleep(50)
            if (old.isBinderAlive) {
                StartReason.onFailed()
                return false
            }
            val end = SystemClock.elapsedRealtime() + SUCCESSOR_WAIT_MS
            // Also after a stop by the user: the state machine then stops a server that still comes.
            while (!ShizukuStateMachine.isRunning() && SystemClock.elapsedRealtime() < end) Thread.sleep(250)
            return ShizukuStateMachine.isRunning()
        } finally {
            ShizukuStateMachine.startEnded(start)
        }
    }

    /** A start failed for good. If it was the restart for this app version, the next binder may try once more. */
    fun onStartFailed() {
        StartReason.onFailed()
        val prefs = ShizukuSettings.getLocalPreferences()
        if (!mayRetry(BuildConfig.VERSION_CODE, prefs.getInt(KEY, 0), prefs.getInt(KEY_RETRIED, 0))) return
        prefs.edit().remove(KEY).putInt(KEY_RETRIED, BuildConfig.VERSION_CODE).apply()
    }
}
