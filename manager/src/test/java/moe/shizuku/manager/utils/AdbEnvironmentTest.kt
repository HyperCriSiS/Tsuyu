package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.AdbEnvironment.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbEnvironmentTest {

    // A server started over TCP mode, with wireless debugging kept on.
    private val env = AdbEnvironment(
        usbDebugging = true, wirelessDebugging = true, tcpMode = true, tcpSetting = 5555, tcpProperty = 5555,
        listeningPort = 5555, root = false,
    )

    // Android switches wireless debugging off without Wi-Fi.
    private fun AdbEnvironment.withoutWifi() = copy(wirelessDebugging = false)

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
        assertEquals(Step.ENABLE_ADB, after.copy(tcpMode = false).startStep())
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
    }

    @Test
    fun anotherTcpPortNeedsARestartOnlyWhileAPortIsOpen() {
        assertTrue(env.copy(tcpSetting = 5556).tcpPortPending)
        assertFalse(env.copy(tcpSetting = 5556, tcpProperty = -1).tcpPortPending)
    }

    @Test
    fun turningWirelessDebuggingOffStopsAServerItKeptAlive() {
        val wirelessOnly = env.copy(usbDebugging = false)
        assertTrue(wirelessOnly.stopsAdbServer(wirelessOnly.copy(wirelessDebugging = false)))
        assertFalse(env.stopsAdbServer(env.copy(wirelessDebugging = false)))
    }

    @Test
    fun anOpenTcpPortIsUsedEvenWhenAdbdDoesNotReportIt() {
        val unreported = env.withoutWifi().copy(usbDebugging = false, tcpProperty = -1)
        assertEquals(Step.TCP, unreported.startStep())
    }

    @Test
    fun anUnreportedTcpPortThatAnswersNeedsNoWifi() {
        val unreported = env.copy(tcpProperty = -1).withoutWifi()
        assertEquals(Step.TCP, unreported.startStep())
        assertFalse(unreported.wifiRequired)
        // Closed, only wireless debugging is left.
        assertTrue(unreported.copy(listeningPort = null).wifiRequired)
    }
}
