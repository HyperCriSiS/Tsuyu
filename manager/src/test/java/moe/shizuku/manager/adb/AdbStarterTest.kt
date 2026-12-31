package moe.shizuku.manager.adb

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbStarterTest {

    @Test
    fun onlyThePortThatAdbdReportsGoesWithoutTls() {
        assertTrue(AdbStarter.needsTls(41234, adbTcpPort = -1))
        assertTrue("next to an open TCP port", AdbStarter.needsTls(41234, adbTcpPort = 5555))
        assertTrue("the one set in Tsuyu, which an app may have", AdbStarter.needsTls(5555, adbTcpPort = -1))
        assertFalse(AdbStarter.needsTls(5555, adbTcpPort = 5555))
    }
}
