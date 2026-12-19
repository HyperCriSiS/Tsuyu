package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.TrustedWifi.Action
import moe.shizuku.manager.utils.TrustedWifi.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrustedWifiTest {

    private val trusted = setOf("Home", "Office")

    private fun onNetworkChange(ssid: String?, wirelessOn: Boolean, restore: Boolean = false) =
        TrustedWifi.onNetworkChange(ssid, trusted, wirelessOn, restore)

    @Test
    fun quotesAreRemoved() {
        assertEquals("Home", TrustedWifi.normalizeSsid("\"Home\""))
        assertEquals("Home", TrustedWifi.normalizeSsid("\"Home \""))
        assertEquals("486f6d65", TrustedWifi.normalizeSsid("486f6d65"))
    }

    @Test
    fun hiddenNamesAreNull() {
        for (raw in listOf(null, "", "\"\"", "<unknown ssid>")) assertNull(TrustedWifi.normalizeSsid(raw))
    }

    @Test
    fun theConnectedNetworkIsRead() {
        val status = """
            Wifi is enabled
            Wifi scanning is only available when wifi is enabled
            ==== Primary ClientModeManager instance ====
            Wifi is connected to "My "best" Wi-Fi"
            WifiInfo: SSID: "Other", RSSI: -50
        """.trimIndent()
        assertEquals("My \"best\" Wi-Fi", TrustedWifi.parseConnected(status))
        assertNull(TrustedWifi.parseConnected("Wifi is enabled\nWifi is not connected"))
        assertNull(TrustedWifi.parseConnected(""))
    }

    @Test
    fun theSavedNetworksAreReadOnceEach() {
        val list = """
            Network Id      SSID                         Security type
            0            AndroidWifi                      open
            0            AndroidWifi                      owe^
            3            "Guest"                          open
            12           Café 2                           wpa2-psk
            12           Café 2                           wpa3-sae^
        """.trimIndent()
        assertEquals(listOf("AndroidWifi", "\"Guest\"", "Café 2"), TrustedWifi.parseSaved(list))
        assertEquals(emptyList<String>(), TrustedWifi.parseSaved("No networks"))
    }

    @Test
    fun leavingATrustedNetworkTurnsItOff() {
        assertEquals(Action.TURN_OFF, onNetworkChange("Cafe", wirelessOn = true))
        assertEquals(Action.TURN_OFF, onNetworkChange("home", wirelessOn = true))
        assertEquals(Action.NONE, onNetworkChange("Cafe", wirelessOn = false, restore = true))
    }

    @Test
    fun returningTurnsOnOnlyWhatWasOnBefore() {
        assertEquals(Action.TURN_ON, onNetworkChange("Home", wirelessOn = false, restore = true))
        assertEquals(Action.NONE, onNetworkChange("Home", wirelessOn = false))
        assertEquals(Action.NONE, onNetworkChange("Home", wirelessOn = true))
    }

    @Test
    fun withoutANetworkNothingChanges() {
        assertEquals(Action.NONE, onNetworkChange(null, wirelessOn = true))
        assertEquals(Action.NONE, onNetworkChange(null, wirelessOn = false, restore = true))
    }

    @Test
    fun theSwitchesOfOlderVersionsBecomeOneChoice() {
        assertEquals(Mode.OFF, Mode.of(keep = false, trustedOnly = false))
        assertEquals(Mode.OFF, Mode.of(keep = false, trustedOnly = true))
        assertEquals(Mode.TRUSTED, Mode.of(keep = true, trustedOnly = true))
        assertEquals(Mode.ALWAYS, Mode.of(keep = true, trustedOnly = false))
        for (mode in Mode.entries) assertEquals(mode, Mode.of(mode.keep, mode.trustedOnly))
    }
}
