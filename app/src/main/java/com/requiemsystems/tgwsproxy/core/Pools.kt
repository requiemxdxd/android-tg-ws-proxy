package com.requiemsystems.tgwsproxy.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.pow

private fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

class WsPool(
    private val scope: CoroutineScope,
    private val config: ProxyConfig,
    private val stats: ProxyStats,
    private val isIdleProvider: () -> Boolean = { false }
) {
    companion object {
        private const val WS_POOL_MAX_AGE_MS = 18_000L
        private const val WS_POOL_CHECK_INTERVAL_MS = 8_000L
        private const val WS_POOL_IDLE_CHECK_MS = 30_000L
        private const val REFILL_BACKOFF_INITIAL_MS = 2_000L
        private const val REFILL_BACKOFF_MAX_MS = 20 * 60_000L
        private const val STALL_WINDOW_MS = 30_000L
        private const val STALL_QUARANTINE_THRESHOLD = 2
        private const val STALL_QUARANTINE_MS = 180_000L
    }

    data class Key(val dc: Int, val isMedia: Boolean, val isTestDc: Boolean) {
        fun badge(): String = "DC$dc${if (isTestDc) "t" else ""}${if (isMedia) "m" else ""}"
    }

    private data class Entry(val ws: RawWebSocket, val createdMs: Long)

    private val mutex = Mutex()
    private val idle = HashMap<Key, ArrayDeque<Entry>>()
    private val refilling = HashMap<Key, Job>()
    private val rotating = HashMap<Key, Job>()
    private val refillFailures = HashMap<Key, Int>()
    private val refillAfterMs = HashMap<Key, Long>()
    private val tryFrontingFirst = AtomicBoolean(false)
    @Volatile
    private var quarantinedUntilMs: Long = 0L
    private var stallCount = 0
    private var stallWindowStartMs = 0L

    fun isQuarantined(): Boolean = monotonicMs() < quarantinedUntilMs

    /**
     * Called when an active WS Pool session (149.154.167.220) silently blackholes traffic
     * (zombie-no-reply / upload-write-stall / zero-byte immediate close). After repeated stalls
     * within 30s, quarantines direct WS Pool for 3 minutes and flushes poisoned idle sockets
     * so traffic routes straight to working Cloudflare tunnels without 8-20s stalls per retry.
     */
    suspend fun reportSessionStall(reason: String) {
        val now = monotonicMs()
        var flushed: List<RawWebSocket> = emptyList()
        var jobsToCancel: List<Job> = emptyList()
        var enteredQuarantine = false

        mutex.withLock {
            if (stallWindowStartMs == 0L || (now - stallWindowStartMs) > STALL_WINDOW_MS) {
                stallWindowStartMs = now
                stallCount = 1
            } else {
                stallCount++
            }
            val threshold = if (CfWebSocket.isCfTlsBlocked()) 1 else STALL_QUARANTINE_THRESHOLD
            if (stallCount >= threshold) {
                val wasQuarantined = now < quarantinedUntilMs
                quarantinedUntilMs = now + STALL_QUARANTINE_MS
                stallCount = 0
                stallWindowStartMs = 0L
                if (!wasQuarantined) {
                    enteredQuarantine = true
                    jobsToCancel = refilling.values + rotating.values
                    val list = ArrayList<RawWebSocket>()
                    for (bucket in idle.values) {
                        for (e in bucket) list.add(e.ws)
                        bucket.clear()
                    }
                    flushed = list
                    refilling.clear()
                    rotating.clear()
                }
            }
        }
        jobsToCancel.forEach { it.cancel() }
        flushed.forEach { ws -> scope.launch(ProxyDispatchers.network) { ws.closeNow() } }
        if (enteredQuarantine) {
            ProxyLogger.info(
                "Прямой WS Pool режется провайдером ($reason) — переход на Cloudflare на ${STALL_QUARANTINE_MS / 60_000} мин",
                routeBadge = "WS Pool",
                essential = true
            )
        }
    }

    suspend fun get(dc: Int, isMedia: Boolean, isTestDc: Boolean = false): RawWebSocket? {
        val targetIp = config.resolveDirectTarget(dc, isMedia)
        if (targetIp == null || config.poolSize <= 0 || isQuarantined()) {
            return null
        }
        val key = Key(dc, isMedia, isTestDc)
        val domains = ProxyConstants.wsDomains(dc, isMedia)
        val now = monotonicMs()

        var hit: RawWebSocket? = null
        val staleList = ArrayList<RawWebSocket>()

        mutex.withLock {
            val bucket = idle.getOrPut(key) { ArrayDeque() }
            while (bucket.isNotEmpty()) {
                val entry = bucket.removeFirst()
                if (isStale(entry, now)) {
                    staleList.add(entry.ws)
                    continue
                }
                hit = entry.ws
                stats.poolHits.incrementAndGet()
                val ageSec = (now - entry.createdMs) / 1000.0
                ProxyLogger.debug(
                    "WS pool hit ${key.badge()} (age=${"%.1f".format(ageSec)}s, left=${bucket.size})",
                    dcBadge = key.badge(),
                    routeBadge = "WS Pool"
                )
                break
            }
            if (hit == null) {
                stats.poolMisses.incrementAndGet()
            }
            scheduleRefillLocked(key, targetIp, domains)
        }

        for (ws in staleList) {
            scope.launch(ProxyDispatchers.network) { runCatching { ws.close() } }
        }
        return hit
    }

    suspend fun warmup() {
        if (isQuarantined()) return
        var count = 0
        mutex.withLock {
            val distinctDcs = config.dcRedirects.keys.map { kotlin.math.abs(it) }.distinct()
            for (dc in distinctDcs) {
                for (isMedia in booleanArrayOf(false, true)) {
                    val targetIp = config.resolveDirectTarget(dc, isMedia) ?: continue
                    val domains = ProxyConstants.wsDomains(dc, isMedia)
                    val key = Key(dc, isMedia, config.forceTestDc)
                    scheduleRefillLocked(key, targetIp, domains)
                }
                count++
            }
        }
        if (count > 0 && config.poolSize > 0) {
            ProxyLogger.info("WS pool warmup started for $count DC(s)", routeBadge = "WS Pool", essential = true)
        }
    }

    suspend fun resetAndWarmup() {
        close()
        if (scope.isActive) {
            warmup()
        }
    }

    /**
     * Discards potentially NAT-dropped idle sockets on wakeup.
     * Preserves backoff for routes that repeatedly failed on the current ISP (e.g. blocked 149.154.167.220:443)
     * so waking up doesn't hammer dead ports; only network switch clears those backoffs.
     */
    suspend fun flushIdleOnWakeup() {
        val stale = ArrayList<RawWebSocket>()
        var shouldWarm = false
        mutex.withLock {
            for (bucket in idle.values) {
                for (e in bucket) stale.add(e.ws)
                bucket.clear()
            }
            val distinctDcs = config.dcRedirects.keys.map { kotlin.math.abs(it) }.distinct()
            for (dc in distinctDcs) {
                for (isMedia in booleanArrayOf(false, true)) {
                    val key = Key(dc, isMedia, config.forceTestDc)
                    if ((refillFailures[key] ?: 0) == 0) {
                        shouldWarm = true
                    }
                }
            }
        }
        stale.forEach { ws -> scope.launch(ProxyDispatchers.network) { ws.closeNow() } }
        if (shouldWarm && scope.isActive) {
            warmup()
        }
    }

    /**
     * Suspends all background rotation/refill timers and closes idle sockets during screen-off sleep
     * while preserving ISP failure backoffs for blocked direct routes.
     */
    suspend fun suspendForSleep() {
        val jobs: List<Job>
        val sockets = ArrayList<RawWebSocket>()
        mutex.withLock {
            jobs = refilling.values + rotating.values
            for (bucket in idle.values) {
                for (e in bucket) sockets.add(e.ws)
                bucket.clear()
            }
            refilling.clear()
            rotating.clear()
        }
        jobs.forEach { it.cancel() }
        sockets.forEach { ws -> scope.launch(ProxyDispatchers.network) { ws.closeNow() } }
    }

    suspend fun close() {
        val jobs: List<Job>
        val sockets = ArrayList<RawWebSocket>()
        mutex.withLock {
            jobs = refilling.values + rotating.values
            for (bucket in idle.values) {
                for (e in bucket) sockets.add(e.ws)
            }
            idle.clear()
            refilling.clear()
            rotating.clear()
            refillFailures.clear()
            refillAfterMs.clear()
            tryFrontingFirst.set(false)
            quarantinedUntilMs = 0L
            stallCount = 0
            stallWindowStartMs = 0L
        }
        jobs.forEach { it.cancel() }
        sockets.forEach { it.closeNow() }
    }

    private fun isStale(entry: Entry, nowMs: Long): Boolean {
        return (nowMs - entry.createdMs) >= WS_POOL_MAX_AGE_MS || !entry.ws.isHealthyForPool()
    }

    private fun scheduleRefillLocked(key: Key, targetIp: String, domains: List<String>) {
        if (config.poolSize <= 0 || !scope.isActive || isIdleProvider() || isQuarantined()) return
        scheduleRotationLocked(key, targetIp, domains)
        val now = monotonicMs()
        if (refilling[key]?.isActive == true || now < (refillAfterMs[key] ?: 0L)) {
            return
        }
        val job = scope.launch(ProxyDispatchers.network) {
            runRefill(key, targetIp, domains)
        }
        refilling[key] = job
    }

    private fun scheduleRotationLocked(key: Key, targetIp: String, domains: List<String>) {
        if (rotating[key]?.isActive == true || !scope.isActive) return
        val job = scope.launch(ProxyDispatchers.network) {
            runRotate(key, targetIp, domains)
        }
        rotating[key] = job
    }

    private suspend fun runRefill(key: Key, targetIp: String, domains: List<String>) {
        val currentJob = kotlin.coroutines.coroutineContext[Job]
        try {
            val (currentSize, needed) = mutex.withLock {
                val bucket = idle.getOrPut(key) { ArrayDeque() }
                bucket.size to (config.poolSize - bucket.size)
            }
            if (needed <= 0) return

            val path = if (key.isTestDc) ProxyConstants.WS_PATH_TEST else ProxyConstants.WS_PATH
            val connectedList = if (needed > 1 && currentSize == 0) {
                val probe = connectOne(targetIp, domains, path, key.badge())
                if (probe == null) {
                    emptyList()
                } else {
                    val rest = coroutineScope {
                        (0 until (needed - 1)).map {
                            async(ProxyDispatchers.network) { connectOne(targetIp, domains, path, key.badge()) }
                        }.awaitAll().filterNotNull()
                    }
                    listOf(probe) + rest
                }
            } else {
                coroutineScope {
                    (0 until needed).map {
                        async(ProxyDispatchers.network) { connectOne(targetIp, domains, path, key.badge()) }
                    }.awaitAll().filterNotNull()
                }
            }
            val unused = ArrayList<RawWebSocket>()
            mutex.withLock {
                if (refilling[key] !== currentJob) {
                    unused.addAll(connectedList)
                    return@withLock
                }
                val bucket = idle.getOrPut(key) { ArrayDeque() }
                val now = monotonicMs()
                var added = 0
                for (ws in connectedList) {
                    if (bucket.size < config.poolSize) {
                        bucket.addLast(Entry(ws, now))
                        added++
                    } else {
                        unused.add(ws)
                    }
                }
                if (added > 0) {
                    refillFailures.remove(key)
                    refillAfterMs.remove(key)
                    ProxyLogger.debug(
                        "WS pool refilled ${key.badge()}: ${bucket.size} ready",
                        dcBadge = key.badge(),
                        routeBadge = "WS Pool"
                    )
                } else {
                    val failures = (refillFailures[key] ?: 0) + 1
                    refillFailures[key] = failures
                    val baseBackoff = if (CfWebSocket.isCfTlsBlocked()) 8_000L else REFILL_BACKOFF_INITIAL_MS
                    val delayMs = min(
                        (baseBackoff * 2.0.pow(min(failures - 1, 12))).toLong(),
                        REFILL_BACKOFF_MAX_MS
                    )
                    refillAfterMs[key] = now + delayMs
                    ProxyLogger.info(
                        "WS pool refill failed for ${key.badge()}, retry in ${delayMs / 1000}s",
                        dcBadge = key.badge(),
                        routeBadge = "WS Pool"
                    )
                }
            }
            unused.forEach { runCatching { it.close() } }
        } finally {
            mutex.withLock {
                if (refilling[key] === currentJob) {
                    refilling.remove(key)
                }
            }
        }
    }

    private suspend fun runRotate(key: Key, targetIp: String, domains: List<String>) {
        val currentJob = kotlin.coroutines.coroutineContext[Job]
        try {
            while (scope.isActive && config.poolSize > 0) {
                val expired = ArrayList<RawWebSocket>()
                var sleepMs: Long
                mutex.withLock {
                    val bucket = idle.getOrPut(key) { ArrayDeque() }
                    val now = monotonicMs()
                    val kept = ArrayDeque<Entry>(bucket.size)
                    while (bucket.isNotEmpty()) {
                        val e = bucket.removeFirst()
                        if (isStale(e, now)) {
                            expired.add(e.ws)
                        } else {
                            kept.addLast(e)
                        }
                    }
                    idle[key] = kept
                    if (expired.isNotEmpty()) {
                        ProxyLogger.debug(
                            "WS pool rotated ${key.badge()}: ${expired.size} stale, ${kept.size} ready",
                            dcBadge = key.badge(),
                            routeBadge = "WS Pool"
                        )
                    }
                    val proxyIdle = isIdleProvider()
                    if (!proxyIdle && kept.size < config.poolSize) {
                        scheduleRefillLocked(key, targetIp, domains)
                    }
                    if (proxyIdle) {
                        if (kept.isEmpty()) {
                            expired.forEach { ws -> scope.launch(ProxyDispatchers.network) { ws.closeNow() } }
                            return
                        }
                        val nextExp = kept.minOf { it.createdMs + WS_POOL_MAX_AGE_MS }
                        sleepMs = (nextExp - monotonicMs()).coerceAtLeast(1_000L)
                    } else {
                        var wakeAt = now + WS_POOL_CHECK_INTERVAL_MS
                        if (kept.isNotEmpty()) {
                            wakeAt = minOf(wakeAt, kept.minOf { it.createdMs + WS_POOL_MAX_AGE_MS })
                        }
                        val retryAt = refillAfterMs[key] ?: 0L
                        if (refilling[key]?.isActive != true && retryAt > now) {
                            wakeAt = minOf(wakeAt, retryAt)
                        }
                        sleepMs = (wakeAt - monotonicMs()).coerceAtLeast(1_000L)
                    }
                }
                expired.forEach { scope.launch(ProxyDispatchers.network) { runCatching { it.close() } } }
                delay(sleepMs)
            }
        } finally {
            mutex.withLock {
                if (rotating[key] === currentJob) {
                    rotating.remove(key)
                }
            }
        }
    }

    private suspend fun connectOne(
        targetIp: String,
        domains: List<String>,
        path: String,
        dcBadge: String
    ): RawWebSocket? {
        for (domain in domains) {
            val modes = if (tryFrontingFirst.get()) booleanArrayOf(true, false) else booleanArrayOf(false, true)
            for (fronted in modes) {
                try {
                    val ws = RawWebSocket.connect(
                        host = targetIp,
                        domain = domain,
                        timeoutMs = if (fronted) 3_500L else 4_000L,
                        path = path,
                        sni = if (fronted) ProxyConstants.FRONTING_SNI else null,
                        secure = true,
                        bufferSize = config.bufferSize
                    )
                    tryFrontingFirst.set(fronted)
                    if (fronted) {
                        stats.connectionsFronting.incrementAndGet()
                    }
                    ProxyLogger.debug(
                        "WS pool connected $domain$path via $targetIp (fronting=$fronted)",
                        dcBadge = dcBadge,
                        routeBadge = "WS Pool"
                    )
                    return ws
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    stats.wsErrors.incrementAndGet()
                    ProxyLogger.debug(
                        "WS pool connect $domain$path via $targetIp (fronting=$fronted): ${e.message}",
                        dcBadge = dcBadge,
                        routeBadge = "WS Pool"
                    )
                }
            }
        }
        return null
    }
}

