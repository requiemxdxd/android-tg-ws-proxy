package com.requiemsystems.tgwsproxy.core

import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

object ProxyConstants {
    const val CORE_UPSTREAM_VERSION = "1.12.0"

    const val HANDSHAKE_LEN = 64
    const val SKIP_LEN = 8
    const val PREKEY_LEN = 32
    const val KEY_LEN = 32
    const val IV_LEN = 16
    const val PROTO_TAG_POS = 56
    const val DC_IDX_POS = 60

    val ZERO_64 = ByteArray(64)

    val PROTO_TAG_ABRIDGED = byteArrayOf(0xEF.toByte(), 0xEF.toByte(), 0xEF.toByte(), 0xEF.toByte())
    val PROTO_TAG_INTERMEDIATE = byteArrayOf(0xEE.toByte(), 0xEE.toByte(), 0xEE.toByte(), 0xEE.toByte())
    val PROTO_TAG_SECURE = byteArrayOf(0xDD.toByte(), 0xDD.toByte(), 0xDD.toByte(), 0xDD.toByte())

    const val PROTO_ABRIDGED_INT = 0xEFEFEFEF.toInt()
    const val PROTO_INTERMEDIATE_INT = 0xEEEEEEEE.toInt()
    const val PROTO_PADDED_INTERMEDIATE_INT = 0xDDDDDDDD.toInt()

    const val WS_PATH = "/apiws"
    const val WS_PATH_TEST = "/apiws_test"
    const val FRONTING_SNI = "sprinthost.ru"

    val DC_DEFAULT_IPS: Map<Int, String> = mapOf(
        1 to "149.154.175.50",
        2 to "149.154.167.51",
        3 to "149.154.175.100",
        4 to "149.154.167.91",
        5 to "149.154.171.5",
        203 to "91.105.192.100"
    )

    val DC_TEST_IPS: Map<Int, String> = mapOf(
        1 to "149.154.175.10",
        2 to "149.154.167.40",
        3 to "149.154.175.117"
    )

    val DEFAULT_DC_REDIRECTS: Map<Int, String> = mapOf(
        2 to "149.154.167.220",
        4 to "149.154.167.220"
    )

    const val CFPROXY_DOMAINS_URL =
        "https://raw.githubusercontent.com/Flowseal/tg-ws-proxy/main/.github/cfproxy-domains.txt"

    const val GITHUB_RAW_PINNED_IP = "185.199.109.133"
    const val CFPROXY_MIN_VALID_DOMAINS = 3

    val CFPROXY_ENC: List<String> = listOf(
        "virkgj.com",
        "vmmzovy.com",
        "mkuosckvso.com",
        "zaewayzmplad.com",
        "twdmbzcm.com",
        "awzwsldi.com",
        "clngqrflngqin.com",
        "tjacxbqtj.com",
        "bxaxtxmrw.com",
        "dmohrsgmohcrwb.com",
        "vwbmtmoi.com",
        "khgrre.com",
        "ulihssf.com",
        "tmhqsdqmfpmk.com",
        "xwuwoqbm.com",
        "orgcnunpj.com",
        "zhkuldz.com",
        "zypoljnslxa.com",
        "efabnxaowuzs.com",
        "zaftuzsftqdq.com"
    )

    fun decodeCfDomain(s: String): String {
        val trimmed = s.trim()
        if (!trimmed.endsWith(".com")) return trimmed
        val p = trimmed.substring(0, trimmed.length - 4)
        val n = p.count { it in 'a'..'z' || it in 'A'..'Z' }
        val sb = StringBuilder(p.length + 6)
        for (c in p) {
            when (c) {
                in 'a'..'z' -> {
                    val shifted = (((c.code - 'a'.code - (n % 26)) % 26) + 26) % 26 + 'a'.code
                    sb.append(shifted.toChar())
                }
                in 'A'..'Z' -> {
                    val shifted = (((c.code - 'A'.code - (n % 26)) % 26) + 26) % 26 + 'A'.code
                    sb.append(shifted.toChar())
                }
                else -> sb.append(c)
            }
        }
        sb.append(".co.uk")
        return sb.toString()
    }

    val CFPROXY_DEFAULT_DOMAINS: List<String> by lazy {
        CFPROXY_ENC.map { decodeCfDomain(it) }
    }

