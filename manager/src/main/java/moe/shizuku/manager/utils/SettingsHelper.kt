package moe.shizuku.manager.utils

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.result.ActivityResultLauncher
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.SettingsPage

object SettingsHelper {

    // Android 17 hides adb_enabled from third-party apps: it reads 0 even when USB debugging is on.
    // Treat it as enabled there and let the connection attempt report a real failure.
    fun isAdbEnabled(context: Context): Boolean {
        return Build.VERSION.SDK_INT >= 37 ||
            Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) > 0
    }

    // Writes a global setting only when it differs, because some ROMs restart adbd on every write.
    // Android 17 QPR3 requires MANAGE_DEBUGGING for some keys, so a denied write is logged, not thrown.
    fun putGlobal(context: Context, name: String, value: Long): Boolean {
        val cr = context.contentResolver
        if (Settings.Global.getLong(cr, name, Long.MIN_VALUE) == value) return true
        if (context.checkSelfPermission(WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) return false
        return try {
            Settings.Global.putLong(cr, name, value)
        } catch (e: SecurityException) {
            Log.w("SettingsHelper", "Cannot write $name", e)
            false
        }
    }

    fun enableAdb(context: Context) {
        putGlobal(context, Settings.Global.ADB_ENABLED, 1)
    }

    // After this time without a connection Android forgets an authorized adb key, 0 for never.
    // The setting is device-wide, so only the user changes it, and a start never does.
    private const val ADB_KEY_TIME = "adb_allowed_connection_time"
    private const val KEY_ADB_KEY_TIME_BEFORE = "adb_key_time_before"
    internal const val ADB_KEY_TIME_DEFAULT = 7 * 24 * 60 * 60 * 1000L

    fun isAdbKeyKept(context: Context): Boolean =
        Settings.Global.getLong(context.contentResolver, ADB_KEY_TIME, ADB_KEY_TIME_DEFAULT) == 0L

    /** Turning off restores the value from [before], or the default of Android when it is not known (0). */
    internal fun adbKeyTime(keep: Boolean, before: Long): Long = if (keep) 0 else if (before != 0L) before else ADB_KEY_TIME_DEFAULT

    /** Returns false when the write was denied. */
    fun setAdbKeyKept(context: Context, keep: Boolean): Boolean {
        if (keep == isAdbKeyKept(context)) return true
        val prefs = ShizukuSettings.getPreferences()
        val current = Settings.Global.getLong(context.contentResolver, ADB_KEY_TIME, ADB_KEY_TIME_DEFAULT)
        if (!putGlobal(context, ADB_KEY_TIME, adbKeyTime(keep, prefs.getLong(KEY_ADB_KEY_TIME_BEFORE, 0)))) return false
        prefs.edit().apply { if (keep) putLong(KEY_ADB_KEY_TIME_BEFORE, current) else remove(KEY_ADB_KEY_TIME_BEFORE) }.apply()
        return true
    }

    fun launchOrHighlightWirelessDebugging(context: Context) {
        // Developer options are off: open the page with the build number that unlocks them.
        if (!isAdbEnabled(context) &&
            Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 0
        ) {
            SettingsPage.DeviceInfo.launch(context)
            return
        }
        if (isAdbEnabled(context)) {
            SettingsPage.Developer.WirelessDebugging.launch(context)
        } else SettingsPage.Developer.HighlightWirelessDebugging.launch(context)
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun requestIgnoreBatteryOptimizations(context: Context, launcher: ActivityResultLauncher<Intent>? = null) {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            setData(Uri.parse("package:" + context.packageName))
        }
        if (launcher != null) {
            launcher.launch(intent)
        } else {
            context.startActivity(intent)
        }
    }

}