package moe.shizuku.manager.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.util.concurrent.Executors
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.Keys.KEY_KEEP_WIRELESS_DEBUGGING
import moe.shizuku.manager.ShizukuSettings.Keys.KEY_TRUSTED_NETWORKS
import moe.shizuku.manager.ShizukuSettings.Keys.KEY_TRUSTED_WIFI_ONLY

/**
 * Whether wireless debugging stays on after a start, and on which Wi-Fi networks. The running server reads
 * the network names, so the app needs no location access. Never stops a running server.
 */
object TrustedWifi {

    /** Stored as the two switches this was before, so that settings and backups of older versions still fit. */
    enum class Mode(val keep: Boolean, val trustedOnly: Boolean) {
        OFF(false, false), TRUSTED(true, true), ALWAYS(true, false);

        companion object {
            fun of(keep: Boolean, trustedOnly: Boolean): Mode = when {
                !keep -> OFF
                trustedOnly -> TRUSTED
                else -> ALWAYS
            }
        }
    }

    enum class Action { NONE, TURN_OFF, TURN_ON }

    private const val KEY_TURNED_OFF = "wadb_off_untrusted"

    // Reading the network asks the server, which must not block the main thread. One after another, so that
    // the last network change wins.
    private val worker = Executors.newSingleThreadExecutor()

    fun mode(): Mode = Mode.of(ShizukuSettings.getKeepWirelessDebugging(), ShizukuSettings.getTrustedWifiOnly())

    /** [networks]: the new trusted networks, null to leave them as they are. */
    fun setMode(mode: Mode, networks: Set<String>? = null) {
        val edit = ShizukuSettings.getPreferences().edit()
            .putBoolean(KEY_KEEP_WIRELESS_DEBUGGING, mode.keep)
            .putBoolean(KEY_TRUSTED_WIFI_ONLY, mode.trustedOnly)
        if (networks != null) edit.putStringSet(KEY_TRUSTED_NETWORKS, networks)
        edit.apply()
    }

    /** Start on boot is on, but wireless debugging goes off after each start, and Android lets no app turn it on again. */
    fun breaksStartOnBoot(context: Context): Boolean = mode() == Mode.OFF && ShizukuSettings.getStartOnBoot(context) &&
        ShizukuSettings.getLastLaunchMode() != ShizukuSettings.LaunchMethod.ROOT && SettingsHelper.isDebuggingLocked()

    /** The network name as stored: without the quotes Android adds. Null when Android hides it or has none. */
    fun normalizeSsid(raw: String?): String? =
        raw?.removeSurrounding("\"")?.takeUnless { it.isEmpty() || it == "<unknown ssid>" }

    /** The connected network in the output of "cmd wifi status". */
    internal fun parseConnected(status: String): String? =
        normalizeSsid(status.lineSequence().firstNotNullOfOrNull { CONNECTED.find(it)?.groupValues?.get(1) })

    /** The saved networks in the output of "cmd wifi list-networks". A network can be listed once per security type. */
    internal fun parseSaved(list: String): List<String> =
        list.lineSequence().mapNotNull { normalizeSsid(SAVED.find(it.trimEnd())?.groupValues?.get(1)) }.distinct().toList()

    private val CONNECTED = Regex("^Wifi is connected to (.+)$")
    private val SAVED = Regex("""^\d+\s+(.+?)\s+\S+$""")

    /** The name of the connected Wi-Fi network, null without Wi-Fi or without a server to read it. */
    fun currentSsid(): String? = ServerShell.run("cmd", "wifi", "status")?.let(::parseConnected)

    fun savedNetworks(): List<String> = ServerShell.run("cmd", "wifi", "list-networks")?.let(::parseSaved).orEmpty()

    /**
     * What to do with wireless debugging on the network [ssid]. Nothing without one: Android itself ends
     * wireless debugging together with Wi-Fi.
     *
     * @param turnedOffHere wireless debugging is off because the device left a trusted network
     */
    fun onNetworkChange(ssid: String?, trusted: Set<String>, wirelessOn: Boolean, turnedOffHere: Boolean): Action = when {
        ssid == null -> Action.NONE
        ssid !in trusted && wirelessOn -> Action.TURN_OFF
        ssid in trusted && !wirelessOn && turnedOffHere -> Action.TURN_ON
        else -> Action.NONE
    }

    fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    private var callback: ConnectivityManager.NetworkCallback? = null

    /** Follows Wi-Fi changes while wireless debugging stays on only on trusted networks, and not at all otherwise. */
    @Synchronized
    fun updateWatch(context: Context) {
        val appContext = context.applicationContext
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
        val active = mode() == Mode.TRUSTED
        if (active && callback == null) {
            callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = check(appContext)
            }
            val wifi = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            cm.registerNetworkCallback(wifi, callback!!)
        } else if (!active && callback != null) {
            cm.unregisterNetworkCallback(callback!!)
            callback = null
        }
        check(appContext)
    }

    @Volatile
    private var offAfterStart = false

    /**
     * After a start: wireless debugging goes off again unless it is to stay on. Where only the server may
     * switch it, that happens once the server is here, see [onServerRunning].
     */
    fun afterStart(context: Context) {
        if (mode() != Mode.OFF) return
        offAfterStart = true
        if (SettingsHelper.setWireless(context, false)) offAfterStart = false
    }

    fun onServerRunning(context: Context) {
        if (offAfterStart) worker.execute {
            offAfterStart = false
            SettingsHelper.setWireless(context, false)
        }
        check(context)
    }

    private fun check(context: Context) = worker.execute {
        val prefs = ShizukuSettings.getPreferences()
        val turnedOffHere = prefs.getBoolean(KEY_TURNED_OFF, false)
        val action = when (mode()) {
            Mode.OFF -> Action.NONE
            Mode.ALWAYS -> if (turnedOffHere) Action.TURN_ON else Action.NONE
            Mode.TRUSTED -> {
                // Without an answer it counts as on: switching it off once more does no harm.
                val on = SettingsHelper.isWirelessOn(context) ?: true
                onNetworkChange(currentSsid(), ShizukuSettings.getTrustedNetworks(), on, turnedOffHere)
            }
        }
        if (action != Action.NONE) {
            val on = action == Action.TURN_ON
            if (SettingsHelper.setWireless(context, on)) prefs.edit().putBoolean(KEY_TURNED_OFF, !on).apply()
        } else if (turnedOffHere && mode() == Mode.OFF) {
            prefs.edit().remove(KEY_TURNED_OFF).apply()
        }
    }
}
