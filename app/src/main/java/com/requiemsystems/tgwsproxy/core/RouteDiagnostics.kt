package com.requiemsystems.tgwsproxy.core

import kotlinx.coroutines.Dispatchers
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
        tlsSplitMode: TlsSplitMode = TlsSplitMode.OFF
    ): List<RouteProbeResult> = coroutineScope {
        val domainPool = if (customCfDomains.isNotEmpty()) {
            customCfDomains.take(3)
        } else {
            ProxyConstants.CFPROXY_DEFAULT_DOMAINS.shuffled().take(3)
        }
        val effectiveSplit = if (tlsSplitMode.isSplitting) tlsSplitMode else TlsSplitMode.OFF

        val tasks = mutableListOf(
            async(Dispatchers.IO) { probeDirectWs(fronted = false) },
            async(Dispatchers.IO) { probeDirectWs(fronted = true) },
            async(Dispatchers.IO) { probeCfWs(domainPool, secure = false, tlsSplitMode = TlsSplitMode.OFF) },
            async(Dispatchers.IO) { probeDirectTcp() }
        )
        if (!disableSecure) {
            tasks.add(2, async(Dispatchers.IO) { probeCfH2(domainPool, tlsSplitMode = effectiveSplit) })
            tasks.add(3, async(Dispatchers.IO) { probeCfWs(domainPool, secure = true, tlsSplitMode = effectiveSplit) })
        }
        tasks.awaitAll()
    }

    private fun friendlyError(e: Throwable): String {
        val msg = e.message.orEmpty()
        return when {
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

    private suspend fun probeDirectWs(fronted: Boolean): RouteProbeResult = withContext(Dispatchers.IO) {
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

    private suspend fun probeDirectTcp(): RouteProbeResult = withContext(Dispatchers.IO) {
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
            RouteProbeResult("direct_tcp", "TCP", "$ip:443", false, null, friendlyError(e))
        }
    }

    private suspend fun probeCfH2(domains: List<String>, tlsSplitMode: TlsSplitMode): RouteProbeResult = withContext(Dispatchers.IO) {
        val client = clientFor(tlsSplitMode)
        var lastError = "Недоступно"
        var lastHost = ProxyLogger.censorDomains("kws2.${domains.firstOrNull().orEmpty()}")
        for (cfDomain in domains) {
            val host = "kws2.$cfDomain"
            lastHost = ProxyLogger.censorDomains(host)
            val started = System.nanoTime()
            try {
                val req = Request.Builder().url("https://$host/api").head().build()
                client.newCall(req).execute().use { resp ->
                    val rtt = (System.nanoTime() - started) / 1_000_000L
                    val isH2 = resp.protocol == Protocol.HTTP_2
                    val ok = isH2 && (resp.code in 200..299 || resp.code == 405 || resp.code == 501)
                    if (ok) {
                        val suffix = if (tlsSplitMode.isSplitting) " + ${tlsSplitMode.shortLabel}" else ""
                        return@withContext RouteProbeResult(
                            id = "cf_h2",
                            routeBadge = "CF H2",
                            target = "$lastHost:443",
                            ok = true,
                            latencyMs = rtt,
                            detail = "HTTP/2 OK (${resp.code})$suffix"
                        )
                    }
                    lastError = "${resp.protocol} HTTP ${resp.code}"
                }
            } catch (e: Exception) {
                lastError = friendlyError(e)
            }
        }
        RouteProbeResult("cf_h2", "CF H2", "$lastHost:443", false, null, lastError)
    }

    private suspend fun probeCfWs(
        domains: List<String>,
        secure: Boolean,
        tlsSplitMode: TlsSplitMode
    ): RouteProbeResult = withContext(Dispatchers.IO) {
        val port = if (secure) 443 else 80
        val id = if (secure) "cf_ws_tls" else "cf_ws_http"
        val badge = if (secure) "CF WS 443" else "CF WS 80"
        var lastError = "Недоступно"
        var lastHost = ProxyLogger.censorDomains("kws2.${domains.firstOrNull().orEmpty()}")
        for (cfDomain in domains) {
            val host = "kws2.$cfDomain"
            lastHost = ProxyLogger.censorDomains(host)
            val started = System.nanoTime()
            try {
                val ws = RawWebSocket.connect(
                    host = host,
                    domain = host,
                    timeoutMs = 3_500L,
                    path = ProxyConstants.WS_PATH,
                    secure = secure,
                    tlsSplitMode = if (secure) tlsSplitMode else TlsSplitMode.OFF
                )
                val rtt = (System.nanoTime() - started) / 1_000_000L
                ws.closeNow()
                val splitTag = if (secure && tlsSplitMode.isSplitting) " + ${tlsSplitMode.shortLabel}" else ""
                return@withContext RouteProbeResult(
                    id = id,
                    routeBadge = badge,
                    target = "$lastHost:$port",
                    ok = true,
                    latencyMs = rtt,
                    detail = if (secure) "WSS 101 OK (TLS 443$splitTag)" else "WS 101 OK (HTTP 80)"
                )
            } catch (e: Exception) {
                lastError = friendlyError(e)
            }
        }
        RouteProbeResult(id, badge, "$lastHost:$port", false, null, lastError)
    }
}
