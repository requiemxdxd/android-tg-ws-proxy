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
    private var debounceJob: Job? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val id = network.networkHandle
            val previous = activeNetworkId
            activeNetworkId = id
            if (previous != null && previous != id) {
                scheduleNotify()
            }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (activeNetworkId == null) {
                activeNetworkId = network.networkHandle
            }
        }

        override fun onLost(network: Network) {
            if (activeNetworkId == network.networkHandle) {
                activeNetworkId = null
            }
        }
    }

    fun start() {
        val manager = cm ?: return
        if (registered) return
        runCatching {
            activeNetworkId = manager.activeNetwork?.networkHandle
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
    }

    private fun scheduleNotify() {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(800L)
            onNetworkSwitched()
        }
    }
}
