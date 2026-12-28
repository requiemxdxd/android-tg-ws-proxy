package com.requiemsystems.tgwsproxy.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Background zero-latency network optimizer & health probe:
 * - Runs completely asynchronously after proxy start, network changes, idle wakeups, or route stalls.
 * - Benchmarks RTT across multiple Cloudflare domains and TLS split strategies
 *   (Plain TLS, TLS Record Split, SNI Split, 2B Header Split), plus CF WS 80 & Direct TCP 443.
 * - Ranks fastest working CF domains into [CfBalancer] and dynamically adjusts the active
 *   [TlsSplitMode] without interrupting live Telegram sessions.
 */
class RouteAutoTuner(
    private val scope: CoroutineScope,
    private val config: ProxyConfig,
    private val balancer: CfBalancer,
    private val onTlsSplitResolved: (TlsSplitMode) -> Unit,
    private val onCfPreferred: () -> Unit,
    private val onTcpPreferred: () -> Unit = {}
) {
    companion object {
        private const val PROBE_TIMEOUT_MS = 2_000L
        private const val EARLY_TLS_GRACE_MS = 300L
        private const val EARLY_SPLIT_GRACE_MS = 350L
        private const val EARLY_HTTP80_GRACE_MS = 220L
        private const val MIN_PROBE_INTERVAL_MS = 45_000L
        private const val MAX_DOMAINS_TO_BENCH = 3

        @Volatile
        var latestRankedDomains: List<String> = emptyList()
            private set

        @Volatile
        var latestActiveSplitMode: TlsSplitMode? = null
            private set
    }

    private data class CfProbeHit(
        val domain: String,
        val mode: TlsSplitMode,
        val rttMs: Long
    )

    @Volatile
    var activeTlsSplitMode: TlsSplitMode =
        if (config.tlsSplitMode.isSplitting) config.tlsSplitMode else TlsSplitMode.OFF
        private set

    @Volatile
    var activeModeBadge: String? = null
        private set

    @Volatile
    var summary: String? = null
        private set

    private val running = AtomicBoolean(false)
    private val initialProbeDone = AtomicBoolean(false)
    private val lastProbeFinishedMs = AtomicLong(0L)
    @Volatile
    private var currentJob: Job? = null

    fun isInitialProbeRunning(): Boolean = running.get() && !initialProbeDone.get()

    private fun monoMs(): Long = System.nanoTime() / 1_000_000L

    fun reset() {
        currentJob?.cancel()
        currentJob = null
        running.set(false)
        initialProbeDone.set(false)
        lastProbeFinishedMs.set(0L)
        activeTlsSplitMode = if (config.tlsSplitMode.isSplitting) config.tlsSplitMode else TlsSplitMode.OFF
        activeModeBadge = null
        summary = null
        latestRankedDomains = emptyList()
        latestActiveSplitMode = null
    }

    /**
     * Schedules an asynchronous background express probe.
     * [force] bypasses the minimum cooldown interval (used on initial start and network switch).
     */
    fun scheduleProbe(reason: String, force: Boolean = false) {
        if (!config.fallbackCfProxy) {
            summary = null
            return
        }
        val now = monoMs()
        if (!force && (now - lastProbeFinishedMs.get()) < MIN_PROBE_INTERVAL_MS) {
            return
        }
        if (!running.compareAndSet(false, true)) {
            return
        }

        currentJob = scope.launch(ProxyDispatchers.network) {
            try {
                runExpressBenchmark(reason)
            } catch (_: Throwable) {
            } finally {
                initialProbeDone.set(true)
                lastProbeFinishedMs.set(monoMs())
                running.set(false)
            }
        }
    }

    private fun applyTlsWinner(
        reason: String,
        tlsHits: List<CfProbeHit>,
        isAuto: Boolean,
        manualSplit: TlsSplitMode
    ) {
        val chosenMode: TlsSplitMode
        val winningHit: CfProbeHit

        if (isAuto) {
            val plainHits = tlsHits.filter { it.mode == TlsSplitMode.OFF }.sortedBy { it.rttMs }
            val splitHits = tlsHits.filter { it.mode.isSplitting }.sortedWith(
                compareBy<CfProbeHit> { it.rttMs }.thenBy { modePriority(it.mode) }
            )
            val bestPlain = plainHits.firstOrNull()
            val bestSplit = splitHits.firstOrNull()
            if (bestPlain != null && (bestSplit == null || bestPlain.rttMs <= bestSplit.rttMs + 400L)) {
                chosenMode = TlsSplitMode.OFF
                winningHit = bestPlain
            } else if (bestSplit != null) {
                chosenMode = bestSplit.mode
                winningHit = bestSplit
            } else {
                chosenMode = TlsSplitMode.OFF
                winningHit = tlsHits.minBy { it.rttMs }
            }
        } else {
            chosenMode = manualSplit
            winningHit = tlsHits.minBy { it.rttMs }
        }

        // Rank all responding domains fastest-first in CfBalancer
        val ranked = tlsHits
            .groupBy { it.domain }
            .mapValues { (_, list) -> list.minOf { it.rttMs } }
            .entries
            .sortedBy { it.value }
            .map { it.key }
        balancer.applyRankedDomains(ranked, preserveExisting = (reason == "stall"))
        latestRankedDomains = ranked

        activeTlsSplitMode = chosenMode
        latestActiveSplitMode = chosenMode
        onTlsSplitResolved(chosenMode)
        CfWebSocket.recordCfSuccess()
        CfWebSocket.preferTlsNow()
        onCfPreferred()

        val modeLabel = if (chosenMode.isSplitting) "CF 443·${chosenMode.shortLabel}" else "CF 443"
        activeModeBadge = when {
            chosenMode.isSplitting -> "CF·${chosenMode.shortLabel}"
            config.cfProxyH2Media -> "CF + H2"
            else -> "CF WS"
        }
        summary = "$modeLabel · ${winningHit.rttMs} ms"
        ProxyLogger.info(
            "Автоподбор ($reason): $modeLabel (${winningHit.rttMs} ms, домен ${ProxyLogger.censorDomains(winningHit.domain)})",
            routeBadge = "CF WS",
            essential = true
        )
    }

    private suspend fun runExpressBenchmark(reason: String) = coroutineScope {
        val allDomains = balancer.allDomains()
        if (allDomains.isEmpty()) return@coroutineScope

        // Pick up to 3 distinct CF domains (always include current top candidate)
        val prioritized = balancer.getDomainsForDc(2)
        val benchDomains = (prioritized.take(1) + allDomains.shuffled())
            .distinct()
            .take(MAX_DOMAINS_TO_BENCH)
        val splitBenchDomains = benchDomains.take(2)
        val isAuto = config.tlsSplitMode == TlsSplitMode.AUTO
        val manualSplit = if (config.tlsSplitMode.isSplitting) config.tlsSplitMode else TlsSplitMode.OFF

        val firstPlainTls = CompletableDeferred<Unit>()
        val firstSplitTls = CompletableDeferred<Unit>()
        val firstHttp80 = CompletableDeferred<Unit>()
        val allTlsDone = CompletableDeferred<Unit>()
        val allCfDone = CompletableDeferred<Unit>()
        val tcpHitSignal = CompletableDeferred<Unit>()

        // 1. Single simultaneous parallel wave: Plain TLS + TLS Split (Rec/SNI/2B across top domains)
        //    + CF HTTP 80 + Direct TCP 443 all tested concurrently (zero sequential round 2!)
        val tlsTotalExpected = if (!config.disableSecure) {
            if (isAuto) benchDomains.size * 2 + splitBenchDomains.size * 2 else benchDomains.size
        } else {
            0
        }
        val cfTotalExpected = tlsTotalExpected + benchDomains.size
        val tlsRemaining = AtomicInteger(tlsTotalExpected)
        val cfRemaining = AtomicInteger(cfTotalExpected)
        if (tlsTotalExpected == 0) allTlsDone.complete(Unit)

        fun markTlsCompleted() {
            if (tlsRemaining.decrementAndGet() == 0) allTlsDone.complete(Unit)
            if (cfRemaining.decrementAndGet() == 0) allCfDone.complete(Unit)
        }

        fun markHttp80Completed() {
            if (cfRemaining.decrementAndGet() == 0) allCfDone.complete(Unit)
        }

        val cfTlsDeferreds = if (!config.disableSecure) {
            if (isAuto) {
                val plainTasks = benchDomains.map { domain ->
                    async(ProxyDispatchers.network) {
                        try {
                            probeCfWs(domain, secure = true, mode = TlsSplitMode.OFF)?.also {
                                firstPlainTls.complete(Unit)
                            }
                        } finally {
                            markTlsCompleted()
                        }
                    }
                }
                val recTasks = benchDomains.map { domain ->
                    async(ProxyDispatchers.network) {
                        try {
                            probeCfWs(domain, secure = true, mode = TlsSplitMode.TLS_RECORD)?.also {
                                firstSplitTls.complete(Unit)
                            }
                        } finally {
                            markTlsCompleted()
                        }
                    }
                }
                val otherSplitTasks = splitBenchDomains.flatMap { domain ->
                    listOf(TlsSplitMode.SNI, TlsSplitMode.HEADER_2B).map { mode ->
                        async(ProxyDispatchers.network) {
                            try {
                                probeCfWs(domain, secure = true, mode = mode)?.also {
                                    firstSplitTls.complete(Unit)
                                }
                            } finally {
                                markTlsCompleted()
                            }
                        }
                    }
                }
                plainTasks + recTasks + otherSplitTasks
            } else {
                benchDomains.map { domain ->
                    async(ProxyDispatchers.network) {
                        try {
                            probeCfWs(domain, secure = true, mode = manualSplit)?.also {
                                firstPlainTls.complete(Unit)
                            }
                        } finally {
                            markTlsCompleted()
                        }
                    }
                }
            }
        } else {
            emptyList()
        }

        val cfHttp80Deferreds = benchDomains.map { domain ->
            async(ProxyDispatchers.network) {
                try {
                    probeCfWs(domain, secure = false, mode = TlsSplitMode.OFF)?.also {
                        firstHttp80.complete(Unit)
                    }
                } finally {
                    markHttp80Completed()
                }
            }
        }
        val tcpDeferred = async(ProxyDispatchers.network) {
            probeDirectTcp()?.also { tcpHitSignal.complete(Unit) }
        }

        // Event-driven early stop:
        // - Plain TLS hit -> brief grace window to rank fastest domains -> cancel losers
        // - TLS Split hit -> brief grace window for plain TLS to catch up -> cancel losers
        // - All TLS failed + HTTP 80 hit -> brief grace window to rank port-80 domains -> cancel TCP
        // - All CF failed + Direct TCP hit -> finish immediately
        val earlyStopJob = launch(ProxyDispatchers.network) {
            val trigger = select<String> {
                if (cfTlsDeferreds.isNotEmpty()) {
                    firstPlainTls.onAwait { "plain" }
                    firstSplitTls.onAwait { "split" }
                }
                allTlsDone.onAwait { "tls_done" }
            }
            when (trigger) {
                "plain" -> {
                    delay(EARLY_TLS_GRACE_MS)
                    cfTlsDeferreds.forEach { if (!it.isCompleted) it.cancel() }
                    cfHttp80Deferreds.forEach { if (!it.isCompleted) it.cancel() }
                    if (!tcpDeferred.isCompleted) tcpDeferred.cancel()
                }
                "split" -> {
                    delay(EARLY_SPLIT_GRACE_MS)
                    cfTlsDeferreds.forEach { if (!it.isCompleted) it.cancel() }
                    cfHttp80Deferreds.forEach { if (!it.isCompleted) it.cancel() }
                    if (!tcpDeferred.isCompleted) tcpDeferred.cancel()
                }
                "tls_done" -> {
                    val next = select<String> {
                        firstHttp80.onAwait { "http80" }
                        allCfDone.onAwait { "cf_done" }
                    }
                    if (next == "http80") {
                        delay(EARLY_HTTP80_GRACE_MS)
                        cfHttp80Deferreds.forEach { if (!it.isCompleted) it.cancel() }
                        if (!tcpDeferred.isCompleted) tcpDeferred.cancel()
                    } else if (tcpHitSignal.isCompleted) {
                        // TCP already ready and all CF routes failed
                    }
                }
            }
        }

        val tlsHits: List<CfProbeHit> = try {
            cfTlsDeferreds.mapNotNull { runCatching { it.await() }.getOrNull() }
        } finally {
            if (tlsTotalExpected > 0) allTlsDone.complete(Unit)
        }
        currentCoroutineContext().ensureActive()

        // 2. Choose fastest clean strategy without user intervention
        if (tlsHits.isNotEmpty()) {
            earlyStopJob.cancel()
            cfHttp80Deferreds.forEach { if (!it.isCompleted) it.cancel() }
            if (!tcpDeferred.isCompleted) tcpDeferred.cancel()
            applyTlsWinner(reason, tlsHits, isAuto, manualSplit)
            return@coroutineScope
        }

        val http80Hits = cfHttp80Deferreds.mapNotNull { runCatching { it.await() }.getOrNull() }
        earlyStopJob.cancel()
        currentCoroutineContext().ensureActive()

        if (http80Hits.isNotEmpty()) {
            if (!tcpDeferred.isCompleted) tcpDeferred.cancel()
            val sorted80 = http80Hits.sortedBy { it.rttMs }
            val ranked80 = sorted80.map { it.domain }
            balancer.applyRankedDomains(ranked80, preserveExisting = (reason == "stall"))
            latestRankedDomains = ranked80
            latestActiveSplitMode = TlsSplitMode.OFF
            CfWebSocket.recordCfSuccess()
            CfWebSocket.markTlsPortBlocked()
            onCfPreferred()

            val best = sorted80.first()
            activeModeBadge = "CF 80"
            summary = "CF 80 · ${best.rttMs} ms"
            ProxyLogger.info(
                "Автоподбор ($reason): CF WS 80 (${best.rttMs} ms — порт 443 недоступен)",
                routeBadge = "CF WS",
                essential = true
            )
            return@coroutineScope
        }

        val tcpRtt = runCatching { tcpDeferred.await() }.getOrNull()
        currentCoroutineContext().ensureActive()
        if (tcpRtt != null) {
            CfWebSocket.activateGlobalCooldown(60_000L)
            onTcpPreferred()
            activeModeBadge = "TCP 443"
            summary = "TCP 443 · $tcpRtt ms"
            ProxyLogger.info(
                "Автоподбор ($reason): прямой TCP 443 ($tcpRtt ms — Cloudflare недоступен)",
                routeBadge = "TCP",
                essential = true
            )
            return@coroutineScope
        }

        activeModeBadge = null
        summary = null
        ProxyLogger.debug("Автоподбор ($reason): ни один экспресс-маршрут не ответил", routeBadge = "CF WS")
    }

    private fun modePriority(mode: TlsSplitMode): Int = when (mode) {
        TlsSplitMode.TLS_RECORD -> 0
        TlsSplitMode.SNI -> 1
        TlsSplitMode.HEADER_2B -> 2
        else -> 3
    }

    private suspend fun probeCfWs(
        domain: String,
        secure: Boolean,
        mode: TlsSplitMode,
        timeoutMs: Long = PROBE_TIMEOUT_MS
    ): CfProbeHit? =
        withContext(ProxyDispatchers.network) {
            val host = "kws2.$domain"
            val started = System.nanoTime()
            try {
                val ws = RawWebSocket.connect(
                    host = host,
                    domain = host,
                    timeoutMs = timeoutMs,
                    path = ProxyConstants.WS_PATH,
                    secure = secure,
                    tlsSplitMode = if (secure) mode else TlsSplitMode.OFF,
                    bufferSize = 32 * 1024
                )
                val rtt = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
                ws.closeNow()
                CfProbeHit(domain = domain, mode = mode, rttMs = rtt)
            } catch (_: Throwable) {
                null
            }
        }

    private suspend fun probeDirectTcp(): Long? = withContext(ProxyDispatchers.network) {
        val ip = ProxyConstants.DC_DEFAULT_IPS[2] ?: "149.154.167.51"
        val started = System.nanoTime()
        try {
            Socket().use { sock ->
                RawWebSocket.configureSocket(sock, 32 * 1024, soTimeoutMs = PROBE_TIMEOUT_MS.toInt())
                sock.connect(InetSocketAddress(ip, 443), PROBE_TIMEOUT_MS.toInt())
                ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
            }
        } catch (_: Throwable) {
            null
        }
    }
}
