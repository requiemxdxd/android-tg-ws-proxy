package com.requiemsystems.tgwsproxy

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Watches default network transitions (Wi-Fi <-> 4G/5G) with debouncing so stale
 * WebSocket/HTTP2 pools and TLS cooldowns are flushed automatically on network switch.
 */
class NetworkMonitor(
    context: Context,
    private val scope: CoroutineScope,
    private val onNetworkSwitched: suspend () -> Unit
) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var registered = false
    private var activeNetworkId: Long? = null
    private var lastKnownNetworkId: Long? = null
    private var lastTransportSignature: Int? = null
    private var debounceJob: Job? = null

    private fun transportSignature(caps: NetworkCapabilities): Int {
        var mask = 0
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) mask = mask or 1
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) mask = mask or 2
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) mask = mask or 4
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) mask = mask or 8
        return mask
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val id = network.networkHandle
            val previous = lastKnownNetworkId
            activeNetworkId = id
            lastKnownNetworkId = id
            if (previous != null && previous != id) {
                scheduleNotify()
            }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val id = network.networkHandle
            if (activeNetworkId != null && id != activeNetworkId) {
                return
            }
            val sig = transportSignature(networkCapabilities)
            if (activeNetworkId == null) {
                activeNetworkId = id
            }
            val prevSig = lastTransportSignature
            lastTransportSignature = sig
            if (lastKnownNetworkId == null) {
                lastKnownNetworkId = id
            } else if (prevSig != null && prevSig != sig) {
                lastKnownNetworkId = id
                scheduleNotify()
            }
        }

        override fun onLost(network: Network) {
            // Keep lastKnownNetworkId intact so the subsequent onAvailable() on the new
            // network (e.g. Wi-Fi -> Cellular transition) reliably triggers onNetworkSwitched().
            if (activeNetworkId == network.networkHandle) {
                activeNetworkId = null
            }
        }
    }

    fun start() {
        val manager = cm ?: return
        if (registered) return
        runCatching {
            val current = manager.activeNetwork
            val handle = current?.networkHandle
            activeNetworkId = handle
            lastKnownNetworkId = handle
            lastTransportSignature = current?.let { manager.getNetworkCapabilities(it) }?.let(::transportSignature)
            manager.registerDefaultNetworkCallback(callback)
            registered = true
        }
    }

    fun stop() {
        debounceJob?.cancel()
        debounceJob = null
        val manager = cm
        if (registered && manager != null) {
            runCatching { manager.unregisterNetworkCallback(callback) }
            registered = false
        }
        activeNetworkId = null
        lastKnownNetworkId = null
        lastTransportSignature = null
    }

    private fun scheduleNotify() {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(800L)
            onNetworkSwitched()
        }
    }
}