class CfWorkerPool(
    private val scope: CoroutineScope,
    private val config: ProxyConfig,
    private val stats: ProxyStats,
    private val isIdleProvider: () -> Boolean = { false }
) {
    companion object {
        private const val WS_POOL_MAX_AGE_MS = 35_000L
        private const val WS_POOL_CHECK_INTERVAL_MS = 15_000L
        private const val WS_POOL_IDLE_CHECK_MS = 30_000L
        private const val PER_DC_LIMIT = 1
        private const val REFILL_BACKOFF_INITIAL_MS = 2_000L
        private const val REFILL_BACKOFF_MAX_MS = 15 * 60_000L
        private const val FAILURE_COOLDOWN_MS = 60_000L
    }

    private data class Entry(val ws: RawWebSocket, val createdMs: Long, val workerDomain: String)

    private val mutex = Mutex()
    private val idle = HashMap<Int, ArrayDeque<Entry>>()
    private val refilling = HashMap<Int, Job>()
    private val rotating = HashMap<Int, Job>()
    private val refillFailures = HashMap<Int, Int>()
    private val refillAfterMs = HashMap<Int, Long>()
    private val exhaustedUntilMs = ConcurrentHashMap<String, Long>()
    private val trySecureFirst = AtomicBoolean(true)

    suspend fun get(dc: Int, fallbackDst: String, workerDomains: List<String>): Pair<RawWebSocket, String>? {
        if (config.poolSize <= 0 || workerDomains.isEmpty()) return null
        val now = monotonicMs()
        var hit: Pair<RawWebSocket, String>? = null
        val stale = ArrayList<RawWebSocket>()

        mutex.withLock {
            val bucket = idle.getOrPut(dc) { ArrayDeque() }
            while (bucket.isNotEmpty()) {
                val e = bucket.removeFirst()
                if ((now - e.createdMs) >= WS_POOL_MAX_AGE_MS || e.ws.isClosed) {
                    stale.add(e.ws)
                    continue
                }
                hit = e.ws to e.workerDomain
                stats.cfPoolHits.incrementAndGet()
                ProxyLogger.debug(
                    "CF worker pool hit DC$dc via ${e.workerDomain}",
                    dcBadge = "DC$dc",
                    routeBadge = "Worker"
                )
                break
            }
            if (hit == null) {
                stats.cfPoolMisses.incrementAndGet()
            }
            scheduleRefillLocked(dc, fallbackDst, workerDomains)
        }

        stale.forEach { scope.launch(ProxyDispatchers.network) { runCatching { it.close() } } }
        return hit
    }

    suspend fun connectOne(
        workerDomains: List<String>,
        fallbackDst: String,
        dc: Int,
        timeoutMs: Long = 8_000L
    ): Pair<RawWebSocket, String>? {
        val dstEnc = URLEncoder.encode(fallbackDst, "UTF-8")
        val path = "/apiws?dst=$dstEnc&dc=$dc"
        val firstSecure = trySecureFirst.get()
        val modes = if (config.disableSecure) booleanArrayOf(false) else booleanArrayOf(firstSecure, !firstSecure)

        for (workerDomain in availableDomains(workerDomains)) {
            for ((idx, secure) in modes.withIndex()) {
                try {
                    val ws = RawWebSocket.connect(
                        host = workerDomain,
                        domain = workerDomain,
                        timeoutMs = timeoutMs,
                        path = path,
                        secure = secure,
                        bufferSize = config.bufferSize
                    )
                    trySecureFirst.set(secure)
                    return ws to workerDomain
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    ProxyLogger.debug(
                        "CF worker connect DC$dc via $workerDomain failed (tls=$secure): ${e.message}",
                        dcBadge = "DC$dc",
                        routeBadge = "Worker"
                    )
                    val isTimeout = e is SocketTimeoutException || e is TimeoutCancellationException
                    if (idx < modes.lastIndex && isTimeout) {
                        continue
                    }
                    reportFailure(workerDomain, e)
                    break
                }
            }
        }
        return null
    }

    fun availableDomains(workerDomains: List<String>): List<String> {
        val now = monotonicMs()
        val list = ArrayList<String>()
        val seen = HashSet<String>()
        for (domain in workerDomains) {
            if (!seen.add(domain)) continue
            val until = exhaustedUntilMs[domain] ?: 0L
            if (until > now) continue
            if (until != 0L) exhaustedUntilMs.remove(domain, until)
            list.add(domain)
        }
        list.shuffle()
        return list
    }

    fun reportFailure(workerDomain: String, exc: Exception) {
        val now = monotonicMs()
        if ((exhaustedUntilMs[workerDomain] ?: 0L) > now) return

        val (untilMs, reason) = when (exc) {
            is WsHandshakeError -> when {
                exc.statusCode == 429 -> {
                    val epochSec = System.currentTimeMillis() / 1000L
                    val secToMidnightUtc = (86400L - (epochSec % 86400L)).coerceAtLeast(60L)
                    (now + secToMidnightUtc * 1000L) to "daily request limit"
                }
                exc.statusCode >= 500 -> (now + FAILURE_COOLDOWN_MS) to "HTTP ${exc.statusCode}"
                else -> return
            }
            is IOException, is TimeoutCancellationException -> (now + FAILURE_COOLDOWN_MS) to (exc.message ?: exc.javaClass.simpleName)
            else -> return
        }

        exhaustedUntilMs[workerDomain] = untilMs
        val secs = ((untilMs - now) / 1000L).coerceAtLeast(1L)
        ProxyLogger.warn("CF worker $workerDomain disabled for ${secs}s: $reason", routeBadge = "Worker")
    }

    suspend fun warmup() {
        val workerDomains = config.cfProxyWorkerDomains
        if (config.poolSize <= 0 || workerDomains.isEmpty()) return
        val fallbacks = ProxyConstants.DC_DEFAULT_IPS.filterKeys { dc -> !config.dcRedirects.containsKey(dc) }
        if (fallbacks.isEmpty()) return

        mutex.withLock {
            for ((dc, dst) in fallbacks) {
                scheduleRefillLocked(dc, dst, workerDomains)
            }
        }
        ProxyLogger.info("CF worker pool warmup started for ${fallbacks.size} DC(s)", routeBadge = "Worker")
    }

    suspend fun resetAndWarmup() {
        close()
        if (scope.isActive) {
            warmup()
        }
    }

    /**
     * Discards potentially NAT-dropped idle sockets on wakeup.
     * Preserves backoff for routes that repeatedly failed on the current ISP (e.g. blocked 149.154.167.220:443)
     * so waking up doesn't hammer dead ports; only network switch clears those backoffs.
     */
    suspend fun flushIdleOnWakeup() {
        val stale = ArrayList<RawWebSocket>()
        var shouldWarm = false
        mutex.withLock {
            for (bucket in idle.values) {
                for (e in bucket) stale.add(e.ws)
                bucket.clear()
            }
            val fallbacks = ProxyConstants.DC_DEFAULT_IPS.keys.filter { dc -> !config.dcRedirects.containsKey(dc) }
            shouldWarm = fallbacks.any { dc -> (refillFailures[dc] ?: 0) == 0 }
        }
        stale.forEach { ws -> scope.launch(ProxyDispatchers.network) { ws.closeNow() } }
        if (shouldWarm && scope.isActive) {
            warmup()
        }
    }

    /**
     * Suspends all background rotation/refill timers and closes idle sockets during screen-off sleep
     * while preserving ISP failure backoffs for blocked direct routes.
     */
    suspend fun suspendForSleep() {
        val jobs: List<Job>
        val sockets = ArrayList<RawWebSocket>()
        mutex.withLock {
            jobs = refilling.values + rotating.values
            for (bucket in idle.values) {
                for (e in bucket) sockets.add(e.ws)
                bucket.clear()
            }
            refilling.clear()
            rotating.clear()
        }
        jobs.forEach { it.cancel() }
        sockets.forEach { ws -> scope.launch(ProxyDispatchers.network) { ws.closeNow() } }
    }

    suspend fun close() {
        val jobs: List<Job>
        val sockets = ArrayList<RawWebSocket>()
        mutex.withLock {
            jobs = refilling.values + rotating.values
            for (b in idle.values) {
                for (e in b) sockets.add(e.ws)
            }
            idle.clear()
            refilling.clear()
            rotating.clear()
            refillFailures.clear()
            refillAfterMs.clear()
            exhaustedUntilMs.clear()
            trySecureFirst.set(true)
        }
        jobs.forEach { it.cancel() }
        sockets.forEach { it.closeNow() }
    }

    private fun deferIfAllPausedLocked(dc: Int, workerDomains: List<String>, now: Long): Boolean {
        val firstAvailable = workerDomains.minOfOrNull { exhaustedUntilMs[it] ?: now } ?: now
        if (firstAvailable <= now) return false
        refillAfterMs[dc] = firstAvailable
        return true
    }

    private fun scheduleRefillLocked(dc: Int, fallbackDst: String, workerDomains: List<String>) {
        if (config.poolSize <= 0 || workerDomains.isEmpty() || !scope.isActive || isIdleProvider()) return
        scheduleRotationLocked(dc, fallbackDst, workerDomains)
        val now = monotonicMs()
        if (refilling[dc]?.isActive == true ||
            deferIfAllPausedLocked(dc, workerDomains, now) ||
            now < (refillAfterMs[dc] ?: 0L)
        ) {
            return
        }
        val copy = workerDomains.toList()
        refilling[dc] = scope.launch(ProxyDispatchers.network) {
            runRefill(dc, fallbackDst, copy)
        }
    }

    private fun scheduleRotationLocked(dc: Int, fallbackDst: String, workerDomains: List<String>) {
        if (rotating[dc]?.isActive == true || !scope.isActive) return
        val copy = workerDomains.toList()
        rotating[dc] = scope.launch(ProxyDispatchers.network) {
            runRotate(dc, fallbackDst, copy)
        }
    }

    private suspend fun runRefill(dc: Int, fallbackDst: String, workerDomains: List<String>) {
        val currentJob = kotlin.coroutines.coroutineContext[Job]
        try {
            val targetSize = min(config.poolSize, PER_DC_LIMIT)
            val needed = mutex.withLock {
                targetSize - idle.getOrPut(dc) { ArrayDeque() }.size
            }
            if (needed <= 0) return

            var connected = 0
            for (i in 0 until needed) {
                val res = connectOne(workerDomains, fallbackDst, dc) ?: break
                var keep = true
                mutex.withLock {
                    if (refilling[dc] !== currentJob) {
                        keep = false
                    } else {
                        idle.getOrPut(dc) { ArrayDeque() }
                            .addLast(Entry(res.first, monotonicMs(), res.second))
                        connected++
                    }
                }
                if (!keep) {
                    runCatching { res.first.close() }
                    return
                }
            }

            mutex.withLock {
                if (connected > 0) {
                    refillFailures.remove(dc)
                    refillAfterMs.remove(dc)
                } else {
                    val now = monotonicMs()
                    if (!deferIfAllPausedLocked(dc, workerDomains, now)) {
                        val failures = (refillFailures[dc] ?: 0) + 1
                        refillFailures[dc] = failures
                        val delayMs = min(
                            (REFILL_BACKOFF_INITIAL_MS * 2.0.pow(min(failures - 1, 12))).toLong(),
                            REFILL_BACKOFF_MAX_MS
                        )
                        refillAfterMs[dc] = now + delayMs
                        ProxyLogger.info(
                            "CF worker pool refill failed for DC$dc, retry in ${delayMs / 1000}s",
                            dcBadge = "DC$dc",
                            routeBadge = "Worker"
                        )
                    }
                }
            }
        } finally {
            mutex.withLock {
                if (refilling[dc] === currentJob) {
                    refilling.remove(dc)
                }
            }
        }
    }

    private suspend fun runRotate(dc: Int, fallbackDst: String, workerDomains: List<String>) {
        val currentJob = kotlin.coroutines.coroutineContext[Job]
        try {
            while (scope.isActive && config.poolSize > 0) {
                val expired = ArrayList<RawWebSocket>()
                var sleepMs: Long
                mutex.withLock {
                    val bucket = idle.getOrPut(dc) { ArrayDeque() }
                    val now = monotonicMs()
                    val kept = ArrayDeque<Entry>(bucket.size)
                    while (bucket.isNotEmpty()) {
                        val e = bucket.removeFirst()
                        if ((now - e.createdMs) >= WS_POOL_MAX_AGE_MS || e.ws.isClosed) {
                            expired.add(e.ws)
                        } else {
                            kept.addLast(e)
                        }
                    }
                    idle[dc] = kept
                    val proxyIdle = isIdleProvider()
                    if (!proxyIdle && kept.size < min(config.poolSize, PER_DC_LIMIT)) {
                        scheduleRefillLocked(dc, fallbackDst, workerDomains)
                    }
                    if (proxyIdle) {
                        if (kept.isEmpty()) {
                            expired.forEach { ws -> scope.launch(ProxyDispatchers.network) { ws.closeNow() } }
                            return
                        }
                        val nextExp = kept.minOf { it.createdMs + WS_POOL_MAX_AGE_MS }
                        sleepMs = (nextExp - monotonicMs()).coerceAtLeast(1_000L)
                    } else {
                        var wakeAt = now + WS_POOL_CHECK_INTERVAL_MS
                        if (kept.isNotEmpty()) {
                            wakeAt = minOf(wakeAt, kept.minOf { it.createdMs + WS_POOL_MAX_AGE_MS })
                        }
                        val retryAt = refillAfterMs[dc] ?: 0L
                        if (refilling[dc]?.isActive != true && retryAt > now) {
                            wakeAt = minOf(wakeAt, retryAt)
                        }
                        sleepMs = (wakeAt - monotonicMs()).coerceAtLeast(1_000L)
                    }
                }
                expired.forEach { scope.launch(ProxyDispatchers.network) { runCatching { it.close() } } }
                delay(sleepMs)
            }
        } finally {
            mutex.withLock {
                if (rotating[dc] === currentJob) {
                    rotating.remove(dc)
                }
            }
        }
    }
}

