package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.Diagnostics.Id
import moe.shizuku.manager.utils.Diagnostics.Status
import moe.shizuku.manager.utils.Diagnostics.Transport
import moe.shizuku.manager.utils.Diagnostics.Vendor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DiagnosticsTest {

    private val env = AdbEnvironment(
        usbDebugging = true, wirelessDebugging = true, tcpMode = false, tcpSetting = 5555,
        tcpProperty = 0, listeningPort = null, root = false,
    )

    private val healthy = Diagnostics.Input(
        developerOptions = true, env = env, wirelessSupported = true, onWifi = true, batteryExempt = true,
        notifications = true, localNetwork = true, startOnBoot = true, transport = Transport.WIRELESS,
        usbSwitches = false, advancedProtection = true,
    )

    private fun status(input: Diagnostics.Input) = Diagnostics.evaluate(input).associate { it.id to it.status }

    @Test
    fun healthyDeviceIsAllOk() {
        val result = status(healthy)
        assertEquals(Id.entries.toSet(), result.keys)
        assertEquals(setOf(Status.OK), result.values.toSet())
    }

    @Test
    fun developerOptionsFollowFromRunningAdb() {
        val unreadable = healthy.copy(developerOptions = false)
        assertEquals(Status.OK, status(unreadable)[Id.DEVELOPER_OPTIONS])
        val adbOff = env.copy(usbDebugging = false, wirelessDebugging = false)
        assertEquals(Status.OK, status(unreadable.copy(env = adbOff, transport = Transport.TCP))[Id.DEVELOPER_OPTIONS])
        assertEquals(Status.PROBLEM, status(unreadable.copy(env = adbOff, transport = null))[Id.DEVELOPER_OPTIONS])
    }

    /** The service installs updates even then, Android's installer does not. */
    @Test
    fun advancedProtectionOnlyMattersWithoutTheService() {
        assertEquals(Status.WARNING, status(healthy.copy(transport = null))[Id.ADVANCED_PROTECTION])
        assertNull(status(healthy.copy(advancedProtection = false))[Id.ADVANCED_PROTECTION])
    }

    @Test
    fun usbThatSwitchesWithTheLockIsAWarning() {
        assertEquals(Status.WARNING, status(healthy.copy(usbSwitches = true))[Id.USB_DEFAULT])
        assertNull(status(healthy.copy(usbSwitches = null))[Id.USB_DEFAULT])
        assertNull(status(healthy.copy(usbSwitches = true, env = env.copy(root = true)))[Id.USB_DEFAULT])
    }

    @Test
    fun wirelessDebuggingIsNotNeededOverTcp() {
        val tcp = healthy.copy(env = env.copy(wirelessDebugging = false), transport = Transport.TCP)
        assertEquals(Status.OK, status(tcp)[Id.WIRELESS_DEBUGGING])
        assertEquals(Status.WARNING, status(tcp.copy(transport = null))[Id.WIRELESS_DEBUGGING])
    }

    /** Before Android 11 an open TCP port starts Tsuyu too, but there is no wireless debugging to turn on. */
    @Test
    fun wirelessDebuggingIsLeftOutWhereItDoesNotExist() {
        for (transport in listOf(Transport.TCP, null)) {
            val old = status(healthy.copy(env = env.copy(wirelessDebugging = false), tlsSupported = false, transport = transport))
            assertNull(old[Id.WIRELESS_DEBUGGING])
            assertEquals(Status.OK, old[Id.USB_DEBUGGING])
        }
    }

    @Test
    fun usbOffIsOnlyAWarningWithWirelessDebugging() {
        val off = env.copy(usbDebugging = false)
        assertEquals(Status.WARNING, status(healthy.copy(env = off))[Id.USB_DEBUGGING])
        assertEquals(Status.PROBLEM, status(healthy.copy(env = off, wirelessSupported = false))[Id.USB_DEBUGGING])
    }

    @Test
    fun wifiMattersOnlyWhenRequired() {
        assertEquals(Status.PROBLEM, status(healthy.copy(onWifi = false))[Id.WIFI])
        val tcp = env.copy(tcpMode = true, tcpProperty = 5555)
        assertNull(status(healthy.copy(env = tcp, onWifi = false))[Id.WIFI])
        assertEquals(Status.OK, status(healthy.copy(env = tcp))[Id.WIFI])
    }

    @Test
    fun startOnBootNeedsBatteryAndLocalNetwork() {
        assertEquals(Status.PROBLEM, status(healthy.copy(batteryExempt = false))[Id.START_ON_BOOT])
        val noNetwork = status(healthy.copy(localNetwork = false))
        assertEquals(Status.PROBLEM, noNetwork[Id.START_ON_BOOT])
        assertEquals(Status.PROBLEM, noNetwork[Id.LOCAL_NETWORK])
        val off = status(healthy.copy(startOnBoot = false, localNetwork = false, batteryExempt = false))
        assertEquals(Status.OK, off[Id.START_ON_BOOT])
        assertEquals(Status.WARNING, off[Id.LOCAL_NETWORK])
        assertNull(status(healthy.copy(startOnBoot = null))[Id.START_ON_BOOT])
    }

    @Test
    fun hiddenWirelessDebuggingIsNotReportedAsOff() {
        val hidden = healthy.copy(env = env.copy(wirelessDebugging = false), transport = null, wirelessKnown = false)
        assertNull(status(hidden)[Id.WIRELESS_DEBUGGING])
        assertEquals(Status.OK, status(hidden.copy(transport = Transport.TCP))[Id.WIRELESS_DEBUGGING])
    }

    /** Android 17 shows both as off to apps, whatever they are. */
    @Test
    fun hiddenUsbDebuggingIsNotReportedAtAll() {
        val hidden = healthy.copy(
            developerOptions = false, env = env.copy(usbDebugging = false, wirelessDebugging = false), usbKnown = false, wirelessKnown = false,
        )
        val stopped = status(hidden.copy(transport = null))
        assertNull(stopped[Id.DEVELOPER_OPTIONS])
        assertNull(stopped[Id.USB_DEBUGGING])
        val running = status(hidden)
        assertEquals("the service runs, so they are on", Status.OK, running[Id.DEVELOPER_OPTIONS])
        assertNull(running[Id.USB_DEBUGGING])
        assertEquals("the service has read it", Status.WARNING, status(hidden.copy(usbKnown = true))[Id.USB_DEBUGGING])
    }

    @Test
    fun startOnBootNeedsWirelessDebuggingWhereAppsCannotTurnItOn() {
        val needed = healthy.copy(wirelessNeeded = true)
        assertEquals(Status.PROBLEM, status(needed)[Id.START_ON_BOOT])
        assertEquals(Status.OK, status(needed.copy(startOnBoot = false))[Id.START_ON_BOOT])
        assertEquals(Status.OK, status(needed.copy(env = env.copy(root = true)))[Id.START_ON_BOOT])
    }

    @Test
    fun rootSkipsAdbChecks() {
        val result = status(healthy.copy(env = env.copy(root = true), developerOptions = false, localNetwork = false))
        assertEquals(Status.OK, result[Id.DEVELOPER_OPTIONS])
        assertNull(result[Id.USB_DEBUGGING])
        assertNull(result[Id.WIFI])
        assertNull(result[Id.LOCAL_NETWORK])
        assertEquals(Status.OK, result[Id.START_ON_BOOT])
    }

    @Test
    fun stoppedServiceIsAProblem() {
        assertEquals(Status.PROBLEM, status(healthy.copy(transport = null))[Id.SERVICE])
    }

    @Test
    fun transport() {
        assertEquals(Transport.ROOT, Diagnostics.transport(env.copy(root = true)))
        assertEquals(Transport.TCP, Diagnostics.transport(env.copy(tcpMode = true, tcpProperty = 5555)))
        assertEquals(Transport.WIRELESS, Diagnostics.transport(env))
        assertEquals(Transport.USB, Diagnostics.transport(env.copy(wirelessDebugging = false)))
    }

    @Test
    fun vendor() {
        assertEquals(Vendor.XIAOMI, Diagnostics.vendor("Xiaomi"))
        assertEquals(Vendor.XIAOMI, Diagnostics.vendor("POCO"))
        assertEquals(Vendor.HUAWEI, Diagnostics.vendor("HONOR"))
        assertEquals(Vendor.OPPO, Diagnostics.vendor("realme"))
        assertEquals(Vendor.SAMSUNG, Diagnostics.vendor("samsung"))
        assertEquals(Vendor.VIVO, Diagnostics.vendor("vivo"))
        assertEquals(Vendor.TRANSSION, Diagnostics.vendor("TECNO"))
        assertEquals(Vendor.TRANSSION, Diagnostics.vendor("INFINIX MOBILITY LIMITED"))
        assertNull(Diagnostics.vendor("Google"))
    }

    @Test
    fun report() {
        assertEquals(
            "Tsuyu 1\n\n[OK] WIFI\n[PROBLEM] SERVICE\n\nwatchdog=true\ntcp_port=5555\ntrusted_wifi_only=true\n\n" +
                "1 BOOT_ATTEMPT 2 #7\n2 START_FAILED Failed to connect to /127.0.0.1:5555 #7\n4 PAIRING_FAILED no route to (address)\n5 UPDATE_FAILED INSTALL_FAILED_CONFLICTING_PROVIDER",
            Diagnostics.report(
                listOf("Tsuyu 1"),
                listOf(Diagnostics.Check(Id.WIFI, Status.OK), Diagnostics.Check(Id.SERVICE, Status.PROBLEM)),
                mapOf("tcp_port" to 5555, "watchdog" to true, "trusted_wifi_only" to true, "trusted_networks" to setOf("Home")),
                listOf(
                    ActivityLog.Entry(1, ActivityLog.Event.BOOT_ATTEMPT, "2", "7"),
                    ActivityLog.Entry(2, ActivityLog.Event.START_FAILED, "Failed to connect to /127.0.0.1:5555", "7"),
                    ActivityLog.Entry(3, ActivityLog.Event.ACCESS_GRANTED, "Some app"),
                    ActivityLog.Entry(4, ActivityLog.Event.PAIRING_FAILED, "no route to 10.0.0.20"),
                    ActivityLog.Entry(5, ActivityLog.Event.UPDATE_FAILED, "INSTALL_FAILED_CONFLICTING_PROVIDER: used by com.example.app"),
                ),
                Long::toString,
            ),
        )
        assertEquals("userdebug 16 eng.(name).20260102 test-keys",
            Diagnostics.report(listOf("userdebug 16 eng.max.20260102 test-keys"), emptyList(), emptyMap<String, Any>(), emptyList()) { "" })
        for (address in listOf("fe80::1a2b:3c4d", "00:11:22:33:44:55", "10.0.0.7")) assertFalse(address,
            address in Diagnostics.report(emptyList(), emptyList(), emptyMap<String, Any>(), listOf(ActivityLog.Entry(1, ActivityLog.Event.START_RETRY, "to $address"))) { "" })
    }
}
