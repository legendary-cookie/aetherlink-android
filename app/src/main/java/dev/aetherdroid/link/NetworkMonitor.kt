package dev.aetherdroid.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Lifecycle-safe default-network [ConnectivityManager.NetworkCallback] monitor that detects
 * genuine Wi-Fi <-> Cellular <-> VPN/Tailscale default-route transitions (ignoring initial
 * registration callbacks and signal/bandwidth-only churn) with trailing-edge debouncing so
 * Wi-Fi-loss -> cellular-recovery transitions always deliver the final healthy state.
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
    private val lastSignature = AtomicReference<String?>(null)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingTrailing = Runnable {
        if (registered.get()) {
            lastNotifyMs.set(System.currentTimeMillis())
            onNetworkChanged()
        }
    }

    private fun buildSignature(network: Network?, caps: NetworkCapabilities?): String {
        if (network == null || caps == null) return "offline"
        val transports = buildString {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) append('V')
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) append('W')
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) append('C')
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) append('E')
        }
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return "${network}:$transports:$validated"
    }

    private fun onSignatureObserved(sig: String) {
        if (!registered.get()) return
        val prev = lastSignature.getAndSet(sig)
        // Skip initial baseline callback upon registration and ignore no-op capability churn.
        if (prev == null || prev == sig) return
        mainHandler.removeCallbacks(pendingTrailing)
        mainHandler.postDelayed(pendingTrailing, debounceMs.coerceAtLeast(0L))
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val caps = cm?.getNetworkCapabilities(network)
            onSignatureObserved(buildSignature(network, caps))
        }

        override fun onLost(network: Network) {
            onSignatureObserved("offline")
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities,
        ) {
            onSignatureObserved(buildSignature(network, networkCapabilities))
        }
    }

    fun start(): Boolean {
        val manager = cm ?: return false
        if (!registered.compareAndSet(false, true)) return true
        lastSignature.set(null)
        return try {
            manager.registerDefaultNetworkCallback(callback)
            true
        } catch (_: Throwable) {
            registered.set(false)
            false
        }
    }

    fun stop() {
        val manager = cm ?: return
        if (registered.compareAndSet(true, false)) {
            mainHandler.removeCallbacks(pendingTrailing)
            lastSignature.set(null)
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