/**
 * Pre-warmed Cloudflare WebSocket pool for restricted ISPs where direct WS (149.154.167.220)
 * and TLS 443 are blocked: keeps 2 ready CF WS tunnels (auto 443 / 80) per active DC so new
 * Telegram chat & media connections connect in ~0 ms instead of waiting for DNS + TCP + Upgrade.
 */
class CfWsPool(
    private val scope: CoroutineScope,
    private val config: ProxyConfig,
    private val balancer: CfBalancer,
    private val stats: ProxyStats,
    private val tlsSplitProvider: () -> TlsSplitMode = {
        if (config.tlsSplitMode.isSplitting) config.tlsSplitMode else TlsSplitMode.OFF
    },
    private val isIdleProvider: () -> Boolean = { false }
) {
    companion object {
        // Keep pooled CF WS sockets fresh (<= 14s) because Cloudflare/Telegram WS backends
        // drop idle pre-init sockets after ~15-20s with an immediate OP_CLOSE on first data frame.
        private const val CF_WS_POOL_MAX_AGE_MS = 14_000L
        private const val CF_WS_CHECK_INTERVAL_MS = 7_000L
        private const val CF_WS_IDLE_CHECK_MS = 30_000L
        private const val CF_WS_PER_DC_TARGET = 4
        private const val REFILL_BACKOFF_INITIAL_MS = 2_000L
        private const val REFILL_BACKOFF_MAX_MS = 10 * 60_000L
    }

    private data class Entry(val ws: RawWebSocket, val domain: String, val createdMs: Long)

    private val mutex = Mutex()
    private val idle = HashMap<Int, ArrayDeque<Entry>>()
    private val refilling = HashMap<Int, Job>()
    private val rotating = HashMap<Int, Job>()
    private val refillFailures = HashMap<Int, Int>()
    private val refillAfterMs = HashMap<Int, Long>()

    private fun targetForDc(dc: Int): Int {
        val cap = if (dc == 2 || dc == 4) {
            CF_WS_PER_DC_TARGET
        } else {
            1
        }
        return min(config.poolSize, cap)
    }

    suspend fun evictDomain(dc: Int, badDomain: String) {
        val evicted = ArrayList<RawWebSocket>()
        mutex.withLock {
            val bucket = idle[dc] ?: return
            val kept = ArrayDeque<Entry>(bucket.size)
            while (bucket.isNotEmpty()) {
                val entry = bucket.removeFirst()
                if (entry.domain == badDomain) {
                    evicted.add(entry.ws)
                } else {
                    kept.addLast(entry)
                }
            }
            idle[dc] = kept
            if (evicted.isNotEmpty()) {
                scheduleRefillLocked(dc)
            }
        }
        evicted.forEach { ws -> scope.launch(ProxyDispatchers.network) { ws.closeNow() } }
    }

    suspend fun get(dc: Int): Pair<RawWebSocket, String>? {
        if (!config.fallbackCfProxy || config.poolSize <= 0) return null
        val now = monotonicMs()
        var hit: Pair<RawWebSocket, String>? = null
        val stale = ArrayList<RawWebSocket>()

        mutex.withLock {
            val bucket = idle.getOrPut(dc) { ArrayDeque() }
            while (bucket.isNotEmpty()) {
                val entry = bucket.removeFirst()
                if ((now - entry.createdMs) >= CF_WS_POOL_MAX_AGE_MS || !entry.ws.isHealthyForPool()) {
                    stale.add(entry.ws)
                    continue
                }
                hit = entry.ws to entry.domain
                stats.cfPoolHits.incrementAndGet()
                break
            }
            if (hit == null) {
                stats.cfPoolMisses.incrementAndGet()
            }
            scheduleRefillLocked(dc)
        }

        stale.forEach { scope.launch(ProxyDispatchers.network) { runCatching { it.close() } } }
        return hit
    }

    fun warmDc(dc: Int) {
        if (!config.fallbackCfProxy || config.poolSize <= 0 || !scope.isActive) return
        scope.launch(ProxyDispatchers.network) {
            mutex.withLock { scheduleRefillLocked(dc) }
        }
    }

    suspend fun warmup(dcs: IntArray = intArrayOf(2, 4)) {
        if (!config.fallbackCfProxy || config.poolSize <= 0 || !scope.isActive) return
        if (CfWebSocket.isCfInGlobalCooldown()) return
        mutex.withLock {
            for (dc in dcs) {
                scheduleRefillLocked(dc)
            }
        }
        val portLabel = if (!config.disableSecure && CfWebSocket.cfPrefersTls()) "443" else "80"
        ProxyLogger.debug("CF WS pool warmup started (port $portLabel) for DC ${dcs.joinToString(",")}", routeBadge = "CF WS")
    }

    suspend fun reset() {
        close()
    }

    suspend fun flushIdleOnWakeup() {
        val stale = ArrayList<RawWebSocket>()
        mutex.withLock {
            for (b in idle.values) {
                for (e in b) stale.add(e.ws)
                b.clear()
            }
            refillFailures.clear()
            refillAfterMs.clear()
        }
        stale.forEach { ws -> scope.launch(ProxyDispatchers.network) { ws.closeNow() } }
        if (!CfWebSocket.isCfInGlobalCooldown()) {
            warmup(intArrayOf(2, 4))
        }
    }

    /**
     * Suspends all background rotation/refill timers and closes idle sockets during screen-off sleep
     * while preserving ISP failure backoffs for blocked direct routes.
     */
    suspend fun suspendForSleep() {
        val jobs: List<Job>
        val sockets = ArrayList<RawWebSocket>()
        mutex.withLock {
            jobs = refilling.values + rotating.values
            for (bucket in idle.values) {
                for (e in bucket) sockets.add(e.ws)
                bucket.clear()
            }
            refilling.clear()
            rotating.clear()
        }
        jobs.forEach { it.cancel() }
        sockets.forEach { ws -> scope.launch(ProxyDispatchers.network) { ws.closeNow() } }
    }

    suspend fun close() {
        val jobs: List<Job>
        val sockets = ArrayList<RawWebSocket>()
        mutex.withLock {
            jobs = refilling.values + rotating.values
            for (b in idle.values) {
                for (e in b) sockets.add(e.ws)
            }
            idle.clear()
            refilling.clear()
            rotating.clear()
            refillFailures.clear()
            refillAfterMs.clear()
        }
        jobs.forEach { it.cancel() }
        sockets.forEach { it.closeNow() }
    }

    private fun scheduleRefillLocked(dc: Int) {
        if (!config.fallbackCfProxy || config.poolSize <= 0 || !scope.isActive || isIdleProvider()) return
        if (CfWebSocket.isCfInGlobalCooldown()) return
        scheduleRotationLocked(dc)
        val now = monotonicMs()
        val target = targetForDc(dc)
        val currentSize = idle[dc]?.size ?: 0
        if (currentSize >= target) return
        if (refilling[dc]?.isActive == true || now < (refillAfterMs[dc] ?: 0L)) return

        refilling[dc] = scope.launch(ProxyDispatchers.network) {
            runRefill(dc, target)
        }
    }

    private fun scheduleRotationLocked(dc: Int) {
        if (!config.fallbackCfProxy || config.poolSize <= 0 || !scope.isActive) return
        if (rotating[dc]?.isActive == true) return
        rotating[dc] = scope.launch(ProxyDispatchers.network) {
            runRotate(dc)
        }
    }

    private suspend fun runRotate(dc: Int) {
        val currentJob = kotlin.coroutines.coroutineContext[Job]
        try {
            while (scope.isActive && config.fallbackCfProxy && config.poolSize > 0) {
                val expired = ArrayList<RawWebSocket>()
                var sleepMs: Long
                mutex.withLock {
                    val bucket = idle.getOrPut(dc) { ArrayDeque() }
                    val now = monotonicMs()
                    val kept = ArrayDeque<Entry>(bucket.size)
                    while (bucket.isNotEmpty()) {
                        val e = bucket.removeFirst()
                        if ((now - e.createdMs) >= CF_WS_POOL_MAX_AGE_MS || !e.ws.isHealthyForPool()) {
                            expired.add(e.ws)
                        } else {
                            kept.addLast(e)
                        }
                    }
                    idle[dc] = kept
                    val proxyIdle = isIdleProvider()
                    if (!proxyIdle && kept.size < targetForDc(dc)) {
                        scheduleRefillLocked(dc)
                    }
                    if (proxyIdle) {
                        if (kept.isEmpty()) {
                            expired.forEach { ws -> scope.launch(ProxyDispatchers.network) { ws.closeNow() } }
                            return
                        }
                        val nextExp = kept.minOf { it.createdMs + CF_WS_POOL_MAX_AGE_MS }
                        sleepMs = (nextExp - monotonicMs()).coerceAtLeast(1_000L)
                    } else {
                        var wakeAt = now + CF_WS_CHECK_INTERVAL_MS
                        if (kept.isNotEmpty()) {
                            wakeAt = minOf(wakeAt, kept.minOf { it.createdMs + CF_WS_POOL_MAX_AGE_MS })
                        }
                        val retryAt = refillAfterMs[dc] ?: 0L
                        if (refilling[dc]?.isActive != true && retryAt > now) {
                            wakeAt = minOf(wakeAt, retryAt)
                        }
                        sleepMs = (wakeAt - monotonicMs()).coerceAtLeast(1_000L)
                    }
                }
                expired.forEach { ws -> scope.launch(ProxyDispatchers.network) { ws.closeNow() } }
                delay(sleepMs)
            }
        } finally {
            mutex.withLock {
                if (rotating[dc] === currentJob) {
                    rotating.remove(dc)
                }
            }
        }
    }

    private suspend fun runRefill(dc: Int, target: Int) {
        val currentJob = kotlin.coroutines.coroutineContext[Job]
        try {
            val (currentSize, needed) = mutex.withLock {
                val bucket = idle.getOrPut(dc) { ArrayDeque() }
                bucket.size to (target - bucket.size)
            }
            if (needed <= 0) return

            val secure = !config.disableSecure
            val candidates = balancer.getDomainsForDc(dc).map { base -> base to "kws$dc.$base" }
            if (candidates.isEmpty()) return

            // Polite background pool refill: cap simultaneous warm connects to 2 and use single-domain
            // waveSize=1 per slot so background warmup never triggers a 24-socket mobile SYN storm.
            val batchCount = minOf(needed, 2)
            suspend fun connectSlot(slotIdx: Int): Pair<RawWebSocket, String>? {
                val rotated = if (candidates.size > 1 && slotIdx > 0) {
                    val shift = slotIdx % minOf(candidates.size, 3)
                    candidates.drop(shift) + candidates.take(shift)
                } else {
                    candidates
                }
                return CfWebSocket.connectCfDomains(
                    candidates = rotated,
                    label = "cf-pool",
                    dcBadge = "DC$dc",
                    secure = secure,
                    path = ProxyConstants.WS_PATH,
                    timeoutMs = 5_000L,
                    bufferSize = config.bufferSize,
                    tlsSplitMode = tlsSplitProvider(),
                    waveSize = 1
                )
            }

            val connected = if (currentSize == 0 && batchCount > 1) {
                val probe = connectSlot(0)
                if (probe == null) {
                    emptyList()
                } else {
                    val rest = coroutineScope {
                        (1 until batchCount).map { slotIdx ->
                            async(ProxyDispatchers.network) { connectSlot(slotIdx) }
                        }.awaitAll().filterNotNull()
                    }
                    listOf(probe) + rest
                }
            } else {
                coroutineScope {
                    (0 until batchCount).map { slotIdx ->
                        async(ProxyDispatchers.network) { connectSlot(slotIdx) }
                    }.awaitAll().filterNotNull()
                }
            }

            val unused = ArrayList<RawWebSocket>()
            mutex.withLock {
                if (refilling[dc] !== currentJob) {
                    connected.forEach { unused.add(it.first) }
                    return@withLock
                }
                val bucket = idle.getOrPut(dc) { ArrayDeque() }
                val now = monotonicMs()
                var added = 0
                for ((ws, domain) in connected) {
                    if (bucket.size < target) {
                        bucket.addLast(Entry(ws, domain, now))
                        added++
                    } else {
                        unused.add(ws)
                    }
                }
                if (added > 0) {
                    refillFailures.remove(dc)
                    refillAfterMs.remove(dc)
                    ProxyLogger.debug("CF WS pool refilled DC$dc: ${bucket.size} ready", dcBadge = "DC$dc", routeBadge = "CF WS")
                } else {
                    val failures = (refillFailures[dc] ?: 0) + 1
                    refillFailures[dc] = failures
                    val delayMs = min(
                        (REFILL_BACKOFF_INITIAL_MS * 2.0.pow(min(failures - 1, 6))).toLong(),
                        REFILL_BACKOFF_MAX_MS
                    )
                    refillAfterMs[dc] = now + delayMs
                }
            }
            unused.forEach { runCatching { it.close() } }
        } finally {
            mutex.withLock {
                if (refilling[dc] === currentJob) {
                    refilling.remove(dc)
                }
            }
        }
    }
}

