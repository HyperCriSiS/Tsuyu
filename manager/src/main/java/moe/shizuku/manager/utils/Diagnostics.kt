package moe.shizuku.manager.utils

import moe.shizuku.manager.ShizukuSettings.Keys

/** The checks on the diagnostics screen, decided from plain values so that they can be tested. */
object Diagnostics {

    enum class Status { OK, WARNING, PROBLEM }

    enum class Id { DEVELOPER_OPTIONS, USB_DEBUGGING, WIRELESS_DEBUGGING, WIFI, USB_DEFAULT, BATTERY, NOTIFICATIONS, LOCAL_NETWORK, START_ON_BOOT, ADVANCED_PROTECTION, SERVICE }

    enum class Transport { ROOT, TCP, WIRELESS, USB }

    data class Check(val id: Id, val status: Status)

    /**
     * @param wirelessSupported wireless debugging or a TCP port can start Tsuyu without a computer
     * @param tlsSupported      the device has wireless debugging
     * @param localNetwork      whether local network access is granted, null where Android does not ask for it
     * @param startOnBoot       null where the device cannot start on boot
     * @param usbKnown          false where Android hides whether USB debugging and the developer options are on
     * @param wirelessKnown     false where Android hides whether wireless debugging is on
     * @param wirelessNeeded    start on boot works only if wireless debugging stays on, and it goes off after a start
     * @param usbSwitches       Android switches USB with the screen lock, see [UsbDefault]. Null while not known
     * @param advancedProtection Advanced Protection is on. Then only the running service can install an update
     * @param transport         how the running service was started, null while it is not running
     */
    data class Input(
        val developerOptions: Boolean,
        val env: AdbEnvironment,
        val wirelessSupported: Boolean,
        val onWifi: Boolean,
        val batteryExempt: Boolean,
        val notifications: Boolean,
        val localNetwork: Boolean?,
        val startOnBoot: Boolean?,
        val transport: Transport?,
        val tlsSupported: Boolean = true,
        val usbKnown: Boolean = true,
        val wirelessKnown: Boolean = true,
        val wirelessNeeded: Boolean = false,
        val usbSwitches: Boolean? = null,
        val advancedProtection: Boolean = false,
    )

    fun evaluate(input: Input): List<Check> = with(input) {
        val root = env.root
        buildList {
            // A service that runs proves that the developer options are on. Without it nothing is known where Android hides them.
            if (usbKnown || root || transport != null) {
                add(Check(Id.DEVELOPER_OPTIONS, if (developerOptions || root || env.adbdAlive || transport != null) Status.OK else Status.PROBLEM))
            }
            if (!root) {
                if (usbKnown) add(Check(Id.USB_DEBUGGING, when {
                    env.usbDebugging -> Status.OK
                    wirelessSupported -> Status.WARNING
                    else -> Status.PROBLEM
                }))
                if (wirelessSupported) {
                    if (tlsSupported && (wirelessKnown || transport == Transport.TCP)) {
                        add(Check(Id.WIRELESS_DEBUGGING, if (env.wirelessDebugging || transport == Transport.TCP) Status.OK else Status.WARNING))
                    }
                    // "Not connected to Wi-Fi" reads like a fault, also next to a check mark.
                    if (onWifi || env.wifiRequired) add(Check(Id.WIFI, if (onWifi) Status.OK else Status.PROBLEM))
                }
            }
            if (usbSwitches != null && !root) add(Check(Id.USB_DEFAULT, if (usbSwitches) Status.WARNING else Status.OK))
            add(Check(Id.BATTERY, if (batteryExempt) Status.OK else Status.WARNING))
            add(Check(Id.NOTIFICATIONS, if (notifications) Status.OK else Status.WARNING))
            if (localNetwork != null && !root) {
                add(Check(Id.LOCAL_NETWORK, when {
                    localNetwork -> Status.OK
                    startOnBoot == true -> Status.PROBLEM
                    else -> Status.WARNING
                }))
            }
            if (startOnBoot != null) {
                val ready = batteryExempt && (root || (localNetwork != false && !wirelessNeeded))
                add(Check(Id.START_ON_BOOT, if (!startOnBoot || ready) Status.OK else Status.PROBLEM))
            }
            if (advancedProtection) add(Check(Id.ADVANCED_PROTECTION, if (transport != null) Status.OK else Status.WARNING))
            add(Check(Id.SERVICE, if (transport != null) Status.OK else Status.PROBLEM))
        }
    }

