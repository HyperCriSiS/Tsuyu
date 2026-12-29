package moe.shizuku.manager.adb

import org.junit.Assert.assertEquals
import org.junit.Test

class AdbRootTest {

    @Test
    fun `an answer cut off by the restart of adbd counts as a restart`() {
        assertEquals(AdbRoot.Reply.RESTARTS, AdbRoot.reply("restarting adbd as root\n"))
        assertEquals(AdbRoot.Reply.RESTARTS, AdbRoot.reply(""))
    }

    @Test
    fun `root rights from a computer are not taken away`() =
        assertEquals(AdbRoot.Reply.ALREADY, AdbRoot.reply("adbd is already running as root\n"))

    @Test
    fun `any other answer is a no`() {
        assertEquals(AdbRoot.Reply.REFUSED, AdbRoot.reply("adbd cannot run as root in production builds\n"))
        assertEquals(AdbRoot.Reply.REFUSED, AdbRoot.reply("ADB Root access is disabled by system setting - enable in Settings\n"))
    }
}
