package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.TrustedWifi.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustedWifiTest {

    private val trusted = setOf("Home", "Office")

    @Test
    fun ssidLosesItsQuotes() {
        assertEquals("Home", TrustedWifi.normalizeSsid("\"Home\""))
        assertEquals("486f6d65", TrustedWifi.normalizeSsid("486f6d65"))
    }

    @Test
    fun hiddenOrMissingSsidIsNull() {
        assertNull(TrustedWifi.normalizeSsid(null))
        assertNull(TrustedWifi.normalizeSsid(""))
        assertNull(TrustedWifi.normalizeSsid("\"\""))
        assertNull(TrustedWifi.normalizeSsid("<unknown ssid>"))
    }

    @Test
    fun settingOffAllowsEveryNetwork() {
        assertTrue(TrustedWifi.mayEnable(false, null, emptySet()))
        assertTrue(TrustedWifi.mayEnable(false, "Cafe", trusted))
    }

    @Test
    fun settingOnAllowsOnlyTrustedNetworks() {
        assertTrue(TrustedWifi.mayEnable(true, "Home", trusted))
        assertFalse(TrustedWifi.mayEnable(true, "Cafe", trusted))
        assertFalse(TrustedWifi.mayEnable(true, "home", trusted))
        assertFalse(TrustedWifi.mayEnable(true, null, trusted))
        assertFalse(TrustedWifi.mayEnable(true, "Home", emptySet()))
    }

    @Test
    fun leavingATrustedNetworkTurnsWirelessDebuggingOff() {
        assertEquals(Action.TURN_OFF, TrustedWifi.onNetworkChange(active = true, trusted = false, wirelessOn = true, turnedOffHere = false))
        assertEquals(Action.NONE, TrustedWifi.onNetworkChange(active = true, trusted = false, wirelessOn = false, turnedOffHere = true))
    }

    @Test
    fun returningTurnsItOnOnlyIfItWasTurnedOffHere() {
        assertEquals(Action.TURN_ON, TrustedWifi.onNetworkChange(active = true, trusted = true, wirelessOn = false, turnedOffHere = true))
        assertEquals(Action.NONE, TrustedWifi.onNetworkChange(active = true, trusted = true, wirelessOn = false, turnedOffHere = false))
        assertEquals(Action.NONE, TrustedWifi.onNetworkChange(active = true, trusted = true, wirelessOn = true, turnedOffHere = false))
    }

    @Test
    fun nothingHappensWhileInactive() {
        assertEquals(Action.NONE, TrustedWifi.onNetworkChange(active = false, trusted = false, wirelessOn = true, turnedOffHere = false))
        assertEquals(Action.NONE, TrustedWifi.onNetworkChange(active = false, trusted = true, wirelessOn = false, turnedOffHere = true))
    }
}
