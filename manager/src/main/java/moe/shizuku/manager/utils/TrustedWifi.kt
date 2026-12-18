package moe.shizuku.manager.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.provider.Settings
import moe.shizuku.manager.ShizukuSettings

/** Limits wireless debugging to the Wi-Fi networks the user trusts. Never stops a running server. */
object TrustedWifi {

    enum class Action { NONE, TURN_OFF, TURN_ON }

    private const val KEY_TURNED_OFF = "wadb_off_untrusted"

    /** The network name as stored: without the quotes Android adds. Null when Android hides it or has none. */
    fun normalizeSsid(raw: String?): String? =
        raw?.removeSurrounding("\"")?.takeUnless { it.isEmpty() || it == "<unknown ssid>" }

    /** Whether wireless debugging may be on. A name that cannot be read is never trusted. */
    fun mayEnable(trustedOnly: Boolean, ssid: String?, trusted: Set<String>): Boolean =
        !trustedOnly || (ssid != null && ssid in trusted)

    /**
     * What to do with wireless debugging after the Wi-Fi network changed.
     *
     * @param active        the setting and "Keep wireless debugging on" are both on
     * @param turnedOffHere wireless debugging is off because the device left a trusted network
     */
    fun onNetworkChange(active: Boolean, trusted: Boolean, wirelessOn: Boolean, turnedOffHere: Boolean): Action = when {
        !active -> Action.NONE
        !trusted && wirelessOn -> Action.TURN_OFF
        trusted && !wirelessOn && turnedOffHere -> Action.TURN_ON
        else -> Action.NONE
    }

    fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    @Suppress("DEPRECATION")
    fun currentSsid(context: Context): String? = runCatching {
        normalizeSsid(context.applicationContext.getSystemService(WifiManager::class.java).connectionInfo?.ssid)
    }.getOrNull()

    // The network name is read only while the setting is on.
    fun mayEnable(context: Context): Boolean = !ShizukuSettings.getTrustedWifiOnly() ||
        mayEnable(true, currentSsid(context), ShizukuSettings.getTrustedNetworks())

    private var callback: ConnectivityManager.NetworkCallback? = null

    /** Follows Wi-Fi changes while the setting and "Keep wireless debugging on" are both on, and not at all otherwise. */
    @Synchronized
    fun updateWatch(context: Context) {
        val appContext = context.applicationContext
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
        val active = ShizukuSettings.getTrustedWifiOnly() && ShizukuSettings.getKeepWirelessDebugging()
        if (active == (callback != null)) return
        if (!active) {
            cm.unregisterNetworkCallback(callback!!)
            callback = null
            ShizukuSettings.getPreferences().edit().remove(KEY_TURNED_OFF).apply()
            return
        }
        callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = check(appContext)
            override fun onLost(network: Network) = check(appContext)
        }
        val wifi = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        cm.registerNetworkCallback(wifi, callback!!)
    }

    private fun check(context: Context) {
        val prefs = ShizukuSettings.getPreferences()
        val active = ShizukuSettings.getTrustedWifiOnly() && ShizukuSettings.getKeepWirelessDebugging()
        val action = onNetworkChange(
            active,
            trusted = !active || mayEnable(context),
            wirelessOn = Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1,
            turnedOffHere = prefs.getBoolean(KEY_TURNED_OFF, false)
        )
        if (action == Action.NONE) return
        val on = action == Action.TURN_ON
        if (SettingsHelper.putGlobal(context, "adb_wifi_enabled", if (on) 1 else 0)) {
            prefs.edit().putBoolean(KEY_TURNED_OFF, !on).apply()
        }
    }
}
