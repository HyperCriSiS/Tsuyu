package moe.shizuku.manager.utils

/** The checks on the diagnostics screen, decided from plain values so that they can be tested. */
object Diagnostics {

    enum class Status { OK, WARNING, PROBLEM }

    enum class Id { DEVELOPER_OPTIONS, USB_DEBUGGING, WIRELESS_DEBUGGING, WIFI, USB_DEFAULT, BATTERY, NOTIFICATIONS, LOCAL_NETWORK, START_ON_BOOT, SERVICE }

    enum class Transport { ROOT, TCP, WIRELESS, USB }

    data class Check(val id: Id, val status: Status)

    /**
     * @param wirelessSupported wireless debugging or a TCP port can start Tsuyu without a computer
     * @param localNetwork      whether local network access is granted, null where Android does not ask for it
     * @param startOnBoot       null where the device cannot start on boot
     * @param wirelessKnown     false where Android hides whether wireless debugging is on
     * @param wirelessNeeded    start on boot works only if wireless debugging stays on, and it goes off after a start
     * @param usbSwitches       Android switches USB with the screen lock, see [UsbDefault]. Null while not known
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
        val wirelessKnown: Boolean = true,
        val wirelessNeeded: Boolean = false,
        val usbSwitches: Boolean? = null,
    )

    fun evaluate(input: Input): List<Check> = with(input) {
        val root = env.root
        buildList {
            add(Check(Id.DEVELOPER_OPTIONS, if (developerOptions || root || env.adbdAlive || transport != null) Status.OK else Status.PROBLEM))
            if (!root) {
                add(Check(Id.USB_DEBUGGING, when {
                    env.usbDebugging -> Status.OK
                    wirelessSupported -> Status.WARNING
                    else -> Status.PROBLEM
                }))
                if (wirelessSupported) {
                    if (wirelessKnown || transport == Transport.TCP) add(Check(Id.WIRELESS_DEBUGGING, if (env.wirelessDebugging || transport == Transport.TCP) Status.OK else Status.WARNING))
                    add(Check(Id.WIFI, if (onWifi || !env.wifiRequired) Status.OK else Status.PROBLEM))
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

    /** Plain text without addresses, serials or accounts: [rows] are the check titles as shown. */
    fun report(header: List<String>, rows: List<Pair<Status, String>>): String =
        (header + rows.map { (status, title) -> "[${status.name}] $title" }).joinToString("\n")
}
