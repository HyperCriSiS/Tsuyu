package moe.shizuku.manager.utils

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.adb.AdbMessage
import moe.shizuku.manager.adb.AdbProtocol.A_AUTH
import moe.shizuku.manager.adb.AdbProtocol.A_CNXN
import moe.shizuku.manager.adb.AdbProtocol.A_STLS
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortProbeTest {

    private val loopback = InetAddress.getByName("127.0.0.1")

    private fun freePort(): Int = ServerSocket(0, 1, loopback).use { it.localPort }

    @Test
    fun detectsOpenPort() = runBlocking {
        ServerSocket(0, 1, loopback).use { server ->
            assertTrue(isPortListening(server.localPort))
        }
    }

    @Test
    fun reportsClosedPort() = runBlocking {
        assertFalse(isPortListening(freePort()))
    }

    @Test
    fun waitsForPortThatOpensLater() = runBlocking {
        val port = freePort()
        var server: ServerSocket? = null
        val opener = thread {
            Thread.sleep(500)
            server = ServerSocket(port, 1, loopback)
        }
        try {
            assertTrue(isPortListening(port, waitMs = 3_000))
        } finally {
            opener.join()
            server?.close()
        }
    }

    /** A server that answers every connection with [answer] once it was asked. */
    private fun answersWith(answer: ByteArray, check: suspend (Int) -> Unit) = ServerSocket(0, 5, loopback).use { server ->
        thread {
            runCatching {
                while (true) server.accept().use {
                    // The name "host::" is the last that comes.
                    while (it.getInputStream().read() != ':'.code) Unit
                    it.getOutputStream().write(answer)
                }
            }
        }
        runBlocking { check(server.localPort) }
    }

    @Test
    fun knowsAdbFromAnotherProgram() {
        for (command in listOf(A_CNXN, A_AUTH, A_STLS)) {
            answersWith(AdbMessage(command, 1, 0, "token").toByteArray()) { assertTrue(isAdbListening(it)) }
        }
        answersWith("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray()) {
            assertTrue(isPortListening(it))
            assertFalse(isAdbListening(it))
        }
    }

    @Test
    fun aProgramThatSaysNothingIsNotAdb() = runBlocking {
        ServerSocket(0, 5, loopback).use { assertFalse(isAdbListening(it.localPort)) }
        assertFalse(isAdbListening(freePort()))
    }

    @Test
    fun givesUpAfterWaiting() = runBlocking {
        val started = System.nanoTime()
        assertFalse(isPortListening(freePort(), waitMs = 600))
        assertTrue(System.nanoTime() - started >= 600_000_000)
    }

    @Test
    fun liveTcpSkipsGlobalWrites() = runBlocking {
        val port = manualAdbPort(true, { 5555 }, { error("Unexpected write") }, { error("Unexpected fallback") })
        assertTrue(port == 5555)
    }

    @Test
    fun missingListenerKeepsSetupAndWirelessFallbacks() = runBlocking {
        assertTrue(manualAdbPort(true, { null }, { false }, { error("Setup required") }) == null)
        assertTrue(manualAdbPort(true, { null }, { true }, { -1 }) == -1)
        assertTrue(manualAdbPort(false, { error("TCP disabled") }, { true }, { 5556 }) == 5556)
    }
}
