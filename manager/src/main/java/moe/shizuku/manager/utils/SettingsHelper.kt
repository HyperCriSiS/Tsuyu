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
import rikka.shizuku.Shizuku

object SettingsHelper {

    // Android 17 hides adb_enabled from third-party apps: it reads 0 even when USB debugging is on.
    // Treat it as enabled there and let the connection attempt report a real failure.
    fun isAdbEnabled(context: Context): Boolean {
        return Build.VERSION.SDK_INT >= 37 ||
            Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) > 0
    }

    private const val WIRELESS_DEBUGGING = "adb_wifi_enabled"

    /** Android 17 reads these as 0 to third-party apps, whatever their value is. */
    private fun isHidden(name: String): Boolean =
        Build.VERSION.SDK_INT >= 37 && (name == Settings.Global.ADB_ENABLED || name == WIRELESS_DEBUGGING)

    private const val KEY_DEBUGGING_LOCKED = "debugging_locked"

    /**
     * Newer versions of Android let only the system and adb switch USB and wireless debugging. The running
     * server still can, but a start needs them on already. Known once this system has denied it: the
     * permission it asks for exists on versions that do not enforce it, too.
     */
    fun isDebuggingLocked(): Boolean =
        ShizukuSettings.getLocalPreferences().getString(KEY_DEBUGGING_LOCKED, null) == Build.FINGERPRINT

    /** No start can turn wireless debugging on, so it has to stay on for the next one. */
    fun needsWirelessOn(context: Context): Boolean = needsWirelessOn(
        isDebuggingLocked(), context.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED,
        ShizukuSettings.getLastLaunchMode()
    )

    /** The server grants the permission when it starts. Missing after a start over adb, the manufacturer keeps adb from granting it. */
    internal fun needsWirelessOn(locked: Boolean, granted: Boolean, launchMode: Int): Boolean =
        locked || (!granted && launchMode == ShizukuSettings.LaunchMethod.ADB)

    /** False only when wireless debugging is off for sure. Asks no server, so it never blocks. */
    fun mayBeWireless(context: Context): Boolean =
        isHidden(WIRELESS_DEBUGGING) || Settings.Global.getInt(context.contentResolver, WIRELESS_DEBUGGING, 0) == 1

    /** Whether wireless debugging is on. Null when Android hides it and no server runs to read it. */
    fun isWirelessOn(context: Context): Boolean? = isOn(context, WIRELESS_DEBUGGING)

    /** The same for USB debugging, which [isAdbEnabled] takes for on where Android hides it. */
    fun isUsbOn(context: Context): Boolean? = isOn(context, Settings.Global.ADB_ENABLED)

    private fun isOn(context: Context, name: String): Boolean? =
        if (!isHidden(name)) Settings.Global.getInt(context.contentResolver, name, 0) == 1
        else ServerShell.run("settings", "get", "global", name)?.let { it.trim() == "1" }

    /**
     * Switching it off never takes a running server along: adbd, and a server started over adb with it, ends
     * when USB debugging is off as well, so that goes on first. Where the app may do it, a start makes sure of it.
     */
    fun setWireless(context: Context, on: Boolean): Boolean {
        if (!on && (Build.VERSION.SDK_INT >= 37 || needsWirelessOn(context)) && runCatching { Shizuku.getUid() != 0 }.getOrDefault(false)) {
            val usb = ServerShell.run("settings", "get", "global", Settings.Global.ADB_ENABLED)?.trim()
            if (usb != "1" && !putGlobal(context, Settings.Global.ADB_ENABLED, 1)) return false
        }
        return putGlobal(context, WIRELESS_DEBUGGING, if (on) 1 else 0)
    }

    // Writes a global setting only when it differs, because some ROMs restart adbd on every write.
    // What Android denies to the app, the running server writes.
    fun putGlobal(context: Context, name: String, value: Long): Boolean {
        val cr = context.contentResolver
        if (!isHidden(name) && Settings.Global.getLong(cr, name, Long.MIN_VALUE) == value) return true
        if (name == Settings.Global.ADB_ENABLED) DeathCause.onOwnUsbDebuggingChange()
        if (context.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) try {
            return Settings.Global.putLong(cr, name, value)
        } catch (e: SecurityException) {
            Log.w("SettingsHelper", "Cannot write $name: ${e.message}")
            if (isHidden(name)) ShizukuSettings.getLocalPreferences().edit().putString(KEY_DEBUGGING_LOCKED, Build.FINGERPRINT).apply()
        }
        return ServerShell.run("settings", "put", "global", name, value.toString()) != null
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