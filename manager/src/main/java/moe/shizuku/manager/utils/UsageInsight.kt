package moe.shizuku.manager.utils

import android.os.Parcel
import moe.shizuku.manager.ShizukuSettings
import rikka.shizuku.Shizuku
import rikka.shizuku.server.ServerConstants

/** What the apps do with their access: sends the settings to the server and reads what it recorded. */
object UsageInsight {

    const val KEY_ACCESS_LOG = "access_log"

    data class Access(val name: String, val count: Int, val first: Long, val last: Long)

    fun isAccessLogEnabled(): Boolean = ShizukuSettings.getPreferences().getBoolean(KEY_ACCESS_LOG, false)

    private fun <T> transact(code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): T {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuService")
            write(data)
            Shizuku.getBinder()!!.transact(code, data, reply, 0)
            reply.readException()
            read(reply)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** The server forgets the settings when it stops, so they are sent on every start and change. */
    fun pushOptions() {
        val options = if (isAccessLogEnabled()) ServerConstants.USAGE_OPTION_ACCESS_LOG else 0
        runCatching { transact(ServerConstants.BINDER_TRANSACTION_setUsageOptions, { it.writeInt(options) }) {} }
    }

    fun accessLog(uid: Int): List<Access> =
        transact(ServerConstants.BINDER_TRANSACTION_getAccessLog, { it.writeInt(uid) }) { reply ->
            List(reply.readInt()) { Access(reply.readString().orEmpty(), reply.readInt(), reply.readLong(), reply.readLong()) }
        }

    fun clearAccessLog(uid: Int) =
        transact(ServerConstants.BINDER_TRANSACTION_clearAccessLog, { it.writeInt(uid) }) {}
}
