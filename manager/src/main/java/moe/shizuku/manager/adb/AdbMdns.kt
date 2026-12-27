package moe.shizuku.manager.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import java.io.IOException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket

@RequiresApi(Build.VERSION_CODES.R)
class AdbMdns(
    context: Context, private val serviceType: String,
    // Android ended the search by itself, and nothing was found. Only the next [start] searches again.
    private val onEnded: () -> Unit = {},
    private val observer: Observer<Pair<String, Int>>
) {

    private var serviceName: String? = null
    private val listener = DiscoveryListener(this)
    private val nsdManager: NsdManager = context.getSystemService(NsdManager::class.java)
    private val discovery = DiscoveryState(
        { nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener) },
        { nsdManager.stopServiceDiscovery(listener) }
    )

    // Before Android 14, NsdManager fails a resolve with FAILURE_ALREADY_ACTIVE while another
    // one is pending, so services found together are resolved one after another there.
    private val resolveQueue = SerialQueue<NsdServiceInfo> {
        nsdManager.resolveService(it, ResolveListener(this, it))
    }

    fun start() = discovery.start()

    fun stop() = discovery.stop()

    private fun onServiceFound(info: NsdServiceInfo) {
        discovery.onFound(info)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            nsdManager.resolveService(info, ResolveListener(this, info))
        } else {
            resolveQueue.add(info)
        }
    }

    private fun onServiceLost(info: NsdServiceInfo) {
        if (info.serviceName == serviceName) observer.onChanged("" to -1)
    }

    /** What Android knows about [info], a service it had found. [resolved] is null if that is nothing. */
    private fun onLookedUp(info: NsdServiceInfo, resolved: NsdServiceInfo?) {
        // Asked before the search was stopped.
        if (!discovery.isLookingUp(info)) return
        val host = resolved?.host?.hostAddress
        val port = resolved?.port ?: 0
        val found = host != null && NetworkInterface.getNetworkInterfaces()
            .asSequence()
            .any { networkInterface ->
                networkInterface.inetAddresses
                    .asSequence()
                    .any { host == it.hostAddress }
            } && isPortAvailable(host, port)
        if (found) {
            serviceName = resolved?.serviceName
            observer.onChanged(host!! to port)
        }
        if (discovery.onLookedUp(info, found)) onEnded()
    }

    private fun isPortAvailable(host: String, port: Int) = try {
        ServerSocket().use {
            it.bind(InetSocketAddress(host, port), 1)
            false
        }
    } catch (e: IOException) {
        true
    }

    internal class DiscoveryListener(private val adbMdns: AdbMdns) : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {
            Log.v(TAG, "onDiscoveryStarted: $serviceType")

            adbMdns.discovery.onStarted()
        }

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.v(TAG, "onStartDiscoveryFailed: $serviceType, $errorCode")

            adbMdns.discovery.onStartFailed()
        }

        override fun onDiscoveryStopped(serviceType: String) {
            Log.v(TAG, "onDiscoveryStopped: $serviceType")

            if (adbMdns.discovery.onStopped()) adbMdns.onEnded()
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.v(TAG, "onStopDiscoveryFailed: $serviceType, $errorCode")

            // NsdManager drops the listener here as well, so it is free for a new search.
            adbMdns.discovery.onStopped()
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            Log.v(TAG, "onServiceFound: ${serviceInfo.serviceName}")

            adbMdns.onServiceFound(serviceInfo)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            Log.v(TAG, "onServiceLost: ${serviceInfo.serviceName}")

            adbMdns.onServiceLost(serviceInfo)
        }
    }

    internal class ResolveListener(private val adbMdns: AdbMdns, private val info: NsdServiceInfo) : NsdManager.ResolveListener {
        override fun onResolveFailed(nsdServiceInfo: NsdServiceInfo, i: Int) = onAnswer(null)

        override fun onServiceResolved(nsdServiceInfo: NsdServiceInfo) = onAnswer(nsdServiceInfo)

        private fun onAnswer(resolved: NsdServiceInfo?) {
            try {
                adbMdns.onLookedUp(info, resolved)
            } finally {
                adbMdns.resolveQueue.done()
            }
        }
    }

    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
        const val TAG = "AdbMdns"
    }
}

/**
 * Brings the search NsdManager runs in line with the one that is wanted. Its calls are asynchronous
 * and one listener carries one search, so a stop or start that comes too early waits for the callback.
 * What the search finds has to be looked up, which goes on when Android has ended the search itself.
 */
internal class DiscoveryState(private val discover: () -> Unit, private val stopDiscovery: () -> Unit) {

    private enum class State { IDLE, STARTING, ACTIVE, STOPPING }

    private var state = State.IDLE

    /** Android ended the search by itself. Only the next [start] searches again. */
    private var over = false

    /** The services that are being looked up, and whether one of them was the right one. */
    private val lookingUp = HashSet<Any>()
    private var found = false

    @get:Synchronized
    var wanted = false
        private set

    @Synchronized
    fun start() {
        wanted = true
        over = false
        found = false
        reconcile()
    }

    @Synchronized
    fun stop() {
        wanted = false
        lookingUp.clear()
        reconcile()
    }

    @Synchronized
    fun onStarted() {
        state = State.ACTIVE
        reconcile()
    }

    @Synchronized
    fun onFound(service: Any) {
        if (wanted) lookingUp += service
    }

    /** Whether it still matters what [service] is. */
    @Synchronized
    fun isLookingUp(service: Any) = service in lookingUp

    /** [right]: it is what the search was for. Returns whether nothing more is to come, see [onStopped]. */
    @Synchronized
    fun onLookedUp(service: Any, right: Boolean): Boolean {
        if (!lookingUp.remove(service)) return false
        found = found || right
        return endsWithNothing()
    }

    /**
     * Returns whether Android ended a search that is still wanted, and nothing was found, as after a "no" to its device
     * picker. Another search would only bring the picker back. After a "yes" it ends the search as well, but the device
     * that was picked is still being looked up then.
     */
    @Synchronized
    fun onStopped(): Boolean {
        over = wanted && state != State.STOPPING
        state = State.IDLE
        reconcile()
        return endsWithNothing()
    }

    private fun endsWithNothing(): Boolean {
        if (!wanted || !over || found || lookingUp.isNotEmpty()) return false
        wanted = false
        return true
    }

    /** A failed start is not repeated on its own; the next [start] tries again. */
    @Synchronized
    fun onStartFailed() {
        state = State.IDLE
        wanted = false
    }

    private fun reconcile() {
        if (wanted && !over && state == State.IDLE) {
            state = State.STARTING
            try {
                discover()
            } catch (e: Exception) {
                Log.w("AdbMdns", "Failed to start discovery", e)
                state = State.IDLE
                wanted = false
            }
        } else if (!wanted && state == State.ACTIVE) {
            state = State.STOPPING
            try {
                stopDiscovery()
            } catch (e: Exception) {
                Log.w("AdbMdns", "Failed to stop discovery", e)
                state = State.IDLE
            }
        }
    }
}

/** Runs [action] for one item at a time; the next item starts when [done] is called. */
internal class SerialQueue<T>(private val action: (T) -> Unit) {

    private val pending = ArrayDeque<T>()
    private var busy = false

    @Synchronized
    fun add(item: T) {
        pending.add(item)
        next()
    }

    @Synchronized
    fun done() {
        busy = false
        next()
    }

    private fun next() {
        if (busy) return
        val item = pending.removeFirstOrNull() ?: return
        busy = true
        action(item)
    }
}
