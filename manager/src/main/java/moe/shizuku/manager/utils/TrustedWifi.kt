package moe.shizuku.manager.utils

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.Future
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.Keys.KEY_KEEP_WIRELESS_DEBUGGING
import moe.shizuku.manager.ShizukuSettings.Keys.KEY_TRUSTED_NETWORKS
import moe.shizuku.manager.ShizukuSettings.Keys.KEY_TRUSTED_WIFI_ONLY
import rikka.shizuku.Shizuku

/**
 * Whether wireless debugging stays on after a start, and on which Wi-Fi networks. The running server reads
 * the network names, so the app needs no location access. Never stops a running server, see
 * [SettingsHelper.setWireless].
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

    // Wireless debugging was on in a trusted network, so it goes on again in the next one.
    private const val KEY_RESTORE = "wadb_off_untrusted"

    private const val SERVER_WAIT_MS = 20_000L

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
        ShizukuSettings.getLastLaunchMode() != ShizukuSettings.LaunchMethod.ROOT && SettingsHelper.needsWirelessOn(context)

    /** The network name as stored: without the quotes Android adds. Null when Android hides it or has none. */
    fun normalizeSsid(raw: String?): String? =
        raw?.removeSurrounding("\"")?.trim()?.takeUnless { it.isEmpty() || it == "<unknown ssid>" }

    /** The connected network in the output of "cmd wifi status". */
    internal fun parseConnected(status: String): String? =
        normalizeSsid(status.lineSequence().firstNotNullOfOrNull { CONNECTED.find(it)?.groupValues?.get(1) })

    /** The saved networks in the output of "cmd wifi list-networks". A network can be listed once per security type. */
    internal fun parseSaved(list: String): List<String> =
        list.lineSequence().mapNotNull { SAVED.find(it.trimEnd())?.groupValues?.get(1) }.distinct().toList()

    private val CONNECTED = Regex("^Wifi is connected to (.+)$")
    private val SAVED = Regex("""^\d+\s+(.+?)\s+\S+$""")

    /** The name of the connected Wi-Fi network, null without Wi-Fi or without a server to read it. */
    fun currentSsid(): String? = ServerShell.run("cmd", "wifi", "status")?.let(::parseConnected)

    fun savedNetworks(): List<String> = ServerShell.run("cmd", "wifi", "list-networks")?.let(::parseSaved).orEmpty()

    /**
     * What to do with wireless debugging on the network [ssid]. Nothing without one: Android itself ends
     * wireless debugging together with Wi-Fi.
     *
     * @param restore wireless debugging was on in a trusted network before
     */
    fun onNetworkChange(ssid: String?, trusted: Set<String>, wirelessOn: Boolean, restore: Boolean): Action = when {
        ssid == null -> Action.NONE
        ssid !in trusted && wirelessOn -> Action.TURN_OFF
        ssid in trusted && !wirelessOn && restore -> Action.TURN_ON
        else -> Action.NONE
    }

    /**
     * Whether any network is a Wi-Fi. Next to mobile data, one without internet is never the active network, but it still
     * counts as one for the internet. The own hotspot, which Android 17 lists, and the connection of an app to its
     * device, as a camera, do not: wireless debugging does not work there.
     */
    @Suppress("DEPRECATION")
    fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.allNetworks.mapNotNull(cm::getNetworkCapabilities).any {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    /** Whether Android prefers another network, as mobile data next to a Wi-Fi without internet. A VPN does not tell what it uses. */
    fun isWifiSecondary(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val default = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return !default.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !default.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    /** Wireless debugging is one for the whole device. Another user may have these settings from a backup. */
    private val isMainUser get() = UserHandleCompat.myUserId() == 0

    private var callback: ConnectivityManager.NetworkCallback? = null

    /**
     * Follows Wi-Fi changes while wireless debugging stays on only on trusted networks, and not at all otherwise.
     * The server does the same and wakes this app, see [UsageInsight.onServerEvent]. This is for a device that does
     * not let it.
     */
    @Synchronized
    fun updateWatch(context: Context) {
        if (!isMainUser) return
        val appContext = context.applicationContext
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
        val active = mode() == Mode.TRUSTED
        if (active && callback == null) {
            callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    check(appContext)
                }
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
        UsageInsight.pushOptions()
        check(appContext)
    }

    @Volatile
    private var searched = false

    /** A search turns wireless debugging on. Kept until it is settled whether it goes off again: the process may end first. */
    fun onSearch() {
        searched = true
        ShizukuSettings.setWirelessOnForSearch(true)
    }

    /** At the start of the process: the one before may have ended in a search or a start, and left wireless debugging on. */
    fun afterLostSearch(context: Context) {
        if (ShizukuSettings.getWirelessOnForSearch()) turnOff(context) { !searched }
    }

    /** After a start, even a failed one: wireless debugging goes off again unless it is to stay on here. */
    fun afterStart(context: Context) = turnOff(context) { true }

    /** [wanted]: false once a new search needs it on. */
    private fun turnOff(context: Context, wanted: () -> Boolean) {
        if (!isMainUser) return
        if (mode() == Mode.OFF && Build.VERSION.SDK_INT < 37 &&
            context.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
            if (SettingsHelper.setWireless(context, false)) ShizukuSettings.setWirelessOnForSearch(false)
            return
        }
        // Without the permission only the server can do this. The first one grants it, some devices refuse that.
        // From Android 17 on only the server knows whether adbd survives this, and it may be the only one
        // that may do it. It also reads the network name. It comes up shortly after the start command.
        worker.execute {
            val end = SystemClock.elapsedRealtime() + SERVER_WAIT_MS
            // Not pinged: an old server that hangs would never answer.
            fun running() = Shizuku.getBinder()?.isBinderAlive == true
            while (wanted() && mode() != Mode.ALWAYS && !running() && SystemClock.elapsedRealtime() < end) Thread.sleep(200)
            if (!wanted()) return@execute
            val settled = when (mode()) {
                // A restart may still find the old server, which ends in the middle of it: tried again with the new one.
                Mode.OFF -> {
                    var off = SettingsHelper.setWireless(context, false)
                    while (!off && wanted() && mode() == Mode.OFF && SystemClock.elapsedRealtime() < end) {
                        Thread.sleep(500)
                        off = SettingsHelper.setWireless(context, false)
                    }
                    off
                }
                // With a server, check() decides. Without one the network is unknown.
                Mode.TRUSTED -> running() || SettingsHelper.setWireless(context, false).also { if (it) setRestore(true) }
                Mode.ALWAYS -> true
            }
            if (wanted()) {
                if (settled) ShizukuSettings.setWirelessOnForSearch(false)
            } else if (settled && mode() != Mode.ALWAYS) {
                // A search began meanwhile and needs it.
                SettingsHelper.setWireless(context, true)
            }
        }
    }

    /** The device is on a network that is not trusted, and no server is left to find that out. */
    fun leaveTrusted(context: Context) = worker.execute {
        if (!isMainUser) return@execute
        if (SettingsHelper.setWireless(context, false)) setRestore(true)
    }

    private fun setRestore(restore: Boolean) =
        ShizukuSettings.getPreferences().edit().putBoolean(KEY_RESTORE, restore).apply()

    /** Applies the mode to the network the device is on now. Does nothing without a server. */
    fun check(context: Context): Future<*> = worker.submit {
        if (!isMainUser) return@submit
        val wasOn = ShizukuSettings.getPreferences().getBoolean(KEY_RESTORE, false)
        // Where no later start could turn it on, it goes on as soon as a server runs.
        val restore = wasOn || SettingsHelper.needsWirelessOn(context)
        when (mode()) {
            Mode.OFF -> if (wasOn) setRestore(false)
            Mode.ALWAYS -> if (restore && SettingsHelper.isWirelessOn(context) == false) {
                // Once, so that it stays off when the user turns it off, unless no start could turn it on.
                if (SettingsHelper.setWireless(context, true)) setRestore(false)
            }
            Mode.TRUSTED -> {
                val ssid = currentSsid() ?: return@submit
                val trusted = ShizukuSettings.getTrustedNetworks()
                // Without an answer it counts as on: switching it off once more does no harm.
                val on = SettingsHelper.isWirelessOn(context) ?: true
                when (onNetworkChange(ssid, trusted, on, restore)) {
                    Action.TURN_OFF -> if (SettingsHelper.setWireless(context, false)) setRestore(true)
                    Action.TURN_ON -> SettingsHelper.setWireless(context, true)
                    // Android itself may switch it off when the network changes.
                    Action.NONE -> if (on && !wasOn) setRestore(true)
                }
            }
        }
    }
}
