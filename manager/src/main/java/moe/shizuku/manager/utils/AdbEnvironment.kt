package moe.shizuku.manager.utils

import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.ShizukuSettings

/**
 * The transport a start over adb uses and a server started that way lives on. [ShizukuStateMachine] knows
 * whether the server runs; this knows what adbd offers and what a change does to it. The settings, the
 * starter and the watchdog decide with the same rules, so none of them undoes what another one did.
 *
 * @param tcpMode       the setting: adbd is to listen on a fixed TCP port
 * @param tcpSetting    the port chosen for it
 * @param tcpProperty   the port adbd reports, 0 or less for none. It can be stale, see [staleTcpPort]
 * @param listeningPort the port that accepted a connection, null when none did or none was tried
 * @param root          starts go over root, so nothing here matters to the server
 * @param trustedWifi   wireless debugging may be on in the current network
 */
data class AdbEnvironment(
    val usbDebugging: Boolean,
    val wirelessDebugging: Boolean,
    val tcpMode: Boolean,
    val tcpSetting: Int,
    val tcpProperty: Int,
    val listeningPort: Int?,
    val root: Boolean,
    val trustedWifi: Boolean,
) {

    enum class Step { TCP, ENABLE_ADB, WIRELESS, WAIT_TRUSTED_WIFI }

    /** Android runs adbd while one of the two is on. A server started over adb dies with it. */
    val adbdAlive get() = usbDebugging || wirelessDebugging

    /** The port a start can connect to right now, without Wi-Fi. */
    val tcpPort get() = listeningPort.takeIf { tcpMode }

    /** The property survived something that closed the port, like a reboot or adbd being stopped. */
    val staleTcpPort get() = tcpProperty > 0 && listeningPort == null

    /** TCP mode and the port adbd reports disagree: adbd has to restart, and takes its server along. */
    val tcpModePending get() = (tcpProperty > 0) != tcpMode

    val tcpPortPending get() = tcpProperty > 0 && tcpProperty != tcpSetting

    /**
     * Without a TCP port only wireless debugging is left, and that needs Wi-Fi. As in [startStep], a port that
     * adbd does not report counts once it answers.
     */
    val wifiRequired get() = !tcpMode || (tcpProperty <= 0 && listeningPort == null)

    /**
     * What a start in the background does next. It changes no setting while wireless debugging must stay
     * off, unless a reported TCP port may still open. [adbEnsured]: USB debugging was switched on already.
     */
    fun startStep(adbEnsured: Boolean = false): Step = when {
        tcpPort != null -> Step.TCP
        !(tcpMode && tcpProperty > 0) && !trustedWifi -> Step.WAIT_TRUSTED_WIFI
        // adbd may only need to be switched on. Never while it answers: the write restarts it on some ROMs.
        listeningPort == null && !adbEnsured -> Step.ENABLE_ADB
        !trustedWifi -> Step.WAIT_TRUSTED_WIFI
        else -> Step.WIRELESS
    }

    /** After a start: wireless debugging goes off again unless it is to stay on and may be on here. */
    fun turnsWirelessOff(keep: Boolean) = !trustedWifi || !keep

    /**
     * Wireless debugging is limited to trusted networks from now on: outside of one it goes off right away,
     * if it is kept on at all.
     */
    fun limitedToTrustedWifi(trusted: Boolean, keepWireless: Boolean) =
        copy(trustedWifi = trusted, wirelessDebugging = wirelessDebugging && !(keepWireless && !trusted))

    /** Whether going to [after] stops adbd and with it a running server that was started over adb. */
    fun stopsAdbServer(after: AdbEnvironment) = !root && adbdAlive && !after.adbdAlive

    companion object {
        /** The state right now, without the listening port, see [probe]. */
        fun read(context: Context) = AdbEnvironment(
            usbDebugging = SettingsHelper.isAdbEnabled(context),
            wirelessDebugging = Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1,
            tcpMode = ShizukuSettings.getTcpMode(),
            tcpSetting = ShizukuSettings.getTcpPort(),
            tcpProperty = EnvironmentUtils.getAdbTcpPort(),
            listeningPort = null,
            root = ShizukuSettings.getLastLaunchMode() == ShizukuSettings.LaunchMethod.ROOT,
            trustedWifi = TrustedWifi.mayEnable(context),
        )

        /**
         * [read], with the port probed where it decides whether Wi-Fi is needed: TCP mode without a reported
         * port. Blocks for a connect to this device only, which answers at once.
         */
        fun readForWifi(context: Context): AdbEnvironment {
            val env = read(context)
            return if (env.tcpMode && env.tcpProperty <= 0) runBlocking { probe(context) } else env
        }

        /** [read] with the port adbd really listens on. In TCP mode the chosen port counts even when adbd does not report it. */
        suspend fun probe(context: Context): AdbEnvironment {
            val env = read(context)
            return env.copy(
                listeningPort = if (env.tcpMode) findListeningAdbTcpPort(env.tcpSetting)
                else env.tcpProperty.takeIf { it > 0 && isPortListening(it) }
            )
        }
    }
}
