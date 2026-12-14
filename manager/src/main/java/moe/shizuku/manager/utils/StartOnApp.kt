package moe.shizuku.manager.utils

import android.Manifest.permission.PACKAGE_USAGE_STATS
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Process
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/** Starts the server when one of the apps the user chose comes to the foreground. */
object StartOnApp {

    // AppOpsManager.OP_GET_USAGE_STATS
    private const val OP_GET_USAGE_STATS = 43

    /**
     * @param serverDown           the server is stopped and no start is under way
     * @param canStartInBackground a start needs no visible app (root or an open TCP port)
     * @param opened               the packages that came to the foreground
     */
    fun shouldStart(
        enabled: Boolean,
        serverDown: Boolean,
        canStartInBackground: Boolean,
        opened: Collection<String>,
        chosen: Set<String>
    ): Boolean = enabled && serverDown && canStartInBackground && opened.any { it in chosen }

    /** The packages that came to the foreground between the two times. Empty without usage access. */
    @Suppress("DEPRECATION")
    fun openedApps(context: Context, since: Long, until: Long): Set<String> {
        val opened = HashSet<String>()
        val events = context.getSystemService(UsageStatsManager::class.java).queryEvents(since, until) ?: return opened
        val event = UsageEvents.Event()
        while (events.getNextEvent(event)) {
            if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) opened += event.packageName
        }
        return opened
    }

    @Suppress("DEPRECATION")
    fun hasUsageAccess(context: Context): Boolean {
        val mode = context.getSystemService(AppOpsManager::class.java)
            .checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED || (mode == AppOpsManager.MODE_DEFAULT &&
            context.checkSelfPermission(PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED)
    }

    /**
     * Gives the manager usage access through the running server, like
     * "appops set <package> GET_USAGE_STATS allow".
     *
     * @return whether the manager has usage access afterwards
     */
    fun allowUsageAccess(context: Context): Boolean {
        runCatching {
            val binder = ShizukuBinderWrapper(SystemServiceHelper.getSystemService(Context.APP_OPS_SERVICE))
            val service = Class.forName("com.android.internal.app.IAppOpsService\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
            service.javaClass
                .getMethod("setMode", Int::class.java, Int::class.java, String::class.java, Int::class.java)
                .invoke(service, OP_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_ALLOWED)
        }
        return hasUsageAccess(context)
    }
}
