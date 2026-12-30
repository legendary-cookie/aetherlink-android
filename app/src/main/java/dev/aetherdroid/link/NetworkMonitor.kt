package dev.aetherdroid.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Lifecycle-safe [ConnectivityManager.NetworkCallback] monitor that detects
 * Wi-Fi <-> Cellular <-> VPN/Tailscale interface transitions and notifies the
 * caller (debounced) so active streams and LAN discovery can recover automatically.
 */
class NetworkMonitor(
    context: Context,
    private val debounceMs: Long = 350L,
    private val onNetworkChanged: () -> Unit,
) {
    private val cm = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val registered = AtomicBoolean(false)
    private val lastNotifyMs = AtomicLong(0L)

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = notifyDebounced()
        override fun onLost(network: Network) = notifyDebounced()
        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities,
        ) = notifyDebounced()
    }

    fun start(): Boolean {
        val manager = cm ?: return false
        if (!registered.compareAndSet(false, true)) return true
        return try {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            manager.registerNetworkCallback(req, callback)
            true
        } catch (_: Throwable) {
            registered.set(false)
            false
        }
    }

    fun stop() {
        val manager = cm ?: return
        if (registered.compareAndSet(true, false)) {
            try {
                manager.unregisterNetworkCallback(callback)
            } catch (_: Throwable) {
            }
        }
    }

    fun isRegistered(): Boolean = registered.get()

    fun currentTransportLabel(): String {
        val manager = cm ?: return "Unknown"
        val active = manager.activeNetwork ?: return "Offline"
        val caps = manager.getNetworkCapabilities(active) ?: return "Offline"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN / Tailscale"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "Other"
        }
    }

    internal fun notifyDebounced(nowMs: Long = System.currentTimeMillis()) {
        if (!registered.get()) return
        val prev = lastNotifyMs.get()
        if (nowMs - prev >= debounceMs && lastNotifyMs.compareAndSet(prev, nowMs)) {
            onNetworkChanged()
        }
    }
}
