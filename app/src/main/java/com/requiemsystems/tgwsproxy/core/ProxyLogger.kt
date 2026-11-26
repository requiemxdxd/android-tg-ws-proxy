package com.requiemsystems.tgwsproxy.core

import com.requiemsystems.tgwsproxy.LogEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object ProxyLogger {
    private const val MAX_ENTRIES = 500
    private const val TAG = "TgWsProxy"

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val nextId = AtomicLong(1L)
    val verbose = AtomicBoolean(false)

    private val domainRegex = Regex(
        "(?<![\\w-])(?:[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\\.)+[a-zA-Z]{2,}(?![\\w-])"
    )
    private val dcDetectRegex = Regex("\\bDC(\\d+)(t)?(\\s+media|m)?\\b")
    private val peerPrefixRegex = Regex("^\\[127\\.0\\.0\\.1:\\d+]\\s*")
    private val statsSuffixRegex = Regex("\\^[0-9.]+[KMGT]?B.*$")
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val lock = Any()
    private val entryBuffer = ArrayDeque<LogEntry>(MAX_ENTRIES + 1)
    private val dedupKeyBuffer = ArrayDeque<String>(MAX_ENTRIES + 1)

    fun clear() {
        synchronized(lock) {
            entryBuffer.clear()
            dedupKeyBuffer.clear()
            _logs.value = emptyList()
        }
    }

    fun debug(msg: String, dcBadge: String? = null, routeBadge: String? = null) {
        if (!verbose.get()) return
        emit(3, msg, dcBadge, routeBadge)
    }

    fun info(msg: String, dcBadge: String? = null, routeBadge: String? = null, essential: Boolean = false) {
        emit(4, msg, dcBadge, routeBadge, essential)
    }

    fun warn(msg: String, dcBadge: String? = null, routeBadge: String? = null) {
        emit(5, msg, dcBadge, routeBadge, essential = true)
    }

    fun error(msg: String, throwable: Throwable? = null, dcBadge: String? = null, routeBadge: String? = null) {
        val full = if (throwable != null) {
            "$msg: ${throwable.javaClass.simpleName}: ${throwable.message ?: ""}".trimEnd(':', ' ')
        } else {
            msg
        }
        emit(6, full, dcBadge, routeBadge, essential = true)
    }

    fun formatLogsForExport(entries: List<LogEntry>): String {
        return entries.joinToString("\n") { entry ->
            val level = when (entry.priority) {
                6 -> "ERR"
                5 -> "WRN"
                3 -> "DBG"
                else -> "INF"
            }
            val badges = listOfNotNull(entry.dcBadge, entry.routeBadge).joinToString(" ")
            val prefix = if (badges.isNotEmpty()) "[$badges] " else ""
            val suffix = if (entry.count > 1) " (x${entry.count})" else ""
            "${entry.timestamp} [$level] $prefix${entry.message}$suffix"
        }
    }

    fun censorDomains(input: String): String {
        return domainRegex.replace(input) { match ->
            val domain = match.value
            val normalized = domain.lowercase(Locale.ROOT).trimEnd('.')
            if (normalized == "telegram.org" ||
                normalized.endsWith(".telegram.org") ||
                normalized.endsWith(".log")
            ) {
                return@replace domain
            }
            val parts = domain.split('.')
            if (parts.size < 2 || parts.last().any { !it.isLetter() }) {
                return@replace domain
            }
            parts.mapIndexed { index, part ->
                if (index == parts.lastIndex) {
                    part
                } else {
                    val keep = part.length / 2
                    part.substring(0, keep) + "*".repeat(part.length - keep)
                }
            }.joinToString(".")
        }
    }

    private fun emit(
        priority: Int,
        rawMessage: String,
        explicitDc: String?,
        explicitRoute: String?,
        essential: Boolean = false
    ) {
        val sanitized = censorDomains(rawMessage.trim())
        if (sanitized.isEmpty()) return

        runCatching {
            when (priority) {
                6 -> android.util.Log.e(TAG, sanitized)
                5 -> android.util.Log.w(TAG, sanitized)
                3 -> android.util.Log.d(TAG, sanitized)
                else -> android.util.Log.i(TAG, sanitized)
            }
        }

        val detectedDc = explicitDc ?: detectDcBadge(sanitized)
        val detectedRoute = explicitRoute ?: detectRouteBadge(sanitized)
        val isEssential = essential || priority >= 5 || detectedRoute != null ||
            sanitized.contains("Listening on", ignoreCase = true) ||
            sanitized.contains("запущен", ignoreCase = true) ||
            sanitized.contains("warmup", ignoreCase = true) ||
            sanitized.contains("stats:", ignoreCase = true)

        val dedupKey = normalizeForDedup(sanitized, detectedDc, detectedRoute, priority)

        synchronized(lock) {
            val timeStr = timeFormat.format(Date())
            var merged = false
            val searchDepth = minOf(entryBuffer.size, 8)
            for (offset in 0 until searchDepth) {
                val idx = entryBuffer.size - 1 - offset
                if (dedupKeyBuffer[idx] == dedupKey) {
                    val existing = entryBuffer.removeAt(idx)
                    dedupKeyBuffer.removeAt(idx)
                    entryBuffer.addLast(
                        existing.copy(
                            timestamp = timeStr,
                            message = sanitized,
                            count = existing.count + 1
                        )
                    )
                    dedupKeyBuffer.addLast(dedupKey)
                    merged = true
                    break
                }
            }
            if (!merged) {
                entryBuffer.addLast(
                    LogEntry(
                        key = "log_${nextId.getAndIncrement()}",
                        timestamp = timeStr,
                        message = sanitized,
                        count = 1,
                        isError = priority >= 6,
                        priority = priority,
                        isEssential = isEssential,
                        dcBadge = detectedDc,
                        routeBadge = detectedRoute
                    )
                )
                dedupKeyBuffer.addLast(dedupKey)
            }
            while (entryBuffer.size > MAX_ENTRIES) {
                entryBuffer.removeFirst()
                dedupKeyBuffer.removeFirst()
            }
            _logs.value = entryBuffer.toList()
        }
    }

    private fun normalizeForDedup(msg: String, dc: String?, route: String?, prio: Int): String {
        val strippedPeer = peerPrefixRegex.replace(msg, "")
            .let { statsSuffixRegex.replace(it, "") }
            .trim()
        return "$prio|${dc.orEmpty()}|${route.orEmpty()}|$strippedPeer"
    }

    private fun detectDcBadge(msg: String): String? {
        val m = dcDetectRegex.find(msg) ?: return null
        val num = m.groupValues[1]
        val test = if (m.groupValues[2].isNotEmpty()) "t" else ""
        val media = if (m.groupValues[3].isNotEmpty()) "m" else ""
        return "DC$num$test$media"
    }

    private fun detectRouteBadge(msg: String): String? = when {
        msg.contains("WS pool hit", ignoreCase = true) || msg.contains("WS pool warmup", ignoreCase = true) -> "WS Pool"
        msg.contains("H2 lane=", ignoreCase = true) || msg.contains("H2 DC", ignoreCase = true) -> "CF H2"
        msg.contains("CF worker", ignoreCase = true) -> "Worker"
        msg.contains("CF proxy", ignoreCase = true) || msg.contains("CF WebSocket", ignoreCase = true) || msg.contains("CF domain", ignoreCase = true) -> "CF WS"
        msg.contains("TCP fallback", ignoreCase = true) -> "TCP"
        msg.contains("Fake TLS", ignoreCase = true) -> "FakeTLS"
        else -> null
    }
}
