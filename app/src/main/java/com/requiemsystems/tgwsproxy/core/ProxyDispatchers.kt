package com.requiemsystems.tgwsproxy.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Isolated coroutine dispatchers for blocking proxy socket I/O and service lifecycle control.
 *
 * Why this exists:
 * Android's global [kotlinx.coroutines.Dispatchers.IO] is capped at 64 threads and is shared by
 * AndroidX DataStore, [AppUpdater], and UI persistence. When Telegram opens 25-60 concurrent
 * media/chat sockets (each needing 2-3 blocking socket threads), putting proxy sockets on
 * `Dispatchers.IO` saturates all 64 threads and deadlocks the entire app (Power button,
 * log filter toggles, and update checks all freeze simultaneously).
 *
 * Keeping proxy socket I/O on a dedicated cached daemon pool and service lifecycle on a
 * dedicated 2-thread control pool guarantees DataStore, UI, and Stop/Restart remain responsive
 * even under heavy Telegram media bursts.
 */
object ProxyDispatchers {

    private fun daemonFactory(prefix: String): ThreadFactory {
        val seq = AtomicInteger(1)
        return ThreadFactory { r ->
            Thread(r, "$prefix${seq.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
    }

    /**
     * Elastic daemon pool for blocking proxy TCP/TLS/WebSocket I/O.
     * Idle threads automatically exit after 30s so background sleep keeps zero extra threads alive.
     */
    private val networkExecutor = ThreadPoolExecutor(
        0,
        Int.MAX_VALUE,
        30L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
        daemonFactory("tgws-net-")
    )

    val network: CoroutineDispatcher = networkExecutor.asCoroutineDispatcher()

    /**
     * Dedicated lightweight pool for ProxyService start/stop/restart & telemetry so stopping
     * the proxy NEVER queues behind blocking socket threads or global Dispatchers.IO.
     */
    private val controlExecutor = ThreadPoolExecutor(
        2,
        2,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
        daemonFactory("tgws-ctrl-")
    ).apply {
        allowCoreThreadTimeOut(true)
    }

    val control: CoroutineDispatcher = controlExecutor.asCoroutineDispatcher()
}
