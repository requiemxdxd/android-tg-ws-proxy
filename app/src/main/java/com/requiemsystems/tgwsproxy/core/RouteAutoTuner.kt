package com.requiemsystems.tgwsproxy.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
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
        private const val PROBE_TIMEOUT_MS = 2_600L
        private const val MIN_PROBE_INTERVAL_MS = 18_000L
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
    private val lastProbeFinishedMs = AtomicLong(0L)
    @Volatile
    private var currentJob: Job? = null

    private fun monoMs(): Long = System.nanoTime() / 1_000_000L

    fun reset() {
        currentJob?.cancel()
        currentJob = null
        running.set(false)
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

        currentJob = scope.launch(Dispatchers.IO) {
            try {
                runExpressBenchmark(reason)
            } catch (_: Throwable) {
            } finally {
                lastProbeFinishedMs.set(monoMs())
                running.set(false)
            }
        }
    }

    private suspend fun runExpressBenchmark(reason: String) = coroutineScope {
        val allDomains = balancer.allDomains()
        if (allDomains.isEmpty()) return@coroutineScope

        // Pick up to 3 distinct CF domains (always include current top candidate)
        val prioritized = balancer.getDomainsForDc(2)
        val benchDomains = (prioritized.take(1) + allDomains.shuffled())
            .distinct()
            .take(MAX_DOMAINS_TO_BENCH)
        val primaryDomain = benchDomains.first()
        val isAuto = config.tlsSplitMode == TlsSplitMode.AUTO
        val manualSplit = if (config.tlsSplitMode.isSplitting) config.tlsSplitMode else TlsSplitMode.OFF

        // 1. Parallel lightweight probes (~15 KB total, <= 2.6s wall clock)
        val cfTlsDeferreds = if (!config.disableSecure) {
            if (isAuto) {
                // Probe plain TLS & TLS_RECORD across all 3 domains + SNI/2B on primaryDomain in parallel
                // so a single broken domain never hides a working TLS Split bypass.
                val plainTasks = benchDomains.map { domain ->
                    async(Dispatchers.IO) { probeCfWs(domain, secure = true, mode = TlsSplitMode.OFF) }
                }
                val recTasks = benchDomains.map { domain ->
                    async(Dispatchers.IO) { probeCfWs(domain, secure = true, mode = TlsSplitMode.TLS_RECORD) }
                }
                val otherSplitTasks = listOf(TlsSplitMode.SNI, TlsSplitMode.HEADER_2B).map { mode ->
                    async(Dispatchers.IO) { probeCfWs(primaryDomain, secure = true, mode = mode) }
                }
                plainTasks + recTasks + otherSplitTasks
            } else {
                benchDomains.map { domain ->
                    async(Dispatchers.IO) { probeCfWs(domain, secure = true, mode = manualSplit) }
                }
            }
        } else {
            emptyList()
        }

        val cfHttp80Deferreds = benchDomains.map { domain ->
            async(Dispatchers.IO) { probeCfWs(domain, secure = false, mode = TlsSplitMode.OFF) }
        }
        val tcpDeferred = async(Dispatchers.IO) { probeDirectTcp() }

        var tlsHits = cfTlsDeferreds.awaitAll().filterNotNull()
        val http80Hits = cfHttp80Deferreds.awaitAll().filterNotNull()
        val tcpRtt = tcpDeferred.await()

        // If TLS on primaryDomain failed while another domain responded cleanly on HTTP 80,
        // verify SNI & 2B split on that proven live domain once before falling back to port 80.
        if (isAuto && !config.disableSecure && tlsHits.isEmpty() && http80Hits.isNotEmpty()) {
            val liveDomain = http80Hits.sortedBy { it.rttMs }.first().domain
            if (liveDomain != primaryDomain) {
                tlsHits = listOf(TlsSplitMode.SNI, TlsSplitMode.HEADER_2B).map { mode ->
                    async(Dispatchers.IO) { probeCfWs(liveDomain, secure = true, mode = mode) }
                }.awaitAll().filterNotNull()
            }
        }

        // 2. Choose fastest clean strategy without user intervention
        if (tlsHits.isNotEmpty()) {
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
            balancer.applyRankedDomains(ranked)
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
            return@coroutineScope
        }

        if (http80Hits.isNotEmpty()) {
            val sorted80 = http80Hits.sortedBy { it.rttMs }
            val ranked80 = sorted80.map { it.domain }
            balancer.applyRankedDomains(ranked80)
            latestRankedDomains = ranked80
            latestActiveSplitMode = TlsSplitMode.OFF
            CfWebSocket.recordCfSuccess()
            CfWebSocket.preferPort80Now()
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

    private suspend fun probeCfWs(domain: String, secure: Boolean, mode: TlsSplitMode): CfProbeHit? =
        withContext(Dispatchers.IO) {
            val host = "kws2.$domain"
            val started = System.nanoTime()
            try {
                val ws = RawWebSocket.connect(
                    host = host,
                    domain = host,
                    timeoutMs = PROBE_TIMEOUT_MS,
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

    private suspend fun probeDirectTcp(): Long? = withContext(Dispatchers.IO) {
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
