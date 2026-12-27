package moe.shizuku.manager.adb

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbStarterTest {

    @Test
    fun aPortThatWasOnlyFoundHasToSpeakTls() {
        assertTrue(AdbStarter.needsTls(41234, tcpSetting = 5555, tcpProperty = -1))
        assertTrue("next to an open TCP port", AdbStarter.needsTls(41234, tcpSetting = 5555, tcpProperty = 5555))
    }

    @Test
    fun theTcpPortOfAdbdHasNoTls() {
        // An emulator does not report it. A TV and Android 10 have no other port.
        assertFalse("the one set in Tsuyu", AdbStarter.needsTls(5555, tcpSetting = 5555, tcpProperty = -1))
        assertFalse("another one, opened from a computer", AdbStarter.needsTls(5556, tcpSetting = 5555, tcpProperty = 5556))
        assertFalse("the one set in Tsuyu, once adbd has moved there", AdbStarter.needsTls(5555, tcpSetting = 5555, tcpProperty = 5556))
    }
}
