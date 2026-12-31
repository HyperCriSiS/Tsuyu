package moe.shizuku.manager.utils

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.authorization.sanitizeLabel
import rikka.shizuku.Shizuku
import rikka.shizuku.server.ServerConstants
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** What the apps do with their access: sends the settings to the server and reads what it recorded. */
object UsageInsight {

    const val KEY_ACCESS_LOG = "access_log"
    const val KEY_INDICATOR = "usage_indicator"
    /** Days after which an unused grant is revoked, 0 for never. */
    const val KEY_REVOKE_UNUSED = "revoke_unused"
    private const val CHANNEL = "usage"
    private const val NOTIFICATION_ID = 1451
    private const val CHANNEL_LOST = "access_lost"
    private const val NOTIFICATION_ID_LOST = 1452
    private const val WIFI_CHECK_SECONDS = 15L

    data class Access(val name: String, val count: Int, val first: Long, val last: Long)

    fun isAccessLogEnabled(): Boolean = ShizukuSettings.getPreferences().getBoolean(KEY_ACCESS_LOG, false)

    fun isIndicatorEnabled(): Boolean = ShizukuSettings.getPreferences().getBoolean(KEY_INDICATOR, false)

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

    // One call after another, so that the settings of the last one are what the server ends up with. One that hangs
    // holds up only this thread.
    private val worker = Executors.newSingleThreadExecutor()

    /**
     * The server forgets the settings when it stops, so they are sent on every start and change. It
     * answers with the apps that are using it, see [onServerEvent].
     */
    fun pushOptions() = worker.execute {
        val options = (if (isAccessLogEnabled()) ServerConstants.USAGE_OPTION_ACCESS_LOG else 0) or
            (if (isIndicatorEnabled()) ServerConstants.USAGE_OPTION_INDICATOR else 0) or
            (if (ShizukuSettings.getBlockRequests()) ServerConstants.USAGE_OPTION_BLOCK_REQUESTS else 0) or
            (if (TrustedWifi.mode() == TrustedWifi.Mode.TRUSTED) ServerConstants.USAGE_OPTION_WATCH_WIFI else 0)
        val days = ShizukuSettings.getPreferences().getInt(KEY_REVOKE_UNUSED, 0)
        runCatching {
            transact(ServerConstants.BINDER_TRANSACTION_setUsageOptions, { it.writeInt(options); it.writeInt(days) }) {}
        }
        // Kept for the calls of the server that start this app, when it has no binder to ask yet.
        fetchCallToken()
    }

    private const val KEY_CALL_TOKEN = "server_call_token"

    /** The token of the running server, 0 from a server that is older than this app and has none. Null if it can't be asked. */
    private fun fetchCallToken(): Long? = runCatching {
        transact(ServerConstants.BINDER_TRANSACTION_getCallToken, {}) { if (it.dataAvail() < 8) 0L else it.readLong() }
    }.getOrNull()?.also { ShizukuSettings.getLocalPreferences().edit().putLong(KEY_CALL_TOKEN, it).apply() }

    /**
     * Whether a call carries the token of the server. The shell UID alone proves nothing: an app that may
     * call system services does so with the identity of the server, and could report or request anything.
     *
     * @param known the token kept from before, 0 for none
     * @param fetch asks the server, see [fetchCallToken]
     */
    internal fun callTokenMatches(token: Long, known: Long, fetch: () -> Long?): Boolean {
        if (token != 0L && token == known) return true
        val current = fetch() ?: return false
        return current == 0L || current == token
    }

    /** Whether the server itself made the call these extras came with. */
    fun isFromServer(extras: Bundle?): Boolean = callTokenMatches(
        extras?.getLong(ServerConstants.EXTRA_CALL_TOKEN) ?: 0,
        ShizukuSettings.getLocalPreferences().getLong(KEY_CALL_TOKEN, 0),
        ::fetchCallToken
    )

