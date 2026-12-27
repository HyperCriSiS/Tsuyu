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
    // Android ended the search by itself. Only the next [start] searches again.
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
        nsdManager.resolveService(it, ResolveListener(this))
    }

    fun start() = discovery.start()

    fun stop() = discovery.stop()

    private fun onServiceFound(info: NsdServiceInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            nsdManager.resolveService(info, ResolveListener(this))
        } else {
            resolveQueue.add(info)
        }
    }

    private fun onServiceLost(info: NsdServiceInfo) {
        if (info.serviceName == serviceName) observer.onChanged("" to -1)
    }

    private fun onServiceResolved(resolvedService: NsdServiceInfo) {
        val host = resolvedService.host?.hostAddress ?: return
        if (discovery.wanted && NetworkInterface.getNetworkInterfaces()
                .asSequence()
                .any { networkInterface ->
                    networkInterface.inetAddresses
                        .asSequence()
                        .any { host == it.hostAddress }
                }
            && isPortAvailable(host, resolvedService.port)
        ) {
            serviceName = resolvedService.serviceName
            observer.onChanged(host to resolvedService.port)
        }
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

    internal class ResolveListener(private val adbMdns: AdbMdns) : NsdManager.ResolveListener {
        override fun onResolveFailed(nsdServiceInfo: NsdServiceInfo, i: Int) {
            adbMdns.resolveQueue.done()
        }

        override fun onServiceResolved(nsdServiceInfo: NsdServiceInfo) {
            try {
                adbMdns.onServiceResolved(nsdServiceInfo)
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
 */
internal class DiscoveryState(private val discover: () -> Unit, private val stopDiscovery: () -> Unit) {

    private enum class State { IDLE, STARTING, ACTIVE, STOPPING }

    private var state = State.IDLE

    @get:Synchronized
    var wanted = false
        private set

    @Synchronized
    fun start() {
        wanted = true
        reconcile()
    }

    @Synchronized
    fun stop() {
        wanted = false
        reconcile()
    }

    @Synchronized
    fun onStarted() {
        state = State.ACTIVE
        reconcile()
    }

    /**
     * Returns whether Android ended a search that is still wanted, as after a "no" to its device picker. It is over
     * then like one that failed to start: another one would only bring the picker back.
     */
    @Synchronized
    fun onStopped(): Boolean {
        val ended = wanted && state != State.STOPPING
        if (ended) wanted = false
        state = State.IDLE
        reconcile()
        return ended
    }

    /** A failed start is not repeated on its own; the next [start] tries again. */
    @Synchronized
    fun onStartFailed() {
        state = State.IDLE
        wanted = false
    }

    private fun reconcile() {
        if (wanted && state == State.IDLE) {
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
