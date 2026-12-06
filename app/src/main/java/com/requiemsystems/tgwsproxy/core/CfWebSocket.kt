package com.requiemsystems.tgwsproxy.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class CfBalancer {
    companion object {
        private const val DC_SWITCH_COOLDOWN_MS = 4_000L
    }

    private var domains: List<String> = emptyList()
    private var rankedOrder: List<String> = emptyList()
    private val dcToDomain = HashMap<Int, String>()
    private val dcLastSwitchMonoMs = HashMap<Int, Long>()

    private fun monoMs(): Long = System.nanoTime() / 1_000_000L

    @Synchronized
    fun allDomains(): List<String> = domains.toList()

    @Synchronized
    fun updateDomainsList(domainsList: List<String>) {
        if (domainsList.isEmpty()) return
        if (domains.groupingBy { it }.eachCount() == domainsList.groupingBy { it }.eachCount()) {
            return
        }
        domains = domainsList.toList()
        rankedOrder = emptyList()
        dcToDomain.clear()
        dcLastSwitchMonoMs.clear()
        for (dcId in intArrayOf(1, 2, 3, 4, 5, 203)) {
            dcToDomain[dcId] = domains.random()
        }
    }

    /**
     * Applies fastest-first RTT ordering discovered by [RouteAutoTuner] so all DCs prefer
     * the lowest-latency Cloudflare domain immediately, keeping remaining domains as ordered backups.
     */
    @Synchronized
    fun applyRankedDomains(fastestFirst: List<String>) {
        val valid = fastestFirst.filter { it in domains }.distinct()
        if (valid.isEmpty()) return
        val rest = domains.filter { it !in valid }
        rankedOrder = valid + rest
        val best = valid.first()
        dcLastSwitchMonoMs.clear()
        for (dcId in intArrayOf(1, 2, 3, 4, 5, 203)) {
            dcToDomain[dcId] = best
        }
    }

    /**
     * Demotes a stalling/failing domain so the next connection switches to the next fastest candidate.
     * Protected by a per-DC cooldown so a burst of parallel media sockets never flaps through all domains.
     */
    @Synchronized
    fun demoteDomain(dcId: Int, badDomain: String, ignoreCooldown: Boolean = false): Boolean {
        if (domains.size <= 1) return false
        val now = monoMs()
        if (!ignoreCooldown) {
            val lastSwitch = dcLastSwitchMonoMs[dcId] ?: 0L
            if (lastSwitch > 0L && (now - lastSwitch) < DC_SWITCH_COOLDOWN_MS) {
                return false
            }
        }
        val currentOrder = if (rankedOrder.isNotEmpty()) rankedOrder else domains
        val next = currentOrder.firstOrNull { it != badDomain } ?: return false
        var changed = false
        if (dcToDomain[dcId] == badDomain) {
            dcToDomain[dcId] = next
            dcLastSwitchMonoMs[dcId] = now
            changed = true
        }
        if (rankedOrder.isNotEmpty() && badDomain in rankedOrder) {
            rankedOrder = rankedOrder.filter { it != badDomain } + badDomain
        }
        return changed
    }

    @Synchronized
    fun updateDomainForDc(dcId: Int, domain: String): Boolean {
        if (dcToDomain[dcId] == domain) return false
        val now = monoMs()
        val lastSwitch = dcLastSwitchMonoMs[dcId] ?: 0L
        if (lastSwitch > 0L && (now - lastSwitch) < DC_SWITCH_COOLDOWN_MS) {
            return false
        }
        dcToDomain[dcId] = domain
        dcLastSwitchMonoMs[dcId] = now
        return true
    }

    @Synchronized
    fun getDomainsForDc(dcId: Int): List<String> {
        if (domains.isEmpty()) return emptyList()
        val current = dcToDomain[dcId]
        val ordered = if (rankedOrder.isNotEmpty()) rankedOrder else domains.shuffled()
        val result = ArrayList<String>(domains.size)
        if (current != null && current in domains) {
            result.add(current)
        }
        for (d in ordered) {
            if (d != current) {
                result.add(d)
            }
        }
        return result
    }
}

