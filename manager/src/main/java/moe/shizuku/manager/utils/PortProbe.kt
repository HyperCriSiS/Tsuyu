package moe.shizuku.manager.utils

import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbMessage
import moe.shizuku.manager.adb.AdbProtocol.A_AUTH
import moe.shizuku.manager.adb.AdbProtocol.A_CNXN
import moe.shizuku.manager.adb.AdbProtocol.A_MAXDATA
import moe.shizuku.manager.adb.AdbProtocol.A_STLS
import moe.shizuku.manager.adb.AdbProtocol.A_VERSION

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

/** Whether it is adbd that listens on the local port. It tells so before it asks for a key. */
suspend fun isAdbListening(port: Int): Boolean = withContext(Dispatchers.IO) {
    runCatching {
        Socket().use {
            it.connect(InetSocketAddress("127.0.0.1", port), 1000)
            it.soTimeout = 1000
            it.getOutputStream().write(AdbMessage(A_CNXN, A_VERSION, A_MAXDATA, "host::").toByteArray())
            Integer.reverseBytes(DataInputStream(it.getInputStream()).readInt()) in setOf(A_CNXN, A_AUTH, A_STLS)
        }
    }.getOrDefault(false)
}

// The configured port can still be open even when the system property has not been reported. Then another program may have it.
suspend fun findListeningAdbTcpPort(configuredPort: Int = ShizukuSettings.getTcpPort()): Int? {
    val reportedPort = EnvironmentUtils.getAdbTcpPort()
    return listOf(reportedPort, configuredPort).distinct()
        .firstOrNull { it in 1..65535 && if (it == reportedPort) isPortListening(it) else isAdbListening(it) }
}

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
