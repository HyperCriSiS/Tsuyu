package moe.shizuku.manager.utils

import android.Manifest
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.SystemProperties
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import com.topjohnwu.superuser.Shell
import java.io.File

private val appContext = ShizukuApplication.appContext

object EnvironmentUtils {

    @JvmStatic
    fun isWatch(): Boolean {
        return (appContext.getSystemService(UiModeManager::class.java).currentModeType
                == Configuration.UI_MODE_TYPE_WATCH)
    }

    @JvmStatic
    fun isTelevision(): Boolean {
        return (appContext.getSystemService(UiModeManager::class.java).currentModeType
                == Configuration.UI_MODE_TYPE_TELEVISION ||
                appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK))
    }

    fun isTlsSupported(): Boolean {
        return if (isTelevision())
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            else Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    }

    // Known from the first shell on. Asking again would open another one, see [closeRootShell].
    // Without an su none is opened at all, as it would only stay open as a shell without root.
    fun isRooted(): Boolean {
        return Shell.isAppGrantedRoot() == true || hasSu() && Shell.getShell().isRoot
    }

    /** Not remembered: some root managers show their su only to an app that has been allowed. */
    private fun hasSu(): Boolean = System.getenv("PATH").orEmpty().split(':').any { File(it, "su").canExecute() }

    /** Only a start needs root, so its shell does not stay open. What still runs in it ends first. */
    fun closeRootShell() {
        runCatching { Shell.getCachedShell()?.waitAndClose() }
    }

    /**
     * adbd takes `adb root` only on a debuggable build, as most custom ROMs are. Newer versions of Android keep that
     * property from apps, but not the type of the build.
     */
    fun isAdbRootSupported(): Boolean = Build.TYPE != "user" || SystemProperties.getInt("ro.debuggable", 0) == 1

    // Android 17 (SDK 37) gates local-network access behind ACCESS_LOCAL_NETWORK;
    // Android 16 (SDK 36) uses NEARBY_WIFI_DEVICES. Without a runtime grant the OS
    // intercepts mDNS discovery and connections with a "choose a device" picker.
    fun localNetworkPermission(): String? = when {
        Build.VERSION.SDK_INT >= 37 -> "android.permission.ACCESS_LOCAL_NETWORK"
        Build.VERSION.SDK_INT >= 36 -> Manifest.permission.NEARBY_WIFI_DEVICES
        else -> null
    }

    fun getAdbTcpPort(): Int {
        var port = SystemProperties.getInt("service.adb.tcp.port", -1)
        if (port == -1) port = SystemProperties.getInt("persist.adb.tcp.port", -1)
        if (port == -1 && isTelevision() && !isTlsSupported()) port = ShizukuSettings.getTcpPort()
        return port
    }
}
