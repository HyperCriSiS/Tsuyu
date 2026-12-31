package moe.shizuku.manager.adb

import android.content.Context
import android.widget.Toast
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbClient
import moe.shizuku.manager.adb.AdbKey
import moe.shizuku.manager.adb.PreferenceAdbKeyStore
import moe.shizuku.manager.home.StartActions
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.ActivityLog
import moe.shizuku.manager.utils.AdbEnvironment
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.TrustedWifi
import moe.shizuku.manager.utils.isPortTaken
import moe.shizuku.manager.utils.knownAdbTcpPort
import moe.shizuku.manager.utils.UpdateRestart
import rikka.shizuku.Shizuku

object AdbStarter {
    private const val EXIT_WAIT_MS = 3_000L
    private const val WIRELESS_WAIT_MS = 15_000L
    private const val PORT_NAMED_MS = 3_000L

    /**
     * Whether adbd has to start with TLS on [port]. It does for wireless debugging, whose port comes from a search that
     * every app can answer. Asked to sign without TLS, Tsuyu would do that for any app, and the TCP port of adbd takes
     * the same signature. So only the port that adbd reports goes without.
     */
    internal fun needsTls(port: Int, adbTcpPort: Int = knownAdbTcpPort()) = port != adbTcpPort

    /**
     * The port of wireless debugging once adbd has restarted for TCP mode, null if there is none. The start goes on there,
     * because an app could have taken the TCP port before adbd, and without TLS Tsuyu would not notice.
     */
    private suspend fun wirelessPortAfterRestart(context: Context, key: AdbKey): Int? {
        // Android would ask the user for every search.
        if (StartActions.isLocalNetworkMissing(context)) return null
        return withTimeoutOrNull(WIRELESS_WAIT_MS) {
            var found: Int? = null
            while (found == null) {
                // The old port may still be known for a moment.
                delay(500)
                val port = AdbRoot.findPort(context) ?: break
                try {
                    AdbClient("127.0.0.1", port, key, tlsOnly = true).use { it.connect() }
                    found = port
                } catch (_: IOException) {
                } catch (_: IllegalStateException) {
                }
            }
            found
        }
    }

