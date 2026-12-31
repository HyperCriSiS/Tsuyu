package moe.shizuku.manager.adb

import android.content.Context
import android.os.Build
import android.os.SystemClock
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.home.StartActions

/**
 * What `adb root` does, for the time of one start: adbd restarts with the rights of root, and so does a server that is
 * started over it. That server stays when adbd restarts once more, so [end] takes the rights from adbd again right away.
 * Only builds with ro.debuggable have it, such as LineageOS.
 *
 * @param port the port adbd listens on. The one of wireless debugging is another one after every restart.
 */
internal class AdbRoot(private val context: Context, private val key: AdbKey, port: Int, private val tls: Boolean, private val log: ((String) -> Unit)?) {

    enum class Reply { RESTARTS, ALREADY, REFUSED }

    var port = port
        private set

    /** adbd got the rights from here. One that had them before, from a computer, keeps them. */
    private var ours = false

    /** Returns whether adbd runs as root now. If not, the start goes on without. */
    suspend fun begin(): Boolean {
        // Android would ask the user for every search for the new port.
        if (tls && StartActions.isLocalNetworkMissing(context)) {
            log?.invoke("Without access to the local network this start goes on without root rights")
            return false
        }
        // Once it is asked adbd may have them, whatever comes back.
        val answer = ask("root:") { ours = true }
        when (reply(answer)) {
            Reply.REFUSED -> {
                ours = false
                log?.invoke("adb did not get root rights: ${answer.trim()}\nThis start goes on without them\n")
                return false
            }
            Reply.ALREADY -> ours = false
            Reply.RESTARTS -> Unit
        }
        var uid = ""
        val end = SystemClock.elapsedRealtime() + RESTART_WAIT_MS
        while (uid != "0" && SystemClock.elapsedRealtime() < end) {
            delay(RETRY_MS)
            // The old adbd may still answer for a moment.
            uid = retry { shell(if (ours) "id -u; $SAFEGUARD" else "id -u").trim() }.orEmpty()
        }
        if (uid.isEmpty()) throw TimeoutException("adb did not come back after its restart as root")
        log?.invoke(if (uid == "0") "adb has root rights" else "adb did not get root rights, this start goes on without them")
        return uid == "0"
    }

    /** Also for a start that failed or was canceled: adbd must not keep the rights. */
    suspend fun end() {
        if (!ours) return
        withContext(NonCancellable) {
            val end = SystemClock.elapsedRealtime() + RESTART_WAIT_MS
            while (ours && SystemClock.elapsedRealtime() < end) {
                if (retry { ask("unroot:") } != null) ours = false else delay(RETRY_MS)
            }
            log?.invoke(if (ours) "adb could not be reached to take its root rights away. It loses them within a minute." else "adb runs without root rights again")
        }
    }

    /** Null if adbd could not be reached, as while it restarts. Next time its port is searched anew. */
    private suspend fun retry(block: suspend () -> String): String? {
        try {
            return block()
        } catch (_: IOException) {
        } catch (_: IllegalStateException) {
        }
        if (tls) findPort(context)?.let { port = it }
        return null
    }

    private suspend fun shell(command: String) = AdbClient("127.0.0.1", port, key, tls).use {
        val output = StringBuilder()
        it.connect()
        it.command("shell:$command") { data -> output.append(String(data)) }
        output.toString()
    }

    /** adbd restarts after its answer and may take the connection along before all of it is here. */
    private suspend fun ask(service: String, onConnected: () -> Unit = {}) = AdbClient("127.0.0.1", port, key, tls).use {
        val output = StringBuilder()
        AdbStarter.connectWithRetry(it)
        onConnected()
        try {
            it.command(service) { data -> output.append(String(data)) }
        } catch (_: EOFException) {
        } catch (_: SocketException) {
        }
        output.toString()
    }

    companion object {
        /** The port of wireless debugging, null if the search finds none. */
        suspend fun findPort(context: Context): Int? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
            return withTimeoutOrNull(SEARCH_MS) {
                callbackFlow {
                    val mdns = AdbMdns(context, AdbMdns.TLS_CONNECT) { (_, port) -> if (port > 0) trySend(port) }
                    mdns.start()
                    awaitClose { mdns.stop() }
                }.first()
            }
        }

        private const val RESTART_WAIT_MS = 25_000L
        private const val RETRY_MS = 700L
        private const val SEARCH_MS = 8_000L

        /**
         * Takes the rights away even if Tsuyu is killed in the middle. A restart of adbd ends it, so it does nothing
         * after a start that went as it should.
         */
        private const val SAFEGUARD = "[ \$(id -u) = 0 ] && (setsid sh -c 'sleep 60; setprop service.adb.root 0; setprop ctl.restart adbd' >/dev/null 2>&1 </dev/null &)"

        /** LineageOS and the builds of Google refuse in words of their own, so only the two other answers are known. */
        internal fun reply(answer: String) = when {
            "already" in answer -> Reply.ALREADY
            "restarting" in answer || answer.isBlank() -> Reply.RESTARTS
            else -> Reply.REFUSED
        }
    }
}