    fun wsDomains(dc: Int, isMedia: Boolean): List<String> {
        val effDc = if (dc == 203) 2 else dc
        return if (!isMedia) {
            listOf("kws$effDc.web.telegram.org")
        } else {
            listOf("kws$effDc-1.web.telegram.org", "kws$effDc.web.telegram.org")
        }
    }

    fun isValidDomain(domain: String): Boolean {
        if (domain.isEmpty() || domain.length > 253) return false
        if (domain.startsWith('.') || domain.endsWith('.')) return false
        val labels = domain.split('.')
        if (labels.size < 2) return false
        for (label in labels) {
            if (label.isEmpty() || label.length > 63) return false
            if (label.first() == '-' || label.last() == '-') return false
            if (!label.all { it.isLetterOrDigit() || it == '-' }) return false
        }
        val tld = labels.last()
        if (tld.length < 2 || !tld.any { it.isLetter() }) return false
        return true
    }

    fun normalizeDomainPool(domains: Iterable<String>): List<String> {
        val seen = HashSet<String>()
        val result = ArrayList<String>()
        for (d in domains) {
            val item = d.trim().lowercase(Locale.ROOT).trimEnd('.')
            if (!isValidDomain(item)) continue
            if (seen.add(item)) {
                result.add(item)
            }
        }
        return result
    }

    fun coerceDomainList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val seen = HashSet<String>()
        val result = ArrayList<String>()
        val tokens = raw.replace(',', ' ').replace(';', ' ').split(Regex("\\s+"))
        for (token in tokens) {
            val cleaned = token.trim()
            if (cleaned.isEmpty()) continue
            val key = cleaned.lowercase(Locale.ROOT)
            if (seen.add(key)) {
                result.add(cleaned)
            }
        }
        return result
    }

    fun isValidIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        for (p in parts) {
            if (p.isEmpty() || p.length > 3 || !p.all { it.isDigit() }) return false
            val v = p.toIntOrNull() ?: return false
            if (v !in 0..255) return false
        }
        return runCatching { InetAddress.getByName(ip) is Inet4Address }.getOrDefault(false)
    }

    fun humanBytes(bytes: Long): String {
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = bytes.toDouble()
        for (i in units.indices) {
            if (kotlin.math.abs(v) < 1024.0 || i == units.lastIndex) {
                return if (i == 0) "${bytes}B" else String.format(Locale.US, "%.1f%s", v, units[i])
            }
            v /= 1024.0
        }
        return String.format(Locale.US, "%.1fTB", v)
    }

    fun humanSpeed(bytesPerSec: Long): String {
        val safe = bytesPerSec.coerceAtLeast(0L)
        return "${humanBytes(safe)}/s"
    }
}

