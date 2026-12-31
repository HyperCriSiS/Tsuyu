package moe.shizuku.manager.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import moe.shizuku.manager.ShizukuApplication
import java.io.IOException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArraySet

@RequiresApi(Build.VERSION_CODES.R)
class AdbMdns(
    context: Context, private val serviceType: String,
    // Android ended the search by itself, and nothing was found. Only the next [start] searches again.
    private val onEnded: () -> Unit = {},
    private val observer: Observer<Pair<String, Int>>
) {

    @Volatile
    private var serviceName: String? = null
    private val listener = DiscoveryListener(this)
    private val nsdManager: NsdManager = context.applicationContext.getSystemService(NsdManager::class.java)
    private val discovery = DiscoveryState(
        { nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener) },
        { nsdManager.stopServiceDiscovery(listener) }
    )

    // What Android 14 and newer is asked right now. It goes on until there is an answer.
    private val resolving = CopyOnWriteArraySet<ResolveListener>()

    fun start() {
        keepServiceRunning()
        discovery.start()
    }

    /**
     * Android 12 and 13 end their mDNS service ten seconds after the last search. adbd registers there only when wireless
     * debugging goes on, so no search found it any more until then. One search stays open as long as this process runs.
     */
    private fun keepServiceRunning() {
        if (Build.VERSION.SDK_INT !in Build.VERSION_CODES.S..Build.VERSION_CODES.TIRAMISU || keeper != null) return
        val listener = Keeper()
        keeper = listener
        runCatching { nsdManager.discoverServices(TLS_CONNECT, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { keeper = null }
    }

    private class Keeper : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) = Unit
        // The next search tries again.
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { keeper = null }
        override fun onDiscoveryStopped(serviceType: String) { keeper = null }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        override fun onServiceFound(serviceInfo: NsdServiceInfo) = Unit
        override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
    }

    fun stop() {
        discovery.stop()
        // One may just have been answered.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            for (listener in resolving) runCatching { nsdManager.stopServiceResolution(listener) }
        }
        resolving.clear()
    }

    private fun onServiceFound(info: NsdServiceInfo) {
        discovery.onFound(info)
        lookUp(info)
    }

    private fun lookUp(info: NsdServiceInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val listener = ResolveListener(this, info)
            resolving += listener
            nsdManager.resolveService(info, listener)
        } else {
            val resolver = resolvers.take()
            resolver.resolveService(info, ResolveListener(this, info) { resolvers.give(resolver) })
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
        val own = host != null && NetworkInterface.getNetworkInterfaces()
            .asSequence()
            .any { networkInterface ->
                networkInterface.inetAddresses
                    .asSequence()
                    .any { host == it.hostAddress }
            }
        val found = own && isPortAvailable(host!!, port)
        if (own && !found && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // For some time after a search Android answers from its memory, with the port from before wireless debugging
            // went off and on again. The new port gets there after about a second, which Android does not tell. The question
            // is [info] again, because Android does not take back its own answer. Older versions have no such memory.
            Handler(Looper.getMainLooper()).postDelayed({ if (discovery.isLookingUp(info)) lookUp(info) }, LOOK_UP_AGAIN_MS)
            return
        }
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

    internal class ResolveListener(
        private val adbMdns: AdbMdns, private val info: NsdServiceInfo, private val onDone: () -> Unit = {}
    ) : NsdManager.ResolveListener {
        override fun onResolveFailed(nsdServiceInfo: NsdServiceInfo, i: Int) = onAnswer(null)

        override fun onServiceResolved(nsdServiceInfo: NsdServiceInfo) = onAnswer(nsdServiceInfo)

        private fun onAnswer(resolved: NsdServiceInfo?) {
            adbMdns.resolving -= this
            onDone()
            adbMdns.onLookedUp(info, resolved)
        }
    }

    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
        const val TAG = "AdbMdns"
        private const val LOOK_UP_AGAIN_MS = 2_000L

        @Volatile
        private var keeper: Keeper? = null

        /**
         * Before Android 14 one NsdManager resolves one service at a time, without a time limit or a way to cancel. A
         * device that has left without saying so never answers, and would block all others until this process ends.
         */
        private val resolvers = Pool {
            val context = ShizukuApplication.appContext
            context.createConfigurationContext(context.resources.configuration).getSystemService(NsdManager::class.java)
        }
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

/** Hands out what is not in use, and makes another one if there is none. */
internal class Pool<T>(private val create: () -> T) {

    private val free = ArrayDeque<T>()

    @Synchronized
    fun take(): T = free.removeFirstOrNull() ?: create()

    @Synchronized
    fun give(item: T) {
        free.add(item)
    }
}