    // prepareOnly: switch adbd to the TCP port and stop there, without starting the server.
    // Returns the number of the start for ShizukuStateMachine.startEnded, null with prepareOnly.
    suspend fun startAdb(context: Context, port: Int, log: ((String) -> Unit)? = null, prepareOnly: Boolean = false): Int? {
        suspend fun AdbClient.runCommand(cmd: String) {
            command(cmd) { log?.invoke(String(it)) }
        }

        val start = if (prepareOnly) null else ShizukuStateMachine.startBegins()
        try {
            log?.invoke("Starting with wireless adb...\n")
        
            withContext(Dispatchers.IO) {
                val key = runCatching { AdbKey(PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizuku") }
                    .getOrElse {
                        if (it is CancellationException) throw it
                        else throw AdbKeyException(it)
                    }

                var activePort = port
                val tcpMode = ShizukuSettings.getTcpMode()
                val tcpPort = ShizukuSettings.getTcpPort()
                val startTls = needsTls(port)
                var tls = startTls
                val taken = tcpMode && activePort != tcpPort && isPortTaken(tcpPort)
                if (taken) {
                    if (prepareOnly) throw IllegalStateException("Another program uses port $tcpPort")
                    log?.invoke("Another program uses port $tcpPort. Starting without TCP mode.")
                }
                if (tcpMode && activePort != tcpPort && !taken) {
                    log?.invoke("Connecting on port $activePort...")

                    AdbClient("127.0.0.1", activePort, key, tls).use { client ->
                        client.connect()

                        log?.invoke("Successfully connected on port $activePort...")
                        log?.invoke("\nRestarting in TCP mode port: $tcpPort")

                        runCatching {
                            client.command("tcpip:$tcpPort")
                        }.onFailure { if (it !is EOFException && it !is SocketException && it !is SocketTimeoutException && it !is AdbStreamRejectedException) throw it } // Expected when ADB restarts in TCP mode
                    }
                    val wireless = if (startTls && !prepareOnly) wirelessPortAfterRestart(context, key) else null
                    activePort = wireless ?: tcpPort
                    // Android names the port shortly after the command. One that it does not name could be any app's.
                    if (wireless == null) withTimeoutOrNull(PORT_NAMED_MS) { while (needsTls(tcpPort)) delay(100) }
                    tls = wireless != null || needsTls(tcpPort)
                }
                if (prepareOnly) return@withContext
                ActivityLog.startPath = (if (startTls) "wireless" else "tcp") + ":$port"
        
                val adbRoot = AdbRoot(context, key, activePort, tls, log).takeIf { ShizukuSettings.getAdbRoot() }
                try {
                    val rooted = adbRoot?.begin() == true
                    if (!rooted) endRootServer()
                    activePort = adbRoot?.port ?: activePort
                    log?.invoke("Connecting on port $activePort...")

                    AdbClient("127.0.0.1", activePort, key, tls).use { client ->
                        connectWithRetry(client)
                        log?.invoke("Successfully connected on port $activePort...\n")
                        // Also without the option: adbd may have root rights from a computer. A server without them clears this again.
                        ShizukuSettings.setServerOverAdbRoot(true)
                        client.runCommand("shell:${Starter.internalCommand}")
                    }
                } finally {
                    adbRoot?.end()
                }
            }
        } catch (e: Exception) {
            // Nothing else would end STARTING, and the button to start again waits for that.
            start?.let { ShizukuStateMachine.startEnded(it) }
            throw e
        } finally {
            TrustedWifi.afterStart(context)
        }
        return start
    }

    /**
     * The start command ends the server from before, but with the rights of adb it cannot do that to one with root rights.
     * Only for one that came over adb: a server started with su meanwhile stays.
     */
    private suspend fun endRootServer() {
        val old = Shizuku.getBinder()?.takeIf { it.isBinderAlive } ?: return
        if (!ShizukuSettings.isServerOverAdbRoot()) return
        // On a thread of its own: a server that hangs never answers.
        thread { runCatching { Shizuku.exit() } }.join(EXIT_WAIT_MS)
        withTimeoutOrNull(EXIT_WAIT_MS) { while (old.isBinderAlive) delay(50) }
    }

    suspend fun stopTcp(context: Context, port: Int) {
        runCatching {
            SettingsHelper.enableAdb(context)
            if (!SettingsHelper.isAdbEnabled(context)) throw IllegalStateException("ADB is not enabled")

            // adbd restarts on "usb:" and takes a server that it started with it. Without such a server
            // there is no death that would end STOPPING.
            if (runCatching { UpdateRestart.sameKind(Shizuku.getUid(), root = false) }.getOrDefault(false)) {
                ShizukuStateMachine.set(ShizukuStateMachine.State.STOPPING)
            }
            val key = AdbKey(PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizuku")
            withContext(Dispatchers.IO) {
                AdbClient("127.0.0.1", port, key, needsTls(port)).use { client ->
                    connectWithRetry(client)
                    client.command("usb:")
                }
            }
        }.onFailure {
            if (EnvironmentUtils.getAdbTcpPort() > 0) {
                ShizukuStateMachine.update()
                withContext(Dispatchers.Main) {
                    val errorMsg = when (it) {
                        is AdbKeyException -> context.getString(R.string.adb_error_key_store)
                        else -> it.message
                    }
                    Toast.makeText(context, listOfNotNull(context.getString(R.string.adb_error_stop_tcp), errorMsg).joinToString(" "), Toast.LENGTH_LONG)
                        .show()
                }
            }
        }
        // adbd restarts on "usb:", so the command often ends in an error even though the port closed.
        if (EnvironmentUtils.getAdbTcpPort() <= 0) ShizukuSettings.clearCloseTcpPort()
    }

    internal suspend fun connectWithRetry(client: AdbClient) {
        var delayTime = 0L
        val maxAttempts = 5
        for (attempt in 1..maxAttempts) {
            try {
                delay(delayTime)
                client.connect()
                break
            } catch (e: Exception) {
                if (
                    attempt == maxAttempts ||
                    e is CancellationException ||
                    e is SocketTimeoutException
                ) throw e
                delayTime += 1000
            }
        }
    }
}