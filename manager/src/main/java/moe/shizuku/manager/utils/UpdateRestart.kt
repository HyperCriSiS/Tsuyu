package moe.shizuku.manager.utils

import android.content.Context
import android.os.Parcel
import android.os.RemoteException
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import rikka.shizuku.Shizuku
import rikka.shizuku.server.ServerConstants

/** After an app update the running server still executes the old code, so replace it, once per app version. */
object UpdateRestart {

    private const val KEY = "update_restart_version"

    /**
     * [serverVersion] is the app version the server was built with, null for a server too old to tell.
     * [restartedFor] is the app version of the last restart, which keeps a failed one from looping.
     */
    internal fun shouldRestart(appVersion: Int, serverVersion: Int?, restartedFor: Int): Boolean =
        serverVersion != appVersion && restartedFor != appVersion

    private fun serverVersion(): Int? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuService")
            val binder = Shizuku.getBinder() ?: throw RemoteException()
            if (!binder.transact(ServerConstants.BINDER_TRANSACTION_getManagerVersionCode, data, reply, 0)) return null
            reply.readException()
            reply.readInt()
        } catch (e: RemoteException) {
            throw e
        } catch (e: Exception) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** Blocks, so not for the main thread. Does nothing without a running server or while one is starting. */
    @Synchronized
    fun check(context: Context) {
        if (UserHandleCompat.myUserId() > 0 || !ShizukuSettings.getRestartAfterUpdate() || !ShizukuStateMachine.isRunning()) return
        // A server that died meanwhile is not restarted: a stopped server stays stopped.
        val serverVersion = try { serverVersion() } catch (e: RemoteException) { return }
        val prefs = ShizukuSettings.getLocalPreferences()
        if (!shouldRestart(BuildConfig.VERSION_CODE, serverVersion, prefs.getInt(KEY, 0))) return
        if (!ShizukuReceiverStarter.canStartInBackground(context)) return

        prefs.edit().putInt(KEY, BuildConfig.VERSION_CODE).apply()
        ActivityLog.add(ActivityLog.Event.UPDATE_RESTART)
        // The starter kills the old server itself. Both start paths switch to STARTING first,
        // so its death is not taken for a crash.
        ShizukuReceiverStarter.start(context, true, reason = StartReason.Reason.UPDATE)
    }
}