data class ProxyConfig(
    val host: String = "127.0.0.1",
    val port: Int = 1443,
    val secret: String,
    val dcRedirects: Map<Int, String> = ProxyConstants.DEFAULT_DC_REDIRECTS,
    val bufferSize: Int = 256 * 1024,
    val poolSize: Int = 4,
    val fallbackCfProxy: Boolean = true,
    val cfProxyUserDomains: List<String> = emptyList(),
    val cfProxyWorkerDomains: List<String> = emptyList(),
    val cfProxyH2Media: Boolean = true,
    val disableSecure: Boolean = false,
    val tlsSplitMode: TlsSplitMode = TlsSplitMode.AUTO,
    val fakeTlsDomain: String = "",
    val proxyProtocol: Boolean = false,
    val forceTestDc: Boolean = false,
    val verbose: Boolean = false,
    val cacheDir: File? = null
) {
    val h2Enabled: Boolean
        get() = cfProxyH2Media && fallbackCfProxy && !disableSecure && !forceTestDc

    fun resolveDirectTarget(dc: Int, isMedia: Boolean): String? {
        if (isMedia) {
            dcRedirects[-dc]?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return dcRedirects[dc]?.takeIf { it.isNotBlank() }
    }

    fun buildSecretWithPrefix(): String {
        val cleanSecret = secret.trim().lowercase(Locale.ROOT)
        val ftls = fakeTlsDomain.trim()
        return if (ftls.isEmpty()) {
            "dd$cleanSecret"
        } else {
            val domainHex = ftls.toByteArray(Charsets.US_ASCII).joinToString("") { "%02x".format(it) }
            "ee$cleanSecret$domainHex"
        }
    }

    fun buildTgProxyUri(): String {
        val linkHost = if (host == "0.0.0.0") "127.0.0.1" else host.ifBlank { "127.0.0.1" }
        return "tg://proxy?server=$linkHost&port=$port&secret=${buildSecretWithPrefix()}"
    }

    fun buildHttpsProxyUri(): String {
        val linkHost = if (host == "0.0.0.0") "127.0.0.1" else host.ifBlank { "127.0.0.1" }
        return "https://t.me/proxy?server=$linkHost&port=$port&secret=${buildSecretWithPrefix()}"
    }
}

class ProxyStats {
    val connectionsTotal = AtomicLong(0)
    val connectionsActive = AtomicLong(0)
    val connectionsWs = AtomicLong(0)
    val connectionsH2 = AtomicLong(0)
    val h2TcpConnections = AtomicLong(0)
    val h2Requests = AtomicLong(0)
    val h2Errors = AtomicLong(0)
    val connectionsTcpFallback = AtomicLong(0)
    val connectionsCfProxy = AtomicLong(0)
    val connectionsFronting = AtomicLong(0)
    val connectionsBad = AtomicLong(0)
    val connectionsMasked = AtomicLong(0)
    val wsErrors = AtomicLong(0)
    val routeFailures = AtomicLong(0)
    val bytesUp = AtomicLong(0)
    val bytesDown = AtomicLong(0)
    val poolHits = AtomicLong(0)
    val poolMisses = AtomicLong(0)
    val cfPoolHits = AtomicLong(0)
    val cfPoolMisses = AtomicLong(0)

    private val routeLastUsedMs = ConcurrentHashMap<String, Long>()

    fun recordRoute(routeName: String) {
        routeLastUsedMs[routeName] = System.nanoTime() / 1_000_000L
    }

    fun recentRoutes(windowMs: Long = 120_000L): List<String> {
        val now = System.nanoTime() / 1_000_000L
        return routeLastUsedMs.entries
            .filter { (now - it.value) <= windowMs }
            .sortedByDescending { it.value }
            .map { it.key }
    }

    fun reset() {
        connectionsTotal.set(0)
        connectionsActive.set(0)
        connectionsWs.set(0)
        connectionsH2.set(0)
        h2TcpConnections.set(0)
        h2Requests.set(0)
        h2Errors.set(0)
        connectionsTcpFallback.set(0)
        connectionsCfProxy.set(0)
        connectionsFronting.set(0)
        connectionsBad.set(0)
        connectionsMasked.set(0)
        wsErrors.set(0)
        routeFailures.set(0)
        bytesUp.set(0)
        bytesDown.set(0)
        poolHits.set(0)
        poolMisses.set(0)
        cfPoolHits.set(0)
        cfPoolMisses.set(0)
        routeLastUsedMs.clear()
    }

    fun summary(): String {
        val ph = poolHits.get()
        val pm = poolMisses.get()
        val poolStr = if (ph + pm > 0) "$ph/${ph + pm}" else "n/a"

        val cph = cfPoolHits.get()
        val cpm = cfPoolMisses.get()
        val cfPoolStr = if (cph + cpm > 0) "$cph/${cph + cpm}" else "n/a"

        return "total=${connectionsTotal.get()} " +
            "active=${connectionsActive.get()} " +
            "ws=${connectionsWs.get()} " +
            "h2=${connectionsH2.get()} " +
            "h2_tcp=${h2TcpConnections.get()} " +
            "h2_req=${h2Requests.get()} " +
            "h2_err=${h2Errors.get()} " +
            "tcp_fb=${connectionsTcpFallback.get()} " +
            "cf=${connectionsCfProxy.get()} " +
            "front=${connectionsFronting.get()} " +
            "bad=${connectionsBad.get()} " +
            "masked=${connectionsMasked.get()} " +
            "err=${wsErrors.get()} " +
            "pool=$poolStr " +
            "cf_pool=$cfPoolStr " +
            "up=${ProxyConstants.humanBytes(bytesUp.get())} " +
            "down=${ProxyConstants.humanBytes(bytesDown.get())}"
    }
}