    /** What the server reports through the provider. */
    fun onServerEvent(extras: Bundle) {
        extras.getStringArrayList(ServerConstants.EXTRA_ACTIVE)?.let { showIndicator(it) }
        extras.getStringArrayList(ServerConstants.EXTRA_REVOKED)?.forEach {
            ActivityLog.add(ActivityLog.Event.ACCESS_REVOKED_UNUSED, label(it))
        }
        extras.getStringArrayList(ServerConstants.EXTRA_BLOCKED)?.forEach {
            ActivityLog.add(ActivityLog.Event.REQUEST_BLOCKED, label(it))
        }
        extras.getStringArrayList(ServerConstants.EXTRA_SERVICE_FAILED)?.forEach {
            ActivityLog.add(ActivityLog.Event.USER_SERVICE_FAILED, label(it))
        }
        if (extras.getBoolean(ServerConstants.EXTRA_GRANTS_LOST)) {
            ActivityLog.add(ActivityLog.Event.ACCESS_LOST)
            tellGrantsLost()
        }
        // Waited for: once the call is over, Android may freeze this app again.
        if (extras.getBoolean(ServerConstants.EXTRA_WIFI)) {
            runCatching { TrustedWifi.check(ShizukuApplication.appContext).get(WIFI_CHECK_SECONDS, TimeUnit.SECONDS) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun tellGrantsLost() {
        val context = ShizukuApplication.appContext
        val nm = NotificationManagerCompat.from(context)
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_LOST, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(context.getString(R.string.tab_apps)).build()
        )
        val text = context.getString(R.string.log_access_lost)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val notification = NotificationCompat.Builder(context, CHANNEL_LOST)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build()
        // Fails without the notification permission. The log has it in any case.
        runCatching { nm.notify(NOTIFICATION_ID_LOST, notification) }
    }

    // An app of another user is not visible here and is shown by its package name.
    fun label(packageName: String): String {
        val pm = ShizukuApplication.appContext.packageManager
        return sanitizeLabel(runCatching { pm.getApplicationInfo(packageName, 0).loadLabel(pm) }.getOrDefault(packageName))
    }

    /** Shows which apps are using Tsuyu right now, or removes the notification if none is. */
    fun showIndicator(packages: List<String>) {
        val context = ShizukuApplication.appContext
        val nm = NotificationManagerCompat.from(context)
        if (packages.isEmpty() || !isIndicatorEnabled()) {
            nm.cancel(NOTIFICATION_ID)
            return
        }
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(context.getString(R.string.settings_usage_indicator)).build()
        )
        val title = if (packages.size > 1) context.getString(R.string.usage_notification_many, packages.size)
        // "Lock Tsuyu" keeps the names of the apps to itself.
        else context.getString(R.string.usage_notification_one, if (ShizukuSettings.getAppLock()) "\u2022\u2022\u2022" else label(packages[0]))
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(title)
            .setContentIntent(PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setOngoing(true)
            .setShowWhen(false)
            .build()
        // Fails without the notification permission.
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    fun accessLog(uid: Int): List<Access> =
        transact(ServerConstants.BINDER_TRANSACTION_getAccessLog, { it.writeInt(uid) }) { reply ->
            List(reply.readInt()) { Access(reply.readString().orEmpty(), reply.readInt(), reply.readLong(), reply.readLong()) }
        }

    fun clearAccessLog(uid: Int) =
        transact(ServerConstants.BINDER_TRANSACTION_clearAccessLog, { it.writeInt(uid) }) {}

    private val lastUses = ConcurrentHashMap<Int, Long>()

    /** Asks the server when the apps last used their access. A server that is older than this app does not tell. */
    fun readLastUses(uids: IntArray) {
        val times = runCatching {
            transact(ServerConstants.BINDER_TRANSACTION_getLastUses, { it.writeIntArray(uids) }) { it.createLongArray() }
        }.getOrNull() ?: return
        uids.zip(times.asIterable()).forEach { (uid, time) -> lastUses[uid] = time }
    }

    /** What the last [readLastUses] said, for the lists: when the app last used its access, 0 if that is not known. */
    fun lastUse(uid: Int): Long = lastUses[uid] ?: 0

    /**
     * What the user left to the app: its scopes and the system services it may call, empty for all. Null
     * from a server that is older than this app and does not know scopes.
     */
    fun scopes(uid: Int): Pair<Int, List<String>>? =
        transact(ServerConstants.BINDER_TRANSACTION_getScopes, { it.writeInt(uid) }) { reply ->
            if (reply.dataAvail() < 4) null else reply.readInt() to reply.createStringArrayList().orEmpty()
        }

    /**
     * Whether the server knows the app. One that is gone loses its entry, and can come back with the same UID.
     * True from a server that does not tell.
     */
    fun hasEntry(uid: Int): Boolean =
        transact(ServerConstants.BINDER_TRANSACTION_getScopes, { it.writeInt(uid) }) { reply ->
            if (reply.dataAvail() >= 4) {
                reply.readInt()
                reply.createStringArrayList()
            }
            reply.dataAvail() < 4 || reply.readInt() != 0
        }

    fun setScopes(uid: Int, scopes: Int, services: List<String>) =
        transact(ServerConstants.BINDER_TRANSACTION_setScopes, { it.writeInt(uid); it.writeInt(scopes); it.writeStringList(services) }) {}
}
