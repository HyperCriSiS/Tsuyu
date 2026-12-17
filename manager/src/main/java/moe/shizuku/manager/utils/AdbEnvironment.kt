package moe.shizuku.manager.utils

import android.content.Context
import android.provider.Settings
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
 * @param loopback      the setting: start over the TCP port alone and change no setting for it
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
    val loopback: Boolean = false,
) {

    enum class Step { TCP, LOOPBACK_CLOSED, ENABLE_ADB, WIRELESS, WAIT_TRUSTED_WIFI }

    /** Android runs adbd while one of the two is on. A server started over adb dies with it. */
    val adbdAlive get() = usbDebugging || wirelessDebugging

    /** The port a start can connect to right now, without Wi-Fi. */
    val tcpPort get() = listeningPort.takeIf { tcpMode }

    /** The property survived something that closed the port, like a reboot or adbd being stopped. */
    val staleTcpPort get() = tcpProperty > 0 && listeningPort == null

    /** TCP mode and the port adbd reports disagree: adbd has to restart, and takes its server along. */
    val tcpModePending get() = (tcpProperty > 0) != tcpMode

    val tcpPortPending get() = tcpProperty > 0 && tcpProperty != tcpSetting

    /** Without a TCP port only wireless debugging is left, and that needs Wi-Fi. A loopback start tries the chosen port first. */
    val wifiRequired get() = !tcpMode || (tcpProperty <= 0 && !loopback)

    /**
     * What a start in the background does next. It changes no setting while wireless debugging must stay
     * off, unless a reported TCP port may still open. [adbEnsured]: USB debugging was switched on already.
     */
    fun startStep(adbEnsured: Boolean = false): Step = when {
        tcpPort != null -> Step.TCP
        // Nothing was changed, so the normal start can take over.
        loopback -> Step.LOOPBACK_CLOSED
        !(tcpMode && tcpProperty > 0) && !trustedWifi -> Step.WAIT_TRUSTED_WIFI
        // adbd may only need to be switched on. Never while it answers: the write restarts it on some ROMs.
        listeningPort == null && !adbEnsured -> Step.ENABLE_ADB
        !trustedWifi -> Step.WAIT_TRUSTED_WIFI
        else -> Step.WIRELESS
    }

    /**
     * After a start: wireless debugging goes off again unless it is to stay on and may be on here. A
     * loopback start leaves USB debugging off, and then wireless debugging is all that keeps adbd alive.
     */
    fun turnsWirelessOff(keep: Boolean) = !trustedWifi || (!keep && !(loopback && !usbDebugging))

    /**
     * Wireless debugging is limited to trusted networks from now on: outside of one it goes off right away,
     * if it is kept on at all.
     */
    fun limitedToTrustedWifi(trusted: Boolean, keepWireless: Boolean) =
        copy(trustedWifi = trusted, wirelessDebugging = wirelessDebugging && !(keepWireless && !trusted))

    /** Whether going to [after] stops adbd and with it a running server that was started over adb. */
    fun stopsAdbServer(after: AdbEnvironment) = !root && adbdAlive && !after.adbdAlive

    companion object {
        /** The state right now, without the listening port, see [probe]. [loopback] false: the normal start, whatever the setting. */
        fun read(context: Context, loopback: Boolean = true) = AdbEnvironment(
            usbDebugging = SettingsHelper.isAdbEnabled(context),
            wirelessDebugging = Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1,
            tcpMode = ShizukuSettings.getTcpMode(),
            tcpSetting = ShizukuSettings.getTcpPort(),
            tcpProperty = EnvironmentUtils.getAdbTcpPort(),
            listeningPort = null,
            root = ShizukuSettings.getLastLaunchMode() == ShizukuSettings.LaunchMethod.ROOT,
            trustedWifi = TrustedWifi.mayEnable(context),
            loopback = loopback && ShizukuSettings.getLoopbackStart(),
        )

        /** [read] with the port adbd really listens on. [anyPort]: the chosen port counts even when adbd does not report it. */
        suspend fun probe(context: Context, anyPort: Boolean = false, loopback: Boolean = true): AdbEnvironment {
            val env = read(context, loopback)
            return env.copy(
                listeningPort = if ((anyPort || env.loopback) && env.tcpMode) findListeningAdbTcpPort(env.tcpSetting)
                else env.tcpProperty.takeIf { it > 0 && isPortListening(it) }
            )
        }
    }
}
