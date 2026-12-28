package com.requiemsystems.tgwsproxy.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

@androidx.compose.runtime.Immutable
data class RouteProbeResult(
    val id: String,
    val routeBadge: String,
    val target: String,
    val ok: Boolean,
    val latencyMs: Long?,
    val detail: String
)

/**
 * Probes all real proxy transport paths (including CF WS port 80 HTTP fallback!)
 * across multiple CF domains so diagnostics reflect actual reachability on restricted ISPs.
 */
object RouteDiagnostics {

    private fun createProbeClient(mode: TlsSplitMode): OkHttpClient =
        OkHttpClient.Builder()
            .dns(DnsResolver)
            .apply {
                if (mode.isSplitting) {
                    socketFactory(TlsSplitSocketFactory(mode = mode, bufferSize = 64 * 1024))
                }
            }
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectTimeout(3500, TimeUnit.MILLISECONDS)
            .readTimeout(3500, TimeUnit.MILLISECONDS)
            .callTimeout(4500, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .build()

    private val probeClients = java.util.concurrent.ConcurrentHashMap<TlsSplitMode, OkHttpClient>()
    private fun clientFor(mode: TlsSplitMode): OkHttpClient {
        val key = if (mode.isSplitting) mode else TlsSplitMode.OFF
        return probeClients.computeIfAbsent(key) { createProbeClient(it) }
    }

    suspend fun runAll(
        customCfDomains: List<String> = emptyList(),
        disableSecure: Boolean = false,
        tlsSplitMode: TlsSplitMode = TlsSplitMode.AUTO
    ): List<RouteProbeResult> = coroutineScope {
        val ranked = RouteAutoTuner.latestRankedDomains
        val domainPool = if (customCfDomains.isNotEmpty()) {
            customCfDomains.take(4)
        } else {
            (ranked + ProxyConstants.CFPROXY_DEFAULT_DOMAINS.shuffled())
                .distinct()
                .take(4)
        }

        val tasks = mutableListOf(
            async(ProxyDispatchers.network) { probeDirectWs(fronted = false) },
            async(ProxyDispatchers.network) { probeDirectWs(fronted = true) },
            async(ProxyDispatchers.network) { probeCfWs(domainPool, secure = false, requestedSplitMode = TlsSplitMode.OFF) },
            async(ProxyDispatchers.network) { probeDirectTcp() }
        )
        if (!disableSecure) {
            tasks.add(2, async(ProxyDispatchers.network) { probeCfH2(domainPool, requestedSplitMode = tlsSplitMode) })
            tasks.add(3, async(ProxyDispatchers.network) { probeCfWs(domainPool, secure = true, requestedSplitMode = tlsSplitMode) })
        }
        tasks.awaitAll()
    }

    private fun friendlyError(e: Throwable): String {
        val msg = e.message.orEmpty()
        return when {
            e is TcpConnectTimeoutException ->
                "TCP-таймаут (IP или порт заблокирован провайдером)"
            e is TlsHandshakeTimeoutException ->
                "Таймаут TLS (DPI/блок 443; работает CF 80 или Split)"
            e is SocketTimeoutException || msg.contains("timed out", ignoreCase = true) || msg.contains("timeout", ignoreCase = true) ->
                "Таймаут (порт или IP ограничен провайдером)"
            e is UnknownHostException ->
                "DNS не разрешил домен"
            e is SSLException ->
                "TLS handshake сброшен (DPI/блок 443)"
            e is ConnectException || msg.contains("ECONNREFUSED", ignoreCase = true) ->
                "Соединение отклонено"
            msg.contains("reset", ignoreCase = true) ->
                "Соединение сброшено (TCP RST)"
            else ->
                msg.lineSequence().firstOrNull()?.take(56)?.ifBlank { e.javaClass.simpleName } ?: e.javaClass.simpleName
        }
    }

    private suspend fun probeDirectWs(fronted: Boolean): RouteProbeResult = withContext(ProxyDispatchers.network) {
        val ip = ProxyConstants.DEFAULT_DC_REDIRECTS[2] ?: "149.154.167.220"
        val domain = "kws2.web.telegram.org"
        val id = if (fronted) "direct_front" else "direct_tls"
        val label = if (fronted) "WS Fronting" else "WS Direct"
        val target = if (fronted) "$ip (SNI: ${ProxyConstants.FRONTING_SNI})" else "$ip:443"
        val started = System.nanoTime()
        try {
            val ws = RawWebSocket.connect(
                host = ip,
                domain = domain,
                timeoutMs = 3_500L,
                path = ProxyConstants.WS_PATH,
                sni = if (fronted) ProxyConstants.FRONTING_SNI else null,
                secure = true
            )
            val rtt = (System.nanoTime() - started) / 1_000_000L
            ws.closeNow()
            RouteProbeResult(id, label, target, true, rtt, "HTTP 101 OK")
        } catch (e: Exception) {
            RouteProbeResult(id, label, target, false, null, friendlyError(e))
        }
    }

    private suspend fun probeDirectTcp(): RouteProbeResult = withContext(ProxyDispatchers.network) {
        val ip = ProxyConstants.DC_DEFAULT_IPS[2] ?: "149.154.167.51"
        val started = System.nanoTime()
        try {
            java.net.Socket().use { sock ->
                RawWebSocket.configureSocket(sock, 32 * 1024, soTimeoutMs = 3_000)
                sock.connect(java.net.InetSocketAddress(ip, 443), 3_000)
                val rtt = (System.nanoTime() - started) / 1_000_000L
                RouteProbeResult("direct_tcp", "TCP", "$ip:443", true, rtt, "TCP 443 OK")
            }
        } catch (e: Exception) {
            RouteProbeResult(
                "direct_tcp",
                "TCP",
                "$ip:443",
                false,
                null,
                if (e is SocketTimeoutException) "TCP-таймаут (IP или порт заблокирован провайдером)" else friendlyError(e)
            )
        }
    }

    private suspend fun probeCfH2Once(domains: List<String>, mode: TlsSplitMode): RouteProbeResult =
        coroutineScope {
            val client = clientFor(mode)
            val attempts = domains.map { cfDomain ->
                async(ProxyDispatchers.network) {
                    val host = "kws2.$cfDomain"
                    val censored = ProxyLogger.censorDomains(host)
                    val started = System.nanoTime()
                    try {
                        val req = Request.Builder().url("https://$host/api").head().build()
                        client.newCall(req).execute().use { resp ->
                            val rtt = (System.nanoTime() - started) / 1_000_000L
                            val isH2 = resp.protocol == Protocol.HTTP_2
                            val ok = isH2 && (resp.code in 200..299 || resp.code == 405 || resp.code == 501)
                            if (ok) {
                                val suffix = if (mode.isSplitting) " + ${mode.shortLabel}" else ""
                                RouteProbeResult(
                                    id = "cf_h2",
                                    routeBadge = "CF H2",
                                    target = "$censored:443",
                                    ok = true,
                                    latencyMs = rtt,
                                    detail = "HTTP/2 OK (${resp.code})$suffix"
                                )
                            } else {
                                RouteProbeResult("cf_h2", "CF H2", "$censored:443", false, null, "${resp.protocol} HTTP ${resp.code}")
                            }
                        }
                    } catch (e: Exception) {
                        RouteProbeResult("cf_h2", "CF H2", "$censored:443", false, null, friendlyError(e))
                    }
                }
            }.awaitAll()
            attempts.filter { it.ok }.minByOrNull { it.latencyMs ?: Long.MAX_VALUE }
                ?: attempts.firstOrNull()
                ?: RouteProbeResult("cf_h2", "CF H2", "cf:443", false, null, "Недоступно")
        }

    private suspend fun probeCfH2(domains: List<String>, requestedSplitMode: TlsSplitMode): RouteProbeResult =
        coroutineScope {
            if (requestedSplitMode != TlsSplitMode.AUTO) {
                val fixedMode = if (requestedSplitMode.isSplitting) requestedSplitMode else TlsSplitMode.OFF
                return@coroutineScope probeCfH2Once(domains, fixedMode)
            }
            // In AUTO mode, test plain TLS and TLS_RECORD simultaneously instead of waiting serially
            val plainTask = async(ProxyDispatchers.network) { probeCfH2Once(domains, TlsSplitMode.OFF) }
            val splitTask = async(ProxyDispatchers.network) { probeCfH2Once(domains.take(2), TlsSplitMode.TLS_RECORD) }
            val plain = plainTask.await()
            val split = splitTask.await()
            when {
                plain.ok && (!split.ok || (plain.latencyMs ?: Long.MAX_VALUE) <= (split.latencyMs ?: Long.MAX_VALUE) + 300L) -> plain
                split.ok -> split
                else -> plain
            }
        }

    private suspend fun probeCfWsOnce(
        domains: List<String>,
        secure: Boolean,
        mode: TlsSplitMode
    ): RouteProbeResult = coroutineScope {
        val port = if (secure) 443 else 80
        val id = if (secure) "cf_ws_tls" else "cf_ws_http"
        val badge = if (secure) "CF WS 443" else "CF WS 80"
        val attempts = domains.map { cfDomain ->
            async(ProxyDispatchers.network) {
                val host = "kws2.$cfDomain"
                val censored = ProxyLogger.censorDomains(host)
                val started = System.nanoTime()
                try {
                    val ws = RawWebSocket.connect(
                        host = host,
                        domain = host,
                        timeoutMs = 3_500L,
                        path = ProxyConstants.WS_PATH,
                        secure = secure,
                        tlsSplitMode = if (secure) mode else TlsSplitMode.OFF
                    )
                    val rtt = (System.nanoTime() - started) / 1_000_000L
                    ws.closeNow()
                    val splitTag = if (secure && mode.isSplitting) " + ${mode.shortLabel}" else ""
                    RouteProbeResult(
                        id = id,
                        routeBadge = badge,
                        target = "$censored:$port",
                        ok = true,
                        latencyMs = rtt,
                        detail = if (secure) "WSS 101 OK (TLS 443$splitTag)" else "WS 101 OK (HTTP 80)"
                    )
                } catch (e: Exception) {
                    RouteProbeResult(id, badge, "$censored:$port", false, null, friendlyError(e))
                }
            }
        }.awaitAll()
        attempts.filter { it.ok }.minByOrNull { it.latencyMs ?: Long.MAX_VALUE }
            ?: attempts.firstOrNull()
            ?: RouteProbeResult(id, badge, "cf:$port", false, null, "Недоступно")
    }

    private suspend fun probeCfWs(
        domains: List<String>,
        secure: Boolean,
        requestedSplitMode: TlsSplitMode
    ): RouteProbeResult = coroutineScope {
        if (!secure) {
            return@coroutineScope probeCfWsOnce(domains, secure = false, mode = TlsSplitMode.OFF)
        }
        if (requestedSplitMode != TlsSplitMode.AUTO) {
            val fixedMode = if (requestedSplitMode.isSplitting) requestedSplitMode else TlsSplitMode.OFF
            return@coroutineScope probeCfWsOnce(domains, secure = true, mode = fixedMode)
        }
        // In AUTO mode, test plain TLS and all TLS Split strategies simultaneously in one parallel pass
        val plainTask = async(ProxyDispatchers.network) { probeCfWsOnce(domains, secure = true, mode = TlsSplitMode.OFF) }
        val splitTasks = listOf(TlsSplitMode.TLS_RECORD, TlsSplitMode.SNI, TlsSplitMode.HEADER_2B).map { m ->
            async(ProxyDispatchers.network) { probeCfWsOnce(domains.take(2), secure = true, mode = m) }
        }
        val plain = plainTask.await()
        val bestSplit = splitTasks.awaitAll().filter { it.ok }.minByOrNull { it.latencyMs ?: Long.MAX_VALUE }
        when {
            plain.ok && (bestSplit == null || (plain.latencyMs ?: Long.MAX_VALUE) <= (bestSplit.latencyMs ?: Long.MAX_VALUE) + 300L) -> plain
            bestSplit != null -> bestSplit
            else -> plain
        }
    }
}
