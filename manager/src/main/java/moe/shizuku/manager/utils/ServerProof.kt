package moe.shizuku.manager.utils

import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean
import moe.shizuku.manager.ShizukuSettings
import rikka.shizuku.server.ServerConstants

/**
 * Tells the server from an app that hands this app a binder of its own. Such an app gains nothing on
 * the server, but it would decide what is shown here and receive every call meant for the server.
 */
object ServerProof {

    private const val KEY_PROVEN = "server_proven"

    /**
     * Whether a binder is taken as the server.
     *
     * @param senderUid who called the provider. Shell or root proves nothing alone: an app that may call
     * system services calls the provider with the identity of the server.
     * @param proven the binder called back as shell or root, see [prove]
     * @param everProven a server has done so before. Every later server is at least as new and does too.
     * @param updated the app was updated, so a server from before the proof may still run
     */
    internal fun accepts(senderUid: Int, proven: Boolean, everProven: Boolean, updated: Boolean): Boolean =
        isServerUid(senderUid) && (proven || (!everProven && updated))

    private fun isServerUid(uid: Int) = uid == Process.SHELL_UID || uid == Process.ROOT_UID

    /**
     * Asks the binder to call back. Only the server answers a call of this app with a call as shell or
     * root, and it refuses to pass the call of an app on to a binder with the descriptor of the proof.
     */
    private fun prove(binder: IBinder): Boolean {
        val proven = AtomicBoolean()
        val proof = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code != ServerConstants.BINDER_TRANSACTION_proveServer) return super.onTransact(code, data, reply, flags)
                data.enforceInterface(ServerConstants.PROOF_DESCRIPTOR)
                proven.set(isServerUid(Binder.getCallingUid()))
                return true
            }
        }
        proof.attachInterface(null, ServerConstants.PROOF_DESCRIPTOR)
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuService")
            data.writeStrongBinder(proof)
            binder.transact(ServerConstants.BINDER_TRANSACTION_proveServer, data, reply, 0)
        } catch (e: Throwable) {
            return false
        } finally {
            reply.recycle()
            data.recycle()
        }
        return proven.get()
    }

    /** Whether the binder that [senderUid] sent to the provider is the server. */
    fun accepts(context: Context, binder: IBinder, senderUid: Int): Boolean {
        val preferences = ShizukuSettings.getLocalPreferences()
        val proven = prove(binder)
        if (proven) preferences.edit().putBoolean(KEY_PROVEN, true).apply()
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return accepts(senderUid, proven, preferences.getBoolean(KEY_PROVEN, false), info.firstInstallTime != info.lastUpdateTime)
    }
}