class CfDomainManager(
    private val balancer: CfBalancer,
    private val cacheDir: File?
) {
    private var refreshJob: Job? = null

    private val githubClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(DnsResolver)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    fun start(scope: CoroutineScope, userDomains: List<String>) {
        stop()
        if (userDomains.isNotEmpty()) {
            balancer.updateDomainsList(userDomains)
            ProxyLogger.info("CF proxy using ${userDomains.size} custom domain(s)", routeBadge = "CF WS")
            return
        }

        val cached = loadCachedDomains()
        val initial = if (cached.size >= ProxyConstants.CFPROXY_MIN_VALID_DOMAINS) {
            cached
        } else {
            ProxyConstants.CFPROXY_DEFAULT_DOMAINS
        }
        balancer.updateDomainsList(initial)

        refreshJob = scope.launch(Dispatchers.IO) {
            refreshOnce()
            while (isActive) {
                delay(3_600_000L)
                refreshOnce()
            }
        }
    }

    fun stop() {
        refreshJob?.cancel()
        refreshJob = null
    }

    private suspend fun refreshOnce() = withContext(Dispatchers.IO) {
        val fetched = fetchRemoteDomainList()
        val pool = ProxyConstants.normalizeDomainPool(fetched)
        if (pool.size >= ProxyConstants.CFPROXY_MIN_VALID_DOMAINS) {
            balancer.updateDomainsList(pool)
            saveCachedDomains(pool)
            ProxyLogger.info("CF proxy domain pool updated (${pool.size} domains)", routeBadge = "CF WS")
        } else if (fetched.isNotEmpty()) {
            ProxyLogger.warn(
                "Ignoring low-quality CF domain list (total=${fetched.size}, valid=${pool.size}); keeping current pool",
                routeBadge = "CF WS"
            )
        } else {
            ProxyLogger.debug("CF domain refresh unavailable; keeping built-in/cached pool", routeBadge = "CF WS")
        }
    }

    private fun fetchRemoteDomainList(): List<String> {
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        val nonce = (1..7).map { alphabet.random() }.joinToString("")
        val req = Request.Builder()
            .url("${ProxyConstants.CFPROXY_DOMAINS_URL}?$nonce")
            .header("User-Agent", "tg-ws-proxy")
            .build()
        return try {
            githubClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val text = resp.body?.string() ?: return emptyList()
                text.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith('#') }
                    .map { ProxyConstants.decodeCfDomain(it) }
                    .toList()
            }
        } catch (e: Exception) {
            ProxyLogger.debug("Failed to fetch CF proxy domain list: ${e.message}", routeBadge = "CF WS")
            emptyList()
        }
    }

    private fun cacheFile(): File? = cacheDir?.let { File(it, "cfproxy-domains-cache.txt") }

    private fun loadCachedDomains(): List<String> {
        val f = cacheFile() ?: return emptyList()
        if (!f.exists()) return emptyList()
        return runCatching {
            ProxyConstants.normalizeDomainPool(
                f.readLines().map { ProxyConstants.decodeCfDomain(it) }
            )
        }.getOrDefault(emptyList())
    }

    private fun saveCachedDomains(domains: List<String>) {
        val f = cacheFile() ?: return
        runCatching {
            f.parentFile?.mkdirs()
            f.writeText(domains.joinToString("\n"))
        }
    }
}

object CfWebSocket {
    private const val CF_TIMEOUT_COOLDOWN_MS = 30_000L
    private const val CF_GLOBAL_COOLDOWN_MS = 60_000L
    private const val CF_FAILURE_THRESHOLD = 3
    private val CF_CONNECT_TIMEOUTS_MS = longArrayOf(2_000L, 2_000L, 3_000L, 4_000L)

    private val cfTimeoutUntil = ConcurrentHashMap<Pair<String, Boolean>, Long>()
    private val tlsSuccessCount = AtomicInteger(0)
    private val noTlsSuccessCount = AtomicInteger(0)
    private val consecutiveCfFailures = AtomicInteger(0)
    @Volatile
    private var cfGlobalCooldownUntilMs: Long = 0L

    fun resetTimeouts() {
        cfTimeoutUntil.clear()
        tlsSuccessCount.set(0)
        noTlsSuccessCount.set(0)
        consecutiveCfFailures.set(0)
        cfGlobalCooldownUntilMs = 0L
    }

    fun cfPrefersTls(): Boolean = tlsSuccessCount.get() >= noTlsSuccessCount.get()

    fun preferPort80Now() {
        val currentTls = tlsSuccessCount.get()
        noTlsSuccessCount.set(currentTls + 2)
    }

    fun preferTlsNow() {
        val currentNoTls = noTlsSuccessCount.get()
        tlsSuccessCount.set(currentNoTls + 2)
    }

    fun isCfInGlobalCooldown(): Boolean = nowMonotonicMs() < cfGlobalCooldownUntilMs

    fun activateGlobalCooldown(durationMs: Long = CF_GLOBAL_COOLDOWN_MS) {
        cfGlobalCooldownUntilMs = nowMonotonicMs() + durationMs
    }

    fun clearTemporaryCooldowns() {
        cfTimeoutUntil.clear()
        consecutiveCfFailures.set(0)
        cfGlobalCooldownUntilMs = 0L
    }

