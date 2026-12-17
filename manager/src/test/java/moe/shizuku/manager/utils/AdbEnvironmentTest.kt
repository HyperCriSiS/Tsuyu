package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.AdbEnvironment.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbEnvironmentTest {

    // A server started over TCP mode, on a trusted Wi-Fi network with wireless debugging kept on.
    private val env = AdbEnvironment(
        usbDebugging = true, wirelessDebugging = true, tcpMode = true, tcpSetting = 5555, tcpProperty = 5555,
        listeningPort = 5555, root = false, trustedWifi = true,
    )

    // Android switches wireless debugging off without Wi-Fi, and no network is a trusted one.
    private fun AdbEnvironment.withoutWifi() = copy(wirelessDebugging = false, trustedWifi = false)

    @Test
    fun wifiLossLeavesAServerThatUsbDebuggingKeepsAlive() {
        val after = env.withoutWifi()
        assertFalse(env.stopsAdbServer(after))
        // A restart needs no Wi-Fi either: the TCP port is still there.
        assertEquals(Step.TCP, after.startStep())
        assertFalse(after.wifiRequired)
    }

    @Test
    fun wifiLossStopsAServerThatOnlyWirelessDebuggingKeptAlive() {
        val wirelessOnly = env.copy(usbDebugging = false)
        val after = wirelessOnly.withoutWifi().copy(listeningPort = null)
        assertTrue(wirelessOnly.stopsAdbServer(after))
        // Bringing it back changes no setting while the network is not trusted, whoever asks.
        assertEquals(Step.WAIT_TRUSTED_WIFI, after.copy(tcpProperty = -1).startStep())
        assertEquals(Step.WAIT_TRUSTED_WIFI, after.copy(tcpMode = false).startStep())
    }

    @Test
    fun wifiLossNeverStopsARootServer() =
        assertFalse(env.copy(usbDebugging = false, root = true).let { it.stopsAdbServer(it.withoutWifi()) })

    @Test
    fun aStaleTcpPortIsNotUsed() {
        val stale = env.copy(usbDebugging = false, wirelessDebugging = false, listeningPort = null)
        assertTrue(stale.staleTcpPort)
        assertNull(stale.tcpPort)
        // adbd may only be off: switch it on once, then go on without the port.
        assertEquals(Step.ENABLE_ADB, stale.startStep())
        assertEquals(Step.WIRELESS, stale.startStep(adbEnsured = true))
        assertEquals(Step.WAIT_TRUSTED_WIFI, stale.copy(trustedWifi = false).startStep(adbEnsured = true))
        // The port opened after all.
        assertEquals(Step.TCP, stale.copy(listeningPort = 5555).startStep(adbEnsured = true))
        assertFalse(env.staleTcpPort)
    }

    @Test
    fun aListeningAdbdIsNotSwitchedOnAgain() {
        // Somebody else's port, with TCP mode off: adbd answers, so the write that may restart it is skipped.
        assertEquals(Step.WIRELESS, env.copy(tcpMode = false).startStep())
        assertEquals(Step.ENABLE_ADB, env.copy(tcpMode = false, listeningPort = null).startStep())
    }

    @Test
    fun turningTcpModeOffTakesTheActiveTransport() {
        val after = env.copy(tcpMode = false)
        assertFalse(env.tcpModePending)
        // adbd has to restart to close the port, and the restart goes over wireless debugging.
        assertTrue(after.tcpModePending)
        assertNull(after.tcpPort)
        assertTrue(after.wifiRequired)
        assertEquals(Step.WIRELESS, after.startStep())
        assertEquals(Step.WAIT_TRUSTED_WIFI, after.withoutWifi().startStep())
    }

    @Test
    fun anotherTcpPortNeedsARestartOnlyWhileAPortIsOpen() {
        assertTrue(env.copy(tcpSetting = 5556).tcpPortPending)
        assertFalse(env.copy(tcpSetting = 5556, tcpProperty = -1).tcpPortPending)
    }

    @Test
    fun limitingWirelessDebuggingStopsAServerItKeptAlive() {
        val wirelessOnly = env.copy(usbDebugging = false)
        assertTrue(wirelessOnly.stopsAdbServer(wirelessOnly.limitedToTrustedWifi(trusted = false, keepWireless = true)))
        // Not on a trusted network, not while nothing switches it off, and not with USB debugging on.
        assertFalse(wirelessOnly.stopsAdbServer(wirelessOnly.limitedToTrustedWifi(trusted = true, keepWireless = true)))
        assertFalse(wirelessOnly.stopsAdbServer(wirelessOnly.limitedToTrustedWifi(trusted = false, keepWireless = false)))
        assertFalse(env.stopsAdbServer(env.limitedToTrustedWifi(trusted = false, keepWireless = true)))
    }

    @Test
    fun aLoopbackStartUsesTheOpenPortWithoutWifi() {
        val loopback = env.withoutWifi().copy(usbDebugging = false, tcpProperty = -1, loopback = true)
        assertEquals(Step.TCP, loopback.startStep())
        assertFalse(loopback.wifiRequired)
    }

    @Test
    fun aLoopbackStartWithAClosedPortChangesNothing() {
        val closed = env.copy(usbDebugging = false, wirelessDebugging = false, listeningPort = null, loopback = true)
        // Not even USB debugging is switched on, also for a stale port and outside a trusted network.
        assertEquals(Step.LOOPBACK_CLOSED, closed.startStep())
        assertEquals(Step.LOOPBACK_CLOSED, closed.copy(tcpProperty = -1, trustedWifi = false).startStep())
        // The normal start that takes over.
        assertEquals(Step.ENABLE_ADB, closed.copy(loopback = false).startStep())
    }

    @Test
    fun aLoopbackStartKeepsTheWirelessDebuggingThatCarriesAdbd() {
        val loopback = env.copy(usbDebugging = false, loopback = true)
        assertFalse(loopback.turnsWirelessOff(keep = false))
        // With USB debugging on nothing depends on it, and a network that is not trusted always wins.
        assertTrue(loopback.copy(usbDebugging = true).turnsWirelessOff(keep = false))
        assertTrue(loopback.copy(trustedWifi = false).turnsWirelessOff(keep = false))
    }

    @Test
    fun wirelessDebuggingStaysOnOnlyWhereItIsKeptAndTrusted() {
        assertFalse(env.turnsWirelessOff(keep = true))
        assertTrue(env.turnsWirelessOff(keep = false))
        assertTrue(env.copy(trustedWifi = false).turnsWirelessOff(keep = true))
    }
}