/**
 * Adaptive direct TCP 443 warm pool: activated only on networks where direct TCP to Telegram DCs
 * is reachable (e.g. when Cloudflare is blocked), keeping 1 fresh TCP socket per active DC
 * with background rotation so fallback connections start in ~0 ms.
 */
class TcpWarmPool(
    private val scope: CoroutineScope,
    private val config: ProxyConfig,
    private val isIdleProvider: () -> Boolean = { false }
) {
    companion object {
        private const val TCP_POOL_MAX_AGE_MS = 55_000L
        private const val TCP_CHECK_INTERVAL_MS = 15_000L
        private const val TCP_IDLE_CHECK_MS = 30_000L
        private const val REFILL_BACKOFF_INITIAL_MS = 3_000L
        private const val REFILL_BACKOFF_MAX_MS = 15 * 60_000L
    }

    private data class Entry(val socket: Socket, val createdMs: Long)

    private val mutex = Mutex()
    private val idle = HashMap<Pair<String, Int>, ArrayDeque<Entry>>()
    private val refilling = HashMap<Pair<String, Int>, Job>()
    private val rotating = HashMap<Pair<String, Int>, Job>()
    private val refillFailures = HashMap<Pair<String, Int>, Int>()
    private val refillAfterMs = HashMap<Pair<String, Int>, Long>()

    suspend fun get(dst: String, port: Int): Socket? {
        if (config.poolSize <= 0) return null
        val key = dst to port
        val now = monotonicMs()
        var hit: Socket? = null
        val stale = ArrayList<Socket>()

        mutex.withLock {
            val bucket = idle.getOrPut(key) { ArrayDeque() }
            while (bucket.isNotEmpty()) {
                val e = bucket.removeFirst()
                if ((now - e.createdMs) >= TCP_POOL_MAX_AGE_MS ||
                    e.socket.isClosed || !e.socket.isConnected || e.socket.isInputShutdown || e.socket.isOutputShutdown
                ) {
                    stale.add(e.socket)
                    continue
                }
                hit = e.socket
                break
            }
            if (hit != null) {
                scheduleRefillLocked(key)
            }
        }

        stale.forEach { s -> scope.launch(ProxyDispatchers.network) { runCatching { s.close() } } }
        return hit
    }

    fun warmEndpoint(dst: String, port: Int) {
        if (config.poolSize <= 0 || !scope.isActive) return
        val key = dst to port
        scope.launch(ProxyDispatchers.network) {
            mutex.withLock { scheduleRefillLocked(key) }
        }
    }

    suspend fun warmupDcs(dcs: IntArray = intArrayOf(2, 4)) {
        if (config.poolSize <= 0 || !scope.isActive) return
        mutex.withLock {
            for (dc in dcs) {
                val ip = ProxyConstants.DC_DEFAULT_IPS[dc] ?: continue
                scheduleRefillLocked(ip to 443)
            }
        }
        ProxyLogger.debug("Direct TCP 443 pool warmup started for DC ${dcs.joinToString(",")}", routeBadge = "TCP")
    }

    suspend fun flushIdleOnWakeup() {
        val stale = ArrayList<Socket>()
        val activeKeys: List<Pair<String, Int>>
        mutex.withLock {
            activeKeys = rotating.keys.toList()
            for (b in idle.values) {
                for (e in b) stale.add(e.socket)
                b.clear()
            }
            refillFailures.clear()
            refillAfterMs.clear()
            for (k in activeKeys) {
                scheduleRefillLocked(k)
            }
        }
        stale.forEach { s -> scope.launch(ProxyDispatchers.network) { runCatching { s.close() } } }
    }

    /**
     * Suspends all background rotation/refill timers and closes idle sockets during screen-off sleep
     * while preserving ISP failure backoffs for blocked direct routes.
     */
    suspend fun suspendForSleep() {
        val jobs: List<Job>
        val sockets = ArrayList<Socket>()
        mutex.withLock {
            jobs = refilling.values + rotating.values
            for (bucket in idle.values) {
                for (e in bucket) sockets.add(e.socket)
                bucket.clear()
            }
            refilling.clear()
            rotating.clear()
        }
        jobs.forEach { it.cancel() }
        sockets.forEach { s -> scope.launch(ProxyDispatchers.network) { runCatching { s.close() } } }
    }

    suspend fun close() {
        val jobs: List<Job>
        val sockets = ArrayList<Socket>()
        mutex.withLock {
            jobs = refilling.values + rotating.values
            for (b in idle.values) {
                for (e in b) sockets.add(e.socket)
            }
            idle.clear()
            refilling.clear()
            rotating.clear()
            refillFailures.clear()
            refillAfterMs.clear()
        }
        jobs.forEach { it.cancel() }
        sockets.forEach { runCatching { it.close() } }
    }

    private fun scheduleRefillLocked(key: Pair<String, Int>) {
        if (config.poolSize <= 0 || !scope.isActive || isIdleProvider()) return
        scheduleRotationLocked(key)
        val now = monotonicMs()
        if ((idle[key]?.size ?: 0) >= 1) return
        if (refilling[key]?.isActive == true || now < (refillAfterMs[key] ?: 0L)) return
        refilling[key] = scope.launch(ProxyDispatchers.network) { runRefill(key) }
    }

    private fun scheduleRotationLocked(key: Pair<String, Int>) {
        if (config.poolSize <= 0 || !scope.isActive) return
        if (rotating[key]?.isActive == true) return
        rotating[key] = scope.launch(ProxyDispatchers.network) { runRotate(key) }
    }

    private suspend fun runRefill(key: Pair<String, Int>) {
        val currentJob = kotlin.coroutines.coroutineContext[Job]
        try {
            val (dst, port) = key
            val sock = Socket()
            val connected = try {
                RawWebSocket.configureSocket(sock, config.bufferSize, soTimeoutMs = 4_000)
                sock.connect(InetSocketAddress(dst, port), 4_000)
                sock.soTimeout = 0
                sock
            } catch (e: Exception) {
                runCatching { sock.close() }
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                null
            }

            var discard: Socket? = null
            mutex.withLock {
                if (refilling[key] !== currentJob) {
                    discard = connected
                    return@withLock
                }
                val now = monotonicMs()
                if (connected != null) {
                    val bucket = idle.getOrPut(key) { ArrayDeque() }
                    if (bucket.isEmpty()) {
                        bucket.addLast(Entry(connected, now))
                    } else {
                        discard = connected
                    }
                    refillFailures.remove(key)
                    refillAfterMs.remove(key)
                } else {
                    val failures = (refillFailures[key] ?: 0) + 1
                    refillFailures[key] = failures
                    val delayMs = min(
                        (REFILL_BACKOFF_INITIAL_MS * 2.0.pow(min(failures - 1, 5))).toLong(),
                        REFILL_BACKOFF_MAX_MS
                    )
                    refillAfterMs[key] = now + delayMs
                }
            }
            discard?.let { runCatching { it.close() } }
        } finally {
            mutex.withLock {
                if (refilling[key] === currentJob) {
                    refilling.remove(key)
                }
            }
        }
    }

    private suspend fun runRotate(key: Pair<String, Int>) {
        val currentJob = kotlin.coroutines.coroutineContext[Job]
        try {
            while (scope.isActive && config.poolSize > 0) {
                val expired = ArrayList<Socket>()
                var sleepMs: Long
                mutex.withLock {
                    val bucket = idle.getOrPut(key) { ArrayDeque() }
                    val now = monotonicMs()
                    val kept = ArrayDeque<Entry>(bucket.size)
                    while (bucket.isNotEmpty()) {
                        val e = bucket.removeFirst()
                        if ((now - e.createdMs) >= TCP_POOL_MAX_AGE_MS || e.socket.isClosed) {
                            expired.add(e.socket)
                        } else {
                            kept.addLast(e)
                        }
                    }
                    idle[key] = kept
                    val proxyIdle = isIdleProvider()
                    if (!proxyIdle && kept.isEmpty()) {
                        scheduleRefillLocked(key)
                    }
                    if (proxyIdle) {
                        if (kept.isEmpty()) {
                            expired.forEach { s -> scope.launch(ProxyDispatchers.network) { runCatching { s.close() } } }
                            return
                        }
                        val nextExp = kept.minOf { it.createdMs + TCP_POOL_MAX_AGE_MS }
                        sleepMs = (nextExp - monotonicMs()).coerceAtLeast(1_000L)
                    } else {
                        var wakeAt = now + TCP_CHECK_INTERVAL_MS
                        if (kept.isNotEmpty()) {
                            wakeAt = minOf(wakeAt, kept.minOf { it.createdMs + TCP_POOL_MAX_AGE_MS })
                        }
                        val retryAt = refillAfterMs[key] ?: 0L
                        if (refilling[key]?.isActive != true && retryAt > now) {
                            wakeAt = minOf(wakeAt, retryAt)
                        }
                        sleepMs = (wakeAt - monotonicMs()).coerceAtLeast(1_000L)
                    }
                }
                expired.forEach { s -> scope.launch(ProxyDispatchers.network) { runCatching { s.close() } } }
                delay(sleepMs)
            }
        } finally {
            mutex.withLock {
                if (rotating[key] === currentJob) {
                    rotating.remove(key)
                }
            }
        }
    }
}