    fun recordCfSuccess() {
        consecutiveCfFailures.set(0)
        cfGlobalCooldownUntilMs = 0L
    }

    fun recordCfFailure() {
        val count = consecutiveCfFailures.incrementAndGet()
        if (count >= CF_FAILURE_THRESHOLD) {
            val now = nowMonotonicMs()
            val wasInCooldown = now < cfGlobalCooldownUntilMs
            cfGlobalCooldownUntilMs = now + CF_GLOBAL_COOLDOWN_MS
            if (!wasInCooldown) {
                ProxyLogger.info(
                    "Cloudflare недоступен в текущей сети ($count сбоев подряд) — приоритет прямого маршрута на ${CF_GLOBAL_COOLDOWN_MS / 1000}с",
                    routeBadge = "CF WS",
                    essential = true
                )
            }
        }
    }

    fun cfTlsInCooldown(baseDomain: String): Boolean {
        val retryAt = cfTimeoutUntil[baseDomain to true] ?: return false
        return nowMonotonicMs() < retryAt
    }

    private fun nowMonotonicMs(): Long = System.nanoTime() / 1_000_000L

    suspend fun connectCfDomains(
        candidates: List<Pair<String, String>>,
        label: String,
        dcBadge: String,
        secure: Boolean,
        path: String = ProxyConstants.WS_PATH,
        timeoutMs: Long = 10_000L,
        bufferSize: Int = 256 * 1024,
        tlsSplitMode: TlsSplitMode = TlsSplitMode.OFF
    ): Pair<RawWebSocket, String>? {
        val domains = candidates.toMutableList()
        val retrySingleDomain = secure && domains.size == 1
        if (retrySingleDomain) {
            domains.add(domains[0])
        }

        var timeouts = 0
        val tlsFirst = cfPrefersTls()

        for ((index, pair) in domains.withIndex()) {
            val (name, host) = pair
            var useTls = secure && (tlsFirst != (timeouts % 2 != 0))
            if (retrySingleDomain && index == 1 && timeouts == 0) {
                useTls = !tlsFirst
            }

            val key = name to useTls
            val retryAt = cfTimeoutUntil[key]
            if (retryAt != null) {
                if (nowMonotonicMs() < retryAt) {
                    continue
                }
                cfTimeoutUntil[key] = Long.MAX_VALUE
            }

            var ws: RawWebSocket? = null
            try {
                val attemptTimeout = minOf(timeoutMs, CF_CONNECT_TIMEOUTS_MS[timeouts])
                ws = RawWebSocket.connect(
                    host = host,
                    domain = host,
                    timeoutMs = attemptTimeout,
                    path = path,
                    secure = useTls,
                    tlsSplitMode = if (useTls) tlsSplitMode else TlsSplitMode.OFF,
                    bufferSize = bufferSize
                )
            } catch (e: Exception) {
                val isTimeout = e is SocketTimeoutException || e is TimeoutCancellationException
                if (isTimeout) {
                    val now = nowMonotonicMs()
                    if (retryAt != null || !cfTimeoutUntil.containsKey(key)) {
                        for ((oldKey, until) in cfTimeoutUntil.entries.toList()) {
                            if (until != Long.MAX_VALUE && until + CF_TIMEOUT_COOLDOWN_MS <= now) {
                                cfTimeoutUntil.remove(oldKey, until)
                            }
                        }
                        cfTimeoutUntil[key] = now + CF_TIMEOUT_COOLDOWN_MS
                        ProxyLogger.warn(
                            "[$label] CF WebSocket timed out (host=$host tls=$useTls); retry in ${CF_TIMEOUT_COOLDOWN_MS / 1000}s",
                            dcBadge = dcBadge,
                            routeBadge = "CF WS"
                        )
                    }
                    timeouts++
                    if (timeouts >= CF_CONNECT_TIMEOUTS_MS.size) {
                        break
                    }
                    continue
                } else {
                    ProxyLogger.warn(
                        "[$label] CF WebSocket failed (host=$host tls=$useTls): ${e.message ?: e.javaClass.simpleName}",
                        dcBadge = dcBadge,
                        routeBadge = "CF WS"
                    )
                    ws = null
                }
            } finally {
                if (retryAt != null && cfTimeoutUntil[key] == Long.MAX_VALUE) {
                    cfTimeoutUntil[key] = retryAt
                }
            }

            cfTimeoutUntil.remove(key)
            if (ws != null) {
                recordCfSuccess()
                if (useTls) {
                    tlsSuccessCount.incrementAndGet()
                } else {
                    noTlsSuccessCount.incrementAndGet()
                }
                return ws to name
            }

            if (retrySingleDomain) {
                break
            }
        }
        return null
    }
}
