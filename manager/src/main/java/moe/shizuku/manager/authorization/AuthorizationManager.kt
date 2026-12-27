package moe.shizuku.manager.authorization

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.Manifest
import moe.shizuku.manager.utils.Logger.LOGGER
import moe.shizuku.manager.utils.ShizukuSystemApis
import rikka.shizuku.server.ServerConstants
import rikka.parcelablelist.ParcelableListSlice
import rikka.shizuku.Shizuku
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object AuthorizationManager {

    private const val FLAG_ALLOWED = 1 shl 1
    private const val FLAG_DENIED = 1 shl 2
    private const val MASK_PERMISSION = FLAG_ALLOWED or FLAG_DENIED

    private fun getApplications(userId: Int): List<PackageInfo> {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken("moe.shizuku.server.IShizukuService")
            data.writeInt(userId)
            try {
                Shizuku.getBinder()!!.transact(ServerConstants.BINDER_TRANSACTION_getApplications, data, reply, 0)
            } catch (e: Throwable) {
                throw RuntimeException(e)
            }
            reply.readException()
            @Suppress("UNCHECKED_CAST")
            (ParcelableListSlice.CREATOR.createFromParcel(reply) as ParcelableListSlice<PackageInfo>).list!!
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    fun getPackages(exclude: List<String> = emptyList<String>()): List<PackageInfo> {
        val packages: MutableList<PackageInfo> = ArrayList()
        if (Shizuku.isPreV11() || (Shizuku.getVersion() == 11 && Shizuku.getServerPatchVersion() < 3)) {
            val allPackages: MutableList<PackageInfo> = ArrayList()
            for (user in ShizukuSystemApis.getUsers(useCache = false)) {
                try {
                    allPackages.addAll(ShizukuSystemApis.getInstalledPackages((PackageManager.GET_META_DATA or PackageManager.GET_PERMISSIONS).toLong(), user.id))
                } catch (e: Throwable) {
                    LOGGER.w(e, "getInstalledPackages")
                }
            }
            for (pi in allPackages) {
                if (pi.packageName in exclude) continue
                if (pi.applicationInfo?.metaData?.getBoolean("moe.shizuku.client.V3_SUPPORT") != true) continue
                if (pi.requestedPermissions?.contains(Manifest.permission.API_V23) != true) continue

                packages.add(pi)
            }
        } else {
            packages.addAll(getApplications(-1))
        }
        return packages
    }

    fun granted(packageName: String, uid: Int): Boolean {
        return if (Shizuku.isPreV11()) {
            ShizukuSystemApis.checkPermission(Manifest.permission.API_V23, packageName, uid / 100000) == PackageManager.PERMISSION_GRANTED
        } else {
            (Shizuku.getFlagsForUid(uid, MASK_PERMISSION) and FLAG_ALLOWED) == FLAG_ALLOWED
        }
    }

    /**
     * The decision for a UID from one read of its flags, as a list shows it. A tap acts on what is shown
     * and not on a new read: a timed grant may have run out since, and "off" must never grant.
     */
    class GrantState(flags: Int, now: Long = System.currentTimeMillis()) {
        val granted = flags and FLAG_ALLOWED != 0
        /** The user chose "Don't ask again": requests of the UID are denied without a dialog. */
        val denied = flags and FLAG_DENIED != 0

        /** When a timed grant ends as wall clock time, 0 without one. */
        val timedUntil = (flags ushr ServerConstants.TIMED_SECONDS_SHIFT).let { seconds ->
            if (granted || flags and ServerConstants.FLAG_TIMED == 0 || seconds <= 0) 0 else now + seconds * 1000L
        }

        /** Allowed for good or for a limited time. */
        val on get() = granted || timedUntil > 0
    }

    private val states = ConcurrentHashMap<String, GrantState>()

    /** Asks the server, so not on the main thread, which one that hangs would freeze. One at a time, so that [lastState] is the newest. */
    @Synchronized
    fun state(packageName: String, uid: Int): GrantState {
        val key = ScopeTemplates.knownKey(packageName, uid)
        return runCatching {
            if (Shizuku.isPreV11()) {
                GrantState(if (granted(packageName, uid)) FLAG_ALLOWED else 0)
            } else {
                GrantState(Shizuku.getFlagsForUid(uid, MASK_PERMISSION or ServerConstants.FLAG_TIMED))
            }
        }.onSuccess { states[key] = it }.onFailure { states.remove(key) }.getOrThrow()
    }

    /** What the last [state] said, for the lists. Null when it failed: then nothing is known, which is not the same as off. */
    fun lastState(packageName: String, uid: Int): GrantState? = states[ScopeTemplates.knownKey(packageName, uid)]

    private val changes = Executors.newSingleThreadExecutor()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** How many changes have not ended yet. Only for the main thread. */
    var pendingChanges = 0
        private set

    /** Runs [work], which changes the access of apps, after all changes before it, and then [done] on the main thread, where this is called. */
    fun change(work: () -> Unit, done: () -> Unit) {
        pendingChanges++
        changes.execute {
            runCatching(work)
            main.post {
                pendingChanges--
                done()
            }
        }
    }

    /**
     * [configOnly]: "Allow anyway" where adb may not grant the runtime permission; the server stores the grant only.
     * [template]: the user turns the app on in a list, so it first gets the template for new apps. If that
     * fails, nothing is granted and this throws [TemplateNotAppliedException].
     */
    fun grant(packageName: String, uid: Int, configOnly: Boolean = false, template: Boolean = false) {
        if (Shizuku.isPreV11()) {
            ShizukuSystemApis.grantRuntimePermission(packageName, Manifest.permission.API_V23, uid / 100000)
        } else {
            if (template && !ScopeTemplates.applyToNewApp(packageName, uid)) throw TemplateNotAppliedException()
            val mark = if (configOnly) ServerConstants.FLAG_CONFIG_ONLY else 0
            Shizuku.updateFlagsForUid(uid, MASK_PERMISSION or mark, FLAG_ALLOWED or mark)
            ScopeTemplates.markKnown(packageName, uid)
        }
    }

    /** The limits of the template for new apps could not be stored, so the app got no access. */
    class TemplateNotAppliedException : IllegalStateException("The template for new apps could not be applied")

    fun revoke(packageName: String, uid: Int) {
        if (Shizuku.isPreV11()) {
            ShizukuSystemApis.revokeRuntimePermission(packageName, Manifest.permission.API_V23, uid / 100000)
        } else {
            Shizuku.updateFlagsForUid(uid, MASK_PERMISSION, 0)
        }
    }
}
