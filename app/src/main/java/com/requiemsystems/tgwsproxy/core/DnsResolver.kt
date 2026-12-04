package com.requiemsystems.tgwsproxy.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object DnsResolver : Dns {
    // 20-minute TTL avoids redundant DNS wakeups on reconnects; cleared immediately on network switch
    private const val CACHE_TTL_MS = 20 * 60 * 1000L

    private data class CacheEntry(val addresses: List<InetAddress>, val expiresAtMs: Long)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    private val dohClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(2500, TimeUnit.MILLISECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = when (hostname) {
                    "cloudflare-dns.com" -> listOf(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("1.0.0.1"))
                    "dns.google" -> listOf(InetAddress.getByName("8.8.8.8"), InetAddress.getByName("8.8.4.4"))
                    else -> Dns.SYSTEM.lookup(hostname)
                }
            })
            .build()
    }

    fun clearCache() {
        cache.clear()
    }

    /**
     * Evicts a single cached hostname immediately on connect failure/timeout so the next
     * attempt re-resolves a fresh Cloudflare Anycast IP instead of waiting for TTL expiry.
     */
    fun invalidate(hostname: String) {
        val clean = hostname.trim().trimEnd('.')
        if (clean.isNotEmpty() && !ProxyConstants.isValidIpv4(clean)) {
            cache.remove(clean)
        }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val clean = hostname.trim().trimEnd('.')
        if (clean.isEmpty()) throw UnknownHostException("Empty hostname")

        if (ProxyConstants.isValidIpv4(clean)) {
            return listOf(InetAddress.getByName(clean))
        }

        val now = System.currentTimeMillis()
        cache[clean]?.let { cached ->
            if (now < cached.expiresAtMs && cached.addresses.isNotEmpty()) {
                return cached.addresses
            }
        }

        val systemResolved = runCatching {
            Dns.SYSTEM.lookup(clean).sortedBy { if (it is Inet4Address) 0 else 1 }
        }.getOrNull()

        if (!systemResolved.isNullOrEmpty()) {
            cache[clean] = CacheEntry(systemResolved, now + CACHE_TTL_MS)
            return systemResolved
        }

        val dohIp = queryDohBlocking(clean)
        if (dohIp != null) {
            val list = listOf(InetAddress.getByName(dohIp))
            cache[clean] = CacheEntry(list, now + CACHE_TTL_MS)
            return list
        }

        if (clean.equals("raw.githubusercontent.com", ignoreCase = true) ||
            clean.equals("release-assets.githubusercontent.com", ignoreCase = true)
        ) {
            return listOf(InetAddress.getByName(ProxyConstants.GITHUB_RAW_PINNED_IP))
        }

        throw UnknownHostException("Unable to resolve $clean via system DNS or DoH")
    }

    suspend fun resolvePreferIpv4(hostOrIp: String): String = withContext(Dispatchers.IO) {
        val clean = hostOrIp.trim()
        if (ProxyConstants.isValidIpv4(clean)) return@withContext clean
        val addrs = lookup(clean)
        (addrs.firstOrNull { it is Inet4Address } ?: addrs.first()).hostAddress ?: clean
    }

    private fun queryDohBlocking(domain: String): String? {
        return querySingleDoh("https://cloudflare-dns.com/dns-query?name=$domain&type=A")
            ?: querySingleDoh("https://dns.google/resolve?name=$domain&type=A")
    }

    private fun querySingleDoh(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/dns-json")
            .build()
        return runCatching {
            dohClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val text = resp.body?.string() ?: return null
                val json = JSONObject(text)
                val answers = json.optJSONArray("Answer") ?: return null
                for (i in 0 until answers.length()) {
                    val obj = answers.optJSONObject(i) ?: continue
                    if (obj.optInt("type") == 1) {
                        val ip = obj.optString("data").trim()
                        if (ProxyConstants.isValidIpv4(ip)) return ip
                    }
                }
                null
            }
        }.getOrNull()
    }
}
