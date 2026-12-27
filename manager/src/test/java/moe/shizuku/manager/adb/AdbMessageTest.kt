package moe.shizuku.manager.adb

import org.junit.Assert.assertFalse
import org.junit.Test

class AdbMessageTest {

    @Test
    fun textFormLeavesThePayloadOut() {
        val text = AdbMessage(AdbProtocol.A_WRTE, 1, 2, byteArrayOf(101, 102, 103)).toString()
        assertFalse(text, text.contains("101"))
    }

    @Test
    fun textFormLeavesACommandOut() {
        val message = AdbMessage(AdbProtocol.A_OPEN, 1, 0, "shell:echo secret")
        assertFalse(message.toString(), "secret" in message.toString())
        assertFalse(message.toStringShort(), "secret" in message.toStringShort())
    }
}
