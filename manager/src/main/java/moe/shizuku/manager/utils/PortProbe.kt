package moe.shizuku.manager.utils

import android.os.Build
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// Returns whether something accepts connections on the local port, retrying for up to waitMs.
suspend fun isPortListening(port: Int, waitMs: Long = 0): Boolean = withContext(Dispatchers.IO) {
    fun probe() = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 1000) }
    }.isSuccess

    val deadline = System.nanoTime() + waitMs * 1_000_000
    var open = probe()
    while (!open && System.nanoTime() < deadline) {
        delay(250)
        open = probe()
    }
    open
}

/**
 * The TCP port that Android names as the one of adbd, 0 or less for none. Only this one may be asked without TLS: what
 * answers on another port can be any app, however much it answers like adbd. An emulator has its port open without naming it.
 */
fun knownAdbTcpPort(reported: Int = EnvironmentUtils.getAdbTcpPort(), hardware: String = Build.HARDWARE): Int =
    if (reported <= 0 && hardware in EMULATORS) EMULATOR_PORT else reported

private val EMULATORS = setOf("ranchu", "goldfish")
private const val EMULATOR_PORT = 5555

/** Whether another program has the [port] that adbd is to open. adbd would give up the one it has and wait for good. */
suspend fun isPortTaken(port: Int, adbPort: Int = knownAdbTcpPort()): Boolean = port != adbPort && isPortListening(port)

suspend fun findListeningAdbTcpPort(): Int? = knownAdbTcpPort().takeIf { it in 1..65535 && isPortListening(it) }

// A null result requires USB setup. A negative port selects wireless discovery.
internal suspend fun manualAdbPort(
    tcpMode: Boolean,
    findListener: suspend () -> Int?,
    ensureEnabled: suspend () -> Boolean,
    afterEnable: suspend () -> Int,
): Int? {
    if (tcpMode) findListener()?.let { return it }
    if (!ensureEnabled()) return null
    return afterEnable()
}