    /** How a server started over adb is reached right now. */
    fun transport(env: AdbEnvironment): Transport = when {
        env.root -> Transport.ROOT
        env.tcpMode && env.tcpProperty > 0 -> Transport.TCP
        env.wirelessDebugging -> Transport.WIRELESS
        else -> Transport.USB
    }

    enum class Vendor { XIAOMI, SAMSUNG, HUAWEI, OPPO, VIVO, TRANSSION }

    fun vendor(manufacturer: String): Vendor? = when (manufacturer.lowercase().substringBefore(' ')) {
        "xiaomi", "redmi", "poco" -> Vendor.XIAOMI
        "samsung" -> Vendor.SAMSUNG
        "huawei", "honor" -> Vendor.HUAWEI
        "oneplus", "oppo", "realme" -> Vendor.OPPO
        "vivo", "iqoo" -> Vendor.VIVO
        "tecno", "infinix", "itel" -> Vendor.TRANSSION
        else -> null
    }

    /** The settings that decide how Tsuyu starts and keeps running. Those with names of networks or apps are not among them. */
    private val REPORTED_SETTINGS = listOf(
        Keys.KEY_START_ON_BOOT, Keys.KEY_BOOT_MODE, Keys.KEY_REMIND_AFTER_BOOT, Keys.KEY_WATCHDOG, Keys.KEY_START_ON_APP,
        Keys.KEY_LIVENESS_PROBE, Keys.KEY_LIVENESS_SCREEN_OFF, Keys.KEY_LIVENESS_INTERVAL, Keys.KEY_LIVENESS_INTERVAL_CUSTOM,
        Keys.KEY_IDLE_STOP, Keys.KEY_RESTART_AFTER_UPDATE,
        Keys.KEY_TCP_MODE, Keys.KEY_ADB_ROOT, Keys.KEY_TCP_PORT, Keys.KEY_AUTO_DISABLE_USB_DEBUGGING, Keys.KEY_KEEP_WIRELESS_DEBUGGING, Keys.KEY_TRUSTED_WIFI_ONLY,
        Keys.KEY_LEGACY_PAIRING,
    )
    private const val REPORTED_ENTRIES = 40

    // IPv4 except for the device itself, then IPv6 and MAC addresses.
    private val ADDRESS = Regex("\\b(?!127\\.0\\.0\\.1\\b)\\d{1,3}(?:\\.\\d{1,3}){3}\\b|\\b[0-9a-fA-F]{1,4}:[0-9a-fA-F:]*:[0-9a-fA-F:]*")

    // The name of who built it, in the build number of a system that somebody built at home.
    private val BUILDER = Regex("\\beng\\.[^.\\s]+")

    /**
     * The report for a bug report, in English whatever the language of the app. Without names of apps and
     * networks and without addresses: of [settings] and [log] only what tells how Tsuyu runs.
     */
    fun report(header: List<String>, checks: List<Check>, settings: Map<String, *>, log: List<ActivityLog.Entry>, time: (Long) -> String): String {
        val on = REPORTED_SETTINGS.mapNotNull { key -> settings[key]?.let { "$key=$it" } }
        val entries = log.filter { it.event.category != ActivityLog.Category.APPS }.takeLast(REPORTED_ENTRIES).map {
            // What Android says after the error code of an update can name other apps.
            val detail = if (it.event == ActivityLog.Event.UPDATE_FAILED) it.detail.substringBefore(':') else it.detail
            listOf(time(it.time), it.event.name, detail.replace(ADDRESS, "(address)"), if (it.start.isEmpty()) "" else "#${it.start}")
                .filter(String::isNotEmpty).joinToString(" ")
        }
        return listOf(header.map { it.replace(BUILDER, "eng.(name)") }, checks.map { "[${it.status}] ${it.id}" }, on, entries)
            .filter { it.isNotEmpty() }.joinToString("\n\n") { it.joinToString("\n") }
    }
}
