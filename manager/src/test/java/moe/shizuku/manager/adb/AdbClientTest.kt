package moe.shizuku.manager.adb

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.shizuku.manager.adb.AdbProtocol.A_AUTH
import moe.shizuku.manager.adb.AdbProtocol.A_CLSE
import moe.shizuku.manager.adb.AdbProtocol.A_CNXN
import moe.shizuku.manager.adb.AdbProtocol.A_OKAY
import moe.shizuku.manager.adb.AdbProtocol.A_WRTE
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Runs [AdbClient] against a scripted adbd on the loopback interface. */
class AdbClientTest {

    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())

    @After
    fun tearDown() = server.close()

    /** Answers the CNXN of the client with [first], then hands over to [script]. */
    private fun adbd(first: ByteArray = message(A_CNXN), script: (DataInputStream, OutputStream) -> Unit = { _, _ -> }) {
        thread(isDaemon = true) {
            server.accept().use {
                val input = DataInputStream(it.getInputStream())
                val output = it.getOutputStream()
                input.readMessage()
                output.write(first)
                script(input, output)
            }
        }
    }

    private fun message(command: Int, arg0: Int = 0, arg1: Int = 0, data: ByteArray? = null) =
        AdbMessage(command, arg0, arg1, data).toByteArray()

    private fun DataInputStream.readMessage() {
        val header = ByteArray(AdbMessage.HEADER_LENGTH).also { readFully(it) }
        readFully(ByteArray(ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(12)))
    }

    // No test reaches the key: it only signs and sets up TLS, and its constructor needs the Android Keystore.
    private fun client(readTimeout: Int = 60_000, tlsOnly: Boolean = false): AdbClient {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val key = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, AdbKey::class.java) as AdbKey
        return AdbClient(server.inetAddress.hostAddress!!, server.localPort, key, tlsOnly, readTimeout)
    }

    private suspend fun exec(client: AdbClient, cmd: String): String {
        val output = StringBuilder()
        client.use {
            it.connect()
            it.command(cmd) { bytes -> output.append(String(bytes)) }
        }
        return output.toString()
    }

    private fun run(client: AdbClient, cmd: String = "shell:true") = runBlocking { exec(client, cmd) }

    @Test
    fun deliversOutputOfAnAcceptedCommand() {
        adbd { input, output ->
            input.readMessage()
            output.write(message(A_OKAY, 7, 1))
            output.write(message(A_WRTE, 7, 1, "done".toByteArray()))
            input.readMessage()
            output.write(message(A_CLSE, 7, 1))
            input.readMessage()
        }
        assertEquals("done", run(client()))
    }

    @Test
    fun reportsACommandThatAdbdRefuses() {
        adbd { input, output ->
            input.readMessage()
            output.write(message(A_CLSE, 0, 1))
        }
        val e = assertThrows(AdbStreamRejectedException::class.java) { run(client(), "tcpip:5555") }
        assertEquals("adbd rejected tcpip", e.message)
    }

    @Test
    fun givesUpOnAPeerThatStaysSilent() {
        adbd { input, _ -> input.read(ByteArray(1024)); input.read() }
        assertThrows(SocketTimeoutException::class.java) { run(client(readTimeout = 200)) }
    }

    @Test
    fun cancelingClosesTheSocketOfABlockedCommand() {
        val opened = CountDownLatch(1)
        val closed = CountDownLatch(1)
        adbd { input, _ ->
            input.readMessage()
            opened.countDown()
            runCatching { input.read() }
            closed.countDown()
        }
        runBlocking {
            val job = launch(Dispatchers.IO) { exec(client(), "shell:true") }
            opened.await()
            job.cancel()
            withTimeout(2_000) { job.join() }
        }
        assert(closed.await(2, TimeUnit.SECONDS))
    }

    /** Any app can answer the search for wireless debugging and pass a signature on to the real adbd. */
    @Test
    fun signsNothingForAServiceWithoutTls() {
        for (first in listOf(message(A_AUTH, AdbProtocol.ADB_AUTH_TOKEN, 0, ByteArray(20)), message(A_CNXN))) {
            var more = 0
            val done = CountDownLatch(1)
            adbd(first) { input, _ ->
                more = runCatching { input.read() }.getOrDefault(-1)
                done.countDown()
            }
            val e = assertThrows(IllegalStateException::class.java) { run(client(tlsOnly = true)) }
            assertEquals("The service on port ${server.localPort} does not start with TLS, so it is not adb", e.message)
            assert(done.await(2, TimeUnit.SECONDS))
            assertEquals("nothing sent after its answer", -1, more)
        }
    }

    @Test
    fun rejectsAnAuthRequestThatIsNotAToken() {
        adbd(message(A_AUTH, AdbProtocol.ADB_AUTH_SIGNATURE))
        val e = assertThrows(IllegalStateException::class.java) { run(client()) }
        assertEquals("not A_AUTH ADB_AUTH_TOKEN", e.message)
    }

    @Test
    fun rejectsAPayloadLengthBeyondTheProtocolLimit() {
        val header = ByteBuffer.wrap(message(A_CNXN)).order(ByteOrder.LITTLE_ENDIAN).putInt(12, Int.MAX_VALUE).array()
        adbd(header)
        val e = assertThrows(IllegalStateException::class.java) { run(client()) }
        assertEquals("bad data length ${Int.MAX_VALUE}", e.message)
    }
}
