package com.requiemsystems.tgwsproxy.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private class FastBufferSocketFactory(private val bufferSize: Int = 256 * 1024) : SocketFactory() {
    private fun configure(sock: Socket): Socket {
        RawWebSocket.configureSocket(sock, bufferSize, soTimeoutMs = -1)
        return sock
    }
    override fun createSocket(): Socket = configure(Socket())
    override fun createSocket(host: String?, port: Int): Socket = configure(Socket(host, port))
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        configure(Socket(host, port, localHost, localPort))
    override fun createSocket(host: InetAddress?, port: Int): Socket = configure(Socket(host, port))
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        configure(Socket(address, port, localAddress, localPort))
}

class MtProtoTransportError(val code: Int, source: String) : IOException("$code ($source)")

private fun monoMs(): Long = System.nanoTime() / 1_000_000L

/**
 * Full-parity port of `Flowseal/tg-ws-proxy` v1.12.0 `cf_h2.py`:
 * - Single-connection HTTP/2 multiplexing to `https://kws{dc}.{cf_domain}/api` with 20s H2 PING keepalive
 * - Exact `requestBodyEnd` timing via OkHttp `EventListener` (prevents premature replays during 512 KB mobile uploads)
 * - Full Idle Poll Replay (`REPLAY_IDLE_MS = 1s`) so server-queued upload ACKs never stall
 * - Stalled-request Capacity Rotation (`makeUploadRoom`) + strict channel (8 MB) & lane (32 MB) byte budgets
 * - `PROTO_TAG_SECURE` padding stripping & negative MTProto transport error forwarding (`-404`, `-429`, etc.)
 */
class CfH2Pool(
    private val balancer: CfBalancer,
    private val stats: ProxyStats,
    initialTlsSplitMode: TlsSplitMode = TlsSplitMode.OFF
) {
    companion object {
        const val MAX_PACKET = 4 * 1024 * 1024
        const val MAX_PLAIN_PADDING = 256
        const val MAX_CHANNEL_REQUESTS = 12
        const val MAX_CHANNEL_BYTES = 12 * 1024 * 1024
        const val MAX_LANE_REQUESTS = 64
        const val MAX_LANE_BYTES = 48 * 1024 * 1024
        const val DOMAIN_COOLDOWN_MS = 30_000L
        const val GLOBAL_SETUP_COOLDOWN_MS = 45_000L
        const val SETUP_TIMEOUT_MS = 2_500L
        const val WRITE_TIMEOUT_SEC = 18L
        const val READ_TIMEOUT_SEC = 22L
        const val REQUEST_TIMEOUT_SEC = 26L
        const val REQUEST_TIMEOUT_MS = REQUEST_TIMEOUT_SEC * 1_000L
        const val UPLOAD_BODY_STALL_MS = 14_000L
        const val UPLOAD_ACK_ROTATE_MS = 10_000L
        const val MTPROTO_404_BURST_THRESHOLD = 4
        const val MTPROTO_404_BURST_WINDOW_MS = 15_000L
        const val REPLAY_IDLE_MS = 1_000L
        const val REPLAY_REQUEST_MS = 3_000L
        const val REPLAY_CHECK_MS = 250L
        const val REPLAY_RETRY_MS = 2_000L
        const val REPLAY_SLOT_MS = 30_000L
        const val REPLAY_MAX_AGE_MS = 30_000L
        const val REPLAY_MAX_ATTEMPTS = 3
        const val MAX_CHANNEL_REPLAYS = 2
        const val REPLAY_HISTORY_BYTES = 128 * 1024
        const val REPLAY_HISTORY_PACKETS = 16

        private val OCTET_STREAM = "application/octet-stream".toMediaType()

        suspend fun readPacket(
            clientStream: ClientStream,
            decryptor: AesCtrStream,
            protoTag: ByteArray
        ): Pair<ByteArray, Boolean> {
            suspend fun readPlain(count: Int): ByteArray {
                val enc = clientStream.readExactly(count)
                return decryptor.update(enc)
            }

            val isAbridged = protoTag.contentEquals(ProxyConstants.PROTO_TAG_ABRIDGED)
            val isSecure = protoTag.contentEquals(ProxyConstants.PROTO_TAG_SECURE)

            val quick: Boolean
            val length: Int
            if (isAbridged) {
                val first = readPlain(1)[0].toInt() and 0xFF
                quick = (first and 0x80) != 0
                var words = first and 0x7F
                if (words == 0x7F) {
                    val b3 = readPlain(3)
                    words = (b3[0].toInt() and 0xFF) or
                        ((b3[1].toInt() and 0xFF) shl 8) or
                        ((b3[2].toInt() and 0xFF) shl 16)
                }
                length = words * 4
            } else {
                val b4 = readPlain(4)
                val value = ByteBuffer.wrap(b4).order(ByteOrder.LITTLE_ENDIAN).int
                quick = (value and 0x80000000.toInt()) != 0
                length = value and 0x7FFFFFFF
            }

            val maxFrame = MAX_PACKET + if (isSecure) MAX_PLAIN_PADDING else 0
            if (length !in 24..maxFrame) {
                throw IOException("Native packet length outside supported range: $length")
            }

            var body = readPlain(length)
            if (isSecure) {
                val unencryptedHeader = (0 until 8).all { body[it] == 0.toByte() }
                val packetLength: Int
                val maxPadding: Int
                if (unencryptedHeader) {
                    val msgLen = ByteBuffer.wrap(body, 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    packetLength = 20 + msgLen
                    maxPadding = MAX_PLAIN_PADDING
                } else {
                    packetLength = 24 + ((length - 24) / 16) * 16
                    maxPadding = 15
                }
                val padding = length - packetLength
                if (packetLength !in 24..length || padding > maxPadding) {
                    throw IOException("Invalid padded native packet: frame=$length packet=$packetLength padding=$padding")
                }
                if (packetLength < body.size) {
                    body = body.copyOfRange(0, packetLength)
                }
            }

            if (body.size % 4 != 0 || body.size > MAX_PACKET) {
                throw IOException("Invalid native packet alignment or size: ${body.size}")
            }
            return body to quick
        }

        fun encodeReply(body: ByteArray, protoTag: ByteArray): ByteArray {
            if (body.isEmpty() || body.size % 4 != 0 || body.size > MAX_PACKET) {
                throw IOException("Invalid HTTP MTProto response length: ${body.size}")
            }
            if (protoTag.contentEquals(ProxyConstants.PROTO_TAG_ABRIDGED)) {
                val words = body.size / 4
                return if (words < 0x7F) {
                    val out = ByteArray(1 + body.size)
                    out[0] = words.toByte()
                    System.arraycopy(body, 0, out, 1, body.size)
                    out
                } else {
                    val out = ByteArray(4 + body.size)
                    out[0] = 0x7F
                    out[1] = (words and 0xFF).toByte()
                    out[2] = ((words ushr 8) and 0xFF).toByte()
                    out[3] = ((words ushr 16) and 0xFF).toByte()
                    System.arraycopy(body, 0, out, 4, body.size)
                    out
                }
            }

            val isSecure = protoTag.contentEquals(ProxyConstants.PROTO_TAG_SECURE)
            val padLen = if (isSecure) (randomBytes(1)[0].toInt() and 0x03) else 0
            val pad = if (padLen > 0) randomBytes(padLen) else ByteArray(0)
            val totalPayload = body.size + pad.size
            val out = ByteBuffer.allocate(4 + totalPayload).order(ByteOrder.LITTLE_ENDIAN)
            out.putInt(totalPayload)
            out.put(body)
            if (pad.isNotEmpty()) out.put(pad)
            return out.array()
        }

        suspend fun bridgeH2(
            clientStream: ClientStream,
            channel: HttpChannel,
            ctx: CryptoCtx,
            protoTag: ByteArray,
            stats: ProxyStats,
            onBytesTransferred: (Int) -> Unit = {}
        ) = coroutineScope {
            suspend fun writeNative(plainPacket: ByteArray) {
                val enc = ctx.cltEnc.update(plainPacket)
                clientStream.writeAll(enc)
            }

            val uploadJob = launch(ProxyDispatchers.network) {
                try {
                    while (isActive) {
                        val (body, quick) = readPacket(clientStream, ctx.cltDec, protoTag)
                        onBytesTransferred(body.size)
                        channel.send(body, quick = quick, replay = false)
                    }
                } catch (_: CancellationException) {
                } catch (_: ClosedReceiveChannelException) {
                } catch (_: EOFException) {
                } catch (_: IOException) {
                }
            }

            val downloadJob = launch(ProxyDispatchers.network) {
                try {
                    while (isActive) {
                        val replyBody = channel.receive()
                        channel.markDelivering(true)
                        try {
                            val encoded = encodeReply(replyBody, protoTag)
                            writeNative(encoded)
                            stats.bytesDown.addAndGet(replyBody.size.toLong())
                            onBytesTransferred(replyBody.size)
                        } finally {
                            channel.markDelivering(false)
                        }
                    }
                } catch (_: CancellationException) {
                } catch (_: ClosedReceiveChannelException) {
                } catch (_: EOFException) {
                } catch (_: IOException) {
                }
            }

            val recoverJob = launch(ProxyDispatchers.network) {
                try {
                    channel.recoverLoop()
                } catch (_: CancellationException) {
                } catch (_: ClosedReceiveChannelException) {
                } catch (_: IOException) {
                }
            }

            try {
                select<Unit> {
                    uploadJob.onJoin {}
                    downloadJob.onJoin {}
                }
            } catch (_: Exception) {
            } finally {
                uploadJob.cancel()
                downloadJob.cancel()
                recoverJob.cancel()
                val errCode = channel.transportErrorCode
                if (errCode != null) {
                    runCatching {
                        val errBody = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(errCode).array()
                        writeNative(encodeReply(errBody, protoTag))
                        stats.bytesDown.addAndGet(4)
                    }
                }
                channel.close()
                clientStream.close()
            }
        }
    }

    internal class CallCallbacks(
        val onBodySent: () -> Unit,
        val onHeadersStarted: () -> Unit
    )

    private val lanes = ConcurrentHashMap<String, HttpLane>()
    private val hostLocks = ConcurrentHashMap<String, Mutex>()
    private val failedUntilMs = ConcurrentHashMap<String, Long>()
    private val setupRetryAfterMs = ConcurrentHashMap<Int, Long>()
    @Volatile
    private var globalSetupRetryAfterMs: Long = 0L
    private val consecutiveSetupTimeouts = AtomicInteger(0)
    private val nextLaneId = AtomicInteger(0)
    private val nextChannelId = AtomicInteger(0)
    private val closed = AtomicBoolean(false)

    private val sharedConnectionPool = ConnectionPool(24, 2, TimeUnit.MINUTES)
    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 256
        maxRequestsPerHost = MAX_LANE_REQUESTS
    }

    @Volatile
    private var activeSplitMode: TlsSplitMode =
        if (initialTlsSplitMode.isSplitting) initialTlsSplitMode else TlsSplitMode.OFF

    @Volatile
    private var activeClient: OkHttpClient = buildClient(activeSplitMode)

    private fun buildClient(mode: TlsSplitMode): OkHttpClient =
        OkHttpClient.Builder()
            .dns(DnsResolver)
            .apply {
                if (mode.isSplitting) {
                    socketFactory(TlsSplitSocketFactory(mode = mode, bufferSize = 256 * 1024))
                } else {
                    socketFactory(FastBufferSocketFactory(bufferSize = 256 * 1024))
                }
            }
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectionPool(sharedConnectionPool)
            .dispatcher(sharedDispatcher)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(REQUEST_TIMEOUT_SEC + 2, TimeUnit.SECONDS)
            .pingInterval(45, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(false)
            .eventListenerFactory {
                object : EventListener() {
                    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                        stats.h2TcpConnections.incrementAndGet()
                    }

                    override fun requestBodyEnd(call: Call, byteCount: Long) {
                        call.request().tag(CallCallbacks::class.java)?.onBodySent?.invoke()
                    }

                    override fun responseHeadersStart(call: Call) {
                        call.request().tag(CallCallbacks::class.java)?.onHeadersStarted?.invoke()
                    }
                }
            }
            .build()

    fun updateTlsSplitMode(mode: TlsSplitMode) {
        val resolved = if (mode.isSplitting) mode else TlsSplitMode.OFF
        if (resolved == activeSplitMode) return
        activeSplitMode = resolved
        activeClient = buildClient(resolved)
        failedUntilMs.clear()
        setupRetryAfterMs.clear()
        globalSetupRetryAfterMs = 0L
        consecutiveSetupTimeouts.set(0)
    }

    suspend fun evictIdleAndClearCooldowns() {
        failedUntilMs.clear()
        setupRetryAfterMs.clear()
        globalSetupRetryAfterMs = 0L
        consecutiveSetupTimeouts.set(0)
        withContext(ProxyDispatchers.network) {
            runCatching { sharedConnectionPool.evictAll() }
        }
    }

    /**
     * Closes idle HTTP/2 lanes (with no active media channels) during screen-off sleep
     * so OkHttp's H2 PING timer doesn't wake the radio while the phone is locked.
     */
    suspend fun closeIdleLanesForSleep() {
        val idleLanes = lanes.entries.filter { it.value.channels.isEmpty() }
        for ((host, lane) in idleLanes) {
            if (lanes.remove(host, lane)) {
                lane.close()
            }
        }
        withContext(ProxyDispatchers.network) {
            runCatching { sharedConnectionPool.evictAll() }
        }
    }

    /**
     * Background preflight warmup of HTTP/2 media lanes (kept alive by OkHttp 20s H2 PING)
     * so first photo/video uploads and downloads start with 0 ms handshake latency.
     * Only runs when TLS 443 is preferred on the current network.
     */
    fun warmup(scope: CoroutineScope, dcs: IntArray = intArrayOf(2, 4)) {
        if (closed.get() || !CfWebSocket.cfPrefersTls() || CfWebSocket.isCfInGlobalCooldown()) return
        for (dc in dcs) {
            scope.launch(ProxyDispatchers.network) {
                warmDcLane(dc)
            }
        }
    }

    private suspend fun warmDcLane(dc: Int) {
        if (closed.get() || !CfWebSocket.cfPrefersTls() || CfWebSocket.isCfInGlobalCooldown()) return
        val baseDomain = balancer.getDomainsForDc(dc).firstOrNull() ?: return
        if (CfWebSocket.cfTlsInCooldown(baseDomain)) return
        val host = "kws$dc.$baseDomain"
        val lock = hostLocks.computeIfAbsent(host) { Mutex() }
        lock.withLock {
            if (closed.get()) return
            val existing = lanes[host]
            if (existing != null && !existing.isClosed) return
            val cooldownUntil = failedUntilMs[host] ?: 0L
            if (monoMs() < cooldownUntil) return
            val candidate = HttpLane(host, nextLaneId.incrementAndGet(), activeClient, stats)
            try {
                withTimeout(SETUP_TIMEOUT_MS) {
                    candidate.preflight()
                }
                lanes[host] = candidate
                ProxyLogger.debug("CF H2 media lane pre-warmed (DC$dc, host=$host)", dcBadge = "DC${dc}m", routeBadge = "CF H2")
            } catch (_: Throwable) {
                candidate.close()
            }
        }
    }

    suspend fun open(dc: Int, label: String): HttpChannel? {
        if (closed.get() || CfWebSocket.isCfTlsBlocked()) return null
        val now = monoMs()
        if (now < globalSetupRetryAfterMs || now < (setupRetryAfterMs[dc] ?: 0L)) return null
        return try {
            withTimeout(SETUP_TIMEOUT_MS) {
                openInternal(dc, label)
            }
        } catch (_: TimeoutCancellationException) {
            val failAt = monoMs()
            setupRetryAfterMs[dc] = failAt + DOMAIN_COOLDOWN_MS
            if (consecutiveSetupTimeouts.incrementAndGet() >= 2) {
                globalSetupRetryAfterMs = failAt + GLOBAL_SETUP_COOLDOWN_MS
            }
            stats.h2Errors.incrementAndGet()
            ProxyLogger.warn(
                "[$label] H2 DC$dc setup timed out; using WS for ${DOMAIN_COOLDOWN_MS / 1000}s",
                dcBadge = "DC${dc}m",
                routeBadge = "CF H2"
            )
            null
        }
    }

    private suspend fun openInternal(dc: Int, label: String): HttpChannel? {
        if (closed.get() || CfWebSocket.isCfTlsBlocked()) return null
        if (!ProxyConstants.DC_DEFAULT_IPS.containsKey(dc)) {
            return null
        }

        for (baseDomain in balancer.getDomainsForDc(dc)) {
            if (CfWebSocket.cfTlsInCooldown(baseDomain)) continue
            val host = "kws$dc.$baseDomain"
            val lock = hostLocks.computeIfAbsent(host) { Mutex() }

            val channel = lock.withLock {
                val now = monoMs()
                if (closed.get() || CfWebSocket.isCfTlsBlocked() ||
                    now < globalSetupRetryAfterMs || now < (setupRetryAfterMs[dc] ?: 0L)
                ) return@withLock null
                var lane = lanes[host]
                val cooldownUntil = maxOf(failedUntilMs[host] ?: 0L, lane?.failedUntilMs?.get() ?: 0L)
                if (now < cooldownUntil) return@withLock null

                if (lane == null || lane.isClosed) {
                    val candidate = HttpLane(host, nextLaneId.incrementAndGet(), activeClient, stats)
                    try {
                        candidate.preflight()
                    } catch (e: CancellationException) {
                        candidate.close()
                        throw e
                    } catch (e: Exception) {
                        stats.h2Errors.incrementAndGet()
                        failedUntilMs[host] = monoMs() + DOMAIN_COOLDOWN_MS
                        ProxyLogger.warn(
                            "[$label] H2 lane=${candidate.laneId} preflight failed host=$host: ${e.message}",
                            dcBadge = "DC${dc}m",
                            routeBadge = "CF H2"
                        )
                        candidate.close()
                        return@withLock null
                    }
                    consecutiveSetupTimeouts.set(0)
                    lanes[host] = candidate
                    lane = candidate
                }

                val ch = HttpChannel(lane, nextChannelId.incrementAndGet(), label, dc, stats)
                balancer.updateDomainForDc(dc, baseDomain)
                stats.recordRoute("CF H2")
                ProxyLogger.info(
                    "[$label] DC$dc media -> CF H2 (host=$host, lane=${lane.laneId})",
                    dcBadge = "DC${dc}m",
                    routeBadge = "CF H2"
                )
                ch
            }
            if (channel != null) return channel
        }
        return null
    }

    /**
     * Flushes stale HTTP/2 connections and domain cooldowns on Wi-Fi <-> mobile switches.
     */
    suspend fun onNetworkChanged() {
        failedUntilMs.clear()
        setupRetryAfterMs.clear()
        globalSetupRetryAfterMs = 0L
        consecutiveSetupTimeouts.set(0)
        val oldLanes = lanes.values.toList()
        lanes.clear()
        oldLanes.forEach { lane ->
            lane.channels.toList().forEach { ch -> ch.close() }
            lane.close()
        }
        withContext(ProxyDispatchers.network) {
            runCatching { activeClient.dispatcher.cancelAll() }
            runCatching { sharedConnectionPool.evictAll() }
        }
    }

    suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        val activeLanes = lanes.values.toList()
        lanes.clear()
        activeLanes.forEach { lane ->
            lane.channels.toList().forEach { ch -> ch.close() }
            lane.close()
        }
        withContext(ProxyDispatchers.network) {
            runCatching { activeClient.dispatcher.cancelAll() }
            runCatching { sharedConnectionPool.evictAll() }
        }
    }

    class HttpLane(
        val host: String,
        val laneId: Int,
        private val client: OkHttpClient,
        private val stats: ProxyStats
    ) {
        val failedUntilMs = AtomicLong(0L)
        private val mtproto404Count = AtomicInteger(0)
        private val mtproto404WindowStartMs = AtomicLong(0L)
        private val closed = AtomicBoolean(false)
        val isClosed: Boolean get() = closed.get()

        internal fun recordMtProto404() {
            val now = monoMs()
            val start = mtproto404WindowStartMs.get()
            if (start == 0L || (now - start) > MTPROTO_404_BURST_WINDOW_MS) {
                mtproto404WindowStartMs.set(now)
                mtproto404Count.set(1)
            } else if (mtproto404Count.incrementAndGet() >= MTPROTO_404_BURST_THRESHOLD) {
                failedUntilMs.set(now + DOMAIN_COOLDOWN_MS)
                mtproto404Count.set(0)
                mtproto404WindowStartMs.set(now)
            }
        }

        internal val channels: MutableSet<HttpChannel> =
            Collections.newSetFromMap(ConcurrentHashMap<HttpChannel, Boolean>())

        private val capacityMutex = Mutex()
        private val capacityChanged = Channel<Unit>(Channel.CONFLATED)
        private var inflightCount = 0
        private var queuedBytes = 0

        internal fun hasCapacityLocked(length: Int): Boolean {
            return inflightCount < MAX_LANE_REQUESTS && queuedBytes + length <= MAX_LANE_BYTES
        }

        suspend fun hasCapacity(length: Int): Boolean = capacityMutex.withLock {
            hasCapacityLocked(length)
        }

        internal suspend fun reserve(length: Int, wait: Boolean): Boolean {
            val deadline = monoMs() + REQUEST_TIMEOUT_MS
            while (true) {
                capacityMutex.withLock {
                    if (closed.get()) throw IOException("H2 lane closed")
                    if (hasCapacityLocked(length)) {
                        inflightCount++
                        queuedBytes += length
                        return true
                    }
                    if (!wait) return false
                }
                val rem = deadline - monoMs()
                if (rem <= 0L) throw java.net.SocketTimeoutException("H2 lane capacity wait timed out")
                withTimeoutOrNull(minOf(rem, 250L)) {
                    capacityChanged.receive()
                }
            }
        }

        internal suspend fun release(length: Int) {
            capacityMutex.withLock {
                inflightCount = (inflightCount - 1).coerceAtLeast(0)
                queuedBytes = (queuedBytes - length).coerceAtLeast(0)
            }
            capacityChanged.trySend(Unit)
        }

        suspend fun preflight() {
            val req = Request.Builder()
                .url("https://$host/api")
                .head()
                .build()
            client.newCall(req).awaitResponse().use { resp ->
                if (resp.protocol != Protocol.HTTP_2) {
                    throw IOException("CF /api preflight negotiated ${resp.protocol}")
                }
                val code = resp.code
                if (code !in 200..299 && code != 405 && code != 501) {
                    throw IOException("CF /api preflight HTTP $code")
                }
            }
        }

        suspend fun post(
            body: ByteArray,
            onBodySent: () -> Unit,
            onHeadersStarted: () -> Unit
        ): ByteArray {
            if (closed.get()) throw IOException("H2 lane closed")
            stats.h2Requests.incrementAndGet()

            val callbacks = CallCallbacks(
                onBodySent = onBodySent,
                onHeadersStarted = onHeadersStarted
            )
            val req = Request.Builder()
                .url("https://$host/api")
                .header("Accept-Encoding", "identity")
                .tag(CallCallbacks::class.java, callbacks)
                .post(body.toRequestBody(OCTET_STREAM))
                .build()

            return try {
                client.newCall(req).awaitResponse().use { resp ->
                    onHeadersStarted()
                    if (resp.protocol != Protocol.HTTP_2) {
                        throw IOException("CF /api downgraded to ${resp.protocol}")
                    }
                    val ct = resp.header("Content-Type").orEmpty().lowercase()
                    if ("text/html" in ct) {
                        throw IOException("CF /api returned HTML HTTP ${resp.code}")
                    }
                    if (resp.code in intArrayOf(403, 404, 429, 444)) {
                        val ray = resp.header("cf-ray") ?: "-"
                        if (resp.code == 404) {
                            recordMtProto404()
                        }
                        throw MtProtoTransportError(-resp.code, "HTTP ${resp.code} cf_ray=$ray")
                    }
                    if (resp.code != 200) {
                        throw IOException("CF /api HTTP ${resp.code}")
                    }
                    val bytes = resp.body?.bytes() ?: ByteArray(0)
                    if (bytes.size > MAX_PACKET) {
                        throw IOException("H2 response exceeds packet bound: ${bytes.size}")
                    }
                    if (bytes.isNotEmpty() && bytes.size % 4 != 0) {
                        throw IOException("CF /api response not 4-byte aligned: ${bytes.size}")
                    }
                    if (bytes.size == 4) {
                        val code = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).int
                        if (code < 0) {
                            if (code == -404) {
                                recordMtProto404()
                            }
                            throw MtProtoTransportError(code, "HTTP 200 payload")
                        }
                    }
                    bytes
                }
            } catch (e: MtProtoTransportError) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failedUntilMs.set(monoMs() + DOMAIN_COOLDOWN_MS)
                throw e
            }
        }

        fun close() {
            closed.set(true)
            capacityChanged.trySend(Unit)
        }
    }

    /**
     * Exact per-connection H2 multiplexer matching `upstream/proxy/cf_h2.py::_HttpChannel`:
     * supports full idle poll replay, overdue original replay, and stalled-slot capacity rotation.
     */
    class HttpChannel(
        val lane: HttpLane,
        val channelId: Int,
        val label: String,
        val dc: Int,
        private val stats: ProxyStats,
        private val postFn: (suspend (ByteArray, () -> Unit, () -> Unit) -> ByteArray)? = null
    ) {
        internal data class ReplayEntry(
            val sentAtMs: Long,
            val body: ByteArray,
            val sequence: Long,
            var attempts: Int = 0,
            var lastAttemptMs: Long = 0L,
            var pendingReplayJob: Job? = null,
            val originals: MutableSet<Job> = LinkedHashSet(),
            var retired: Boolean = false,
            var replyPrefix24: ByteArray? = null
        ) {
            val replayed: Boolean get() = lastAttemptMs > 0L || attempts > 0
        }

        private val scope = CoroutineScope(SupervisorJob() + ProxyDispatchers.network)
        private val stateMutex = Mutex()
        private val sendMutex = Mutex()
        private val capacityChanged = Channel<Unit>(Channel.CONFLATED)
        private val recoveryWakeup = Channel<Unit>(Channel.CONFLATED)
        private val replyQueue = Channel<Result<ByteArray>>(capacity = 64)
        private val closed = AtomicBoolean(false)

        @Volatile
        var transportErrorCode: Int? = null
            private set

        private val pending = LinkedHashMap<Job, Int>()
        private val startedSince = HashMap<Job, Long>()
        private val sentSince = HashMap<Job, Long>()
        private val receivingJobs = HashSet<Job>()
        private val replayPending = HashSet<Job>()
        private val replayHistory = ArrayList<ReplayEntry>()
        private var replayAuthKey: ByteArray? = null
        private var pendingBytes = 0
        private var replyBytes = 0
        private var delivering = false
        private var requestSeq = 0L
        private var lastProgressMs = monoMs()

        private var uploadWaitPhase: String? = null
        private var uploadWaitBytes: Int = 0

        init {
            lane.channels.add(this)
        }

        internal fun markDelivering(active: Boolean) {
            scope.launch {
                stateMutex.withLock {
                    delivering = active
                    if (!active && !closed.get() && pending.isEmpty() && replyBytes == 0) {
                        recoveryWakeup.trySend(Unit)
                    }
                }
            }
        }

        private fun hasChannelCapacityLocked(length: Int): Boolean {
            return pending.size < MAX_CHANNEL_REQUESTS && pendingBytes + length <= MAX_CHANNEL_BYTES
        }

        private fun nativeBackpressureLocked(): Boolean = replyBytes > 0 || delivering

        private fun overdueOriginalLocked(entry: ReplayEntry, now: Long): Boolean {
            if (entry.retired) return true
            return entry.originals.any { job ->
                val sent = sentSince[job]
                sent != null && job !in receivingJobs && (now - sent) >= REPLAY_REQUEST_MS
            }
        }

        private fun replayLimitLocked(entry: ReplayEntry): Int {
            val isLast = replayHistory.isNotEmpty() && replayHistory.last() === entry
            return if (entry.originals.isNotEmpty() || entry.retired || isLast) REPLAY_MAX_ATTEMPTS else 0
        }

        internal fun replayBlockerLocked(entry: ReplayEntry, now: Long): String? {
            val age = now - entry.sentAtMs
            if (age < 0L || age > REPLAY_MAX_AGE_MS) return "expired"
            if (entry.attempts >= replayLimitLocked(entry)) return "budget-used"
            if (nativeBackpressureLocked()) return "native-backpressure"
            if (entry.originals.any { it in receivingJobs }) return "original-body"
            if (entry.pendingReplayJob != null && entry.pendingReplayJob in receivingJobs) return "replay-body"
            if (entry.replayed && (now - entry.lastAttemptMs) < REPLAY_RETRY_MS) return "backoff"
            if (overdueOriginalLocked(entry, now)) return null
            val isLast = replayHistory.isNotEmpty() && replayHistory.last() === entry
            val hasOtherPending = pending.keys.any { it !== entry.pendingReplayJob }
            if (!isLast || hasOtherPending) return "receiver-active"
            if (entry.replayed && (now - lastProgressMs) < REPLAY_IDLE_MS) return "idle-wait"
            return null
        }

        private fun capacityCandidateLocked(now: Long): Pair<Job, ReplayEntry?>? {
            val candidates = sentSince.entries
                .sortedWith(compareBy<Map.Entry<Job, Long>>({ it.key !in replayPending }, { it.value }))
            for ((job, sent) in candidates) {
                if (!job.isActive || job in receivingJobs || (now - sent) < REPLAY_REQUEST_MS) continue
                if (job in replayPending) return job to null
                val entry = replayHistory.firstOrNull { job in it.originals }
                if (entry != null && (now - entry.sentAtMs) <= REPLAY_MAX_AGE_MS) {
                    return job to entry
                }
                // Large (> 128 KB) media upload chunks are not stored in replayHistory,
                // yet if their POST stalls awaiting a server ACK we MUST rotate them out
                // so they cannot permanently lock the channel's upload capacity.
                if (entry == null && (now - sent) >= UPLOAD_ACK_ROTATE_MS) {
                    return job to null
                }
            }
            // Also evict any upload stream hung before requestBodyEnd (stalled TCP/H2 write)
            val stalledWrite = startedSince.entries
                .sortedBy { it.value }
                .firstOrNull { (job, started) ->
                    job.isActive && job !in receivingJobs && job !in sentSince &&
                        (now - started) >= UPLOAD_BODY_STALL_MS
                }
            if (stalledWrite != null) {
                return stalledWrite.key to null
            }
            return null
        }

        private suspend fun makeUploadRoom(now: Long) {
            if (closed.get()) return
            val (phase, neededBytes) = stateMutex.withLock { uploadWaitPhase to uploadWaitBytes }
            if (phase == null) return

            val targetChannels: List<HttpChannel> = when (phase) {
                "channel-capacity" -> {
                    val hasRoom = stateMutex.withLock { hasChannelCapacityLocked(neededBytes) }
                    if (hasRoom) return
                    listOf(this)
                }
                "lane-capacity" -> {
                    if (lane.hasCapacity(neededBytes)) return
                    lane.channels.toList()
                }
                else -> return
            }

            for (ch in targetChannels) {
                val victimJob: Job? = ch.stateMutex.withLock {
                    val found = ch.capacityCandidateLocked(now) ?: return@withLock null
                    val (job, entry) = found
                    ch.sentSince.remove(job)
                    if (entry != null) {
                        entry.retired = true
                    }
                    job
                }
                if (victimJob != null) {
                    ProxyLogger.debug(
                        "[$label] H2 capacity rotation freeing stalled request on channel=${ch.channelId}",
                        dcBadge = "DC${dc}m",
                        routeBadge = "CF H2"
                    )
                    victimJob.cancel()
                    victimJob.join()
                    return
                }
            }
        }

        suspend fun send(body: ByteArray, quick: Boolean = false, replay: Boolean = false): Boolean {
            if (closed.get()) throw IOException("H2 channel closed")
            if (replay && sendMutex.isLocked) return false

            if (!replay) {
                stateMutex.withLock {
                    uploadWaitPhase = "send-lock"
                    uploadWaitBytes = body.size
                }
            }
            return try {
                sendMutex.withLock {
                    sendInternal(body, replay)
                }
            } finally {
                if (!replay) {
                    stateMutex.withLock {
                        uploadWaitPhase = null
                        uploadWaitBytes = 0
                    }
                }
            }
        }

        private suspend fun sendInternal(body: ByteArray, replay: Boolean): Boolean {
            val deadline = monoMs() + REQUEST_TIMEOUT_MS
            while (true) {
                val ready = stateMutex.withLock {
                    if (closed.get()) throw IOException("H2 channel closed")
                    if (hasChannelCapacityLocked(body.size)) {
                        true
                    } else if (replay) {
                        return false
                    } else {
                        uploadWaitPhase = "channel-capacity"
                        false
                    }
                }
                if (ready) break
                val rem = deadline - monoMs()
                if (rem <= 0L) throw java.net.SocketTimeoutException("H2 channel capacity wait timed out")
                withTimeoutOrNull(minOf(rem, 250L)) { capacityChanged.receive() }
            }

            if (!replay) {
                stateMutex.withLock { uploadWaitPhase = "lane-capacity" }
            }
            if (!lane.reserve(body.size, wait = !replay)) {
                return false
            }

            if (closed.get()) {
                lane.release(body.size)
                throw IOException("H2 channel closed")
            }

            val now = monoMs()
            var reservedEntry: ReplayEntry? = null
            val shouldProceed = stateMutex.withLock {
                if (closed.get()) return@withLock false
                if (replay) {
                    val found = findPacketLocked(body)
                    if (found == null || found.pendingReplayJob != null || replayBlockerLocked(found, now) != null) {
                        return@withLock false
                    }
                    reservedEntry = found
                } else {
                    requestSeq++
                    reservedEntry = rememberPacketLocked(body, now, requestSeq)
                }
                true
            }

            if (!shouldProceed) {
                lane.release(body.size)
                return false
            }

            stats.bytesUp.addAndGet(body.size.toLong())
            val entry = reservedEntry
            lateinit var reqJob: Job
            reqJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                runRequest(reqJob, body, replay, entry)
            }

            stateMutex.withLock {
                pending[reqJob] = body.size
                startedSince[reqJob] = now
                pendingBytes += body.size
                if (!replay && entry != null) {
                    entry.originals.add(reqJob)
                    trimHistoryLocked(now)
                }
                if (replay && entry != null) {
                    replayPending.add(reqJob)
                    entry.attempts++
                    entry.lastAttemptMs = now
                    entry.pendingReplayJob = reqJob
                }
            }
            reqJob.start()
            return true
        }

        private suspend fun runRequest(job: Job, body: ByteArray, replay: Boolean, entry: ReplayEntry?) {
            try {
                val onBodySent: () -> Unit = {
                    scope.launch {
                        stateMutex.withLock {
                            if (job in pending) {
                                sentSince[job] = monoMs()
                            }
                        }
                    }
                }
                val onHeadersStarted: () -> Unit = {
                    scope.launch {
                        stateMutex.withLock {
                            if (job in pending) {
                                receivingJobs.add(job)
                                lastProgressMs = monoMs()
                            }
                        }
                    }
                }

                val reply = if (postFn != null) {
                    postFn.invoke(body, onBodySent, onHeadersStarted)
                } else {
                    lane.post(body, onBodySent, onHeadersStarted)
                }

                val now = monoMs()
                var enqueueReply = false
                stateMutex.withLock {
                    lastProgressMs = now
                    if (reply.isNotEmpty() && !closed.get()) {
                        val prefix = if (reply.size >= 24) reply.copyOfRange(0, 24) else reply
                        val duplicate = entry?.replyPrefix24?.contentEquals(prefix) == true
                        if (!duplicate) {
                            entry?.replyPrefix24 = prefix
                            entry?.attempts = 0
                            replyBytes += reply.size
                            enqueueReply = true
                        }
                    }
                }
                if (enqueueReply) {
                    replyQueue.send(Result.success(reply))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: MtProtoTransportError) {
                stats.h2Errors.incrementAndGet()
                transportErrorCode = e.code
                ProxyLogger.warn(
                    "[$label] H2 channel=$channelId host=${lane.host} MTProto error=${e.code}",
                    dcBadge = "DC${dc}m",
                    routeBadge = "CF H2"
                )
                failChannel(e)
            } catch (e: Exception) {
                stats.h2Errors.incrementAndGet()
                if (!closed.get()) {
                    ProxyLogger.warn(
                        "[$label] H2 channel=$channelId request failed: ${e.message}",
                        dcBadge = "DC${dc}m",
                        routeBadge = "CF H2"
                    )
                }
                failChannel(e)
            } finally {
                finishRequest(job, entry)
            }
        }

        private suspend fun finishRequest(job: Job, entry: ReplayEntry?) {
            val length = stateMutex.withLock {
                val len = pending.remove(job) ?: return
                pendingBytes = (pendingBytes - len).coerceAtLeast(0)
                startedSince.remove(job)
                sentSince.remove(job)
                receivingJobs.remove(job)
                replayPending.remove(job)
                val target = entry ?: replayHistory.firstOrNull { job in it.originals || it.pendingReplayJob === job }
                if (target != null) {
                    target.originals.remove(job)
                    if (target.pendingReplayJob === job) {
                        target.pendingReplayJob = null
                    }
                }
                if (!closed.get() && pending.isEmpty() && !nativeBackpressureLocked()) {
                    recoveryWakeup.trySend(Unit)
                }
                len
            }
            lane.release(length)
            capacityChanged.trySend(Unit)
        }

        suspend fun receive(): ByteArray {
            val res = replyQueue.receive()
            val bytes = res.getOrThrow()
            stateMutex.withLock {
                replyBytes = (replyBytes - bytes.size).coerceAtLeast(0)
                if (!closed.get() && pending.isEmpty() && !nativeBackpressureLocked()) {
                    recoveryWakeup.trySend(Unit)
                }
            }
            return bytes
        }

        suspend fun recoverLoop() {
            while (!closed.get() && scope.isActive) {
                withTimeoutOrNull(REPLAY_CHECK_MS) {
                    recoveryWakeup.receive()
                }
                val now = monoMs()
                makeUploadRoom(now)

                val action = stateMutex.withLock {
                    if (closed.get() || nativeBackpressureLocked()) return@withLock null
                    val sorted = replayHistory.sortedWith(
                        compareBy<ReplayEntry>(
                            { !overdueOriginalLocked(it, now) },
                            { if (overdueOriginalLocked(it, now)) it.sequence else -it.sequence }
                        )
                    )
                    for (entry in sorted) {
                        if (replayBlockerLocked(entry, now) != null) continue
                        var replaceJob = entry.pendingReplayJob
                        if (replaceJob == null && replayPending.size >= MAX_CHANNEL_REPLAYS) {
                            replaceJob = pending.keys.firstOrNull { it in replayPending && it !in receivingJobs }
                                ?: continue
                        }
                        if (replaceJob != null) {
                            val sent = sentSince[replaceJob]
                            if (replaceJob in receivingJobs || sent == null || (now - sent) < REPLAY_SLOT_MS) {
                                continue
                            }
                            return@withLock replaceJob to entry.body
                        }
                        return@withLock null to entry.body
                    }
                    null
                }

                if (action != null) {
                    val (jobToCancel, bodyToReplay) = action
                    if (jobToCancel != null) {
                        jobToCancel.cancel()
                        jobToCancel.join()
                    }
                    runCatching { send(bodyToReplay, quick = false, replay = true) }
                }
            }
        }

        private fun rememberPacketLocked(body: ByteArray, now: Long, seq: Long): ReplayEntry? {
            if (body.size < 8 || body.size > REPLAY_HISTORY_BYTES) return null
            val key = body.copyOfRange(0, 8)
            if (key.all { it == 0.toByte() }) return null
            if (replayAuthKey == null || !replayAuthKey!!.contentEquals(key)) {
                replayHistory.clear()
                replayAuthKey = key
            }
            val existing = findPacketLocked(body)
            if (existing != null) return existing
            val entry = ReplayEntry(now, body, seq)
            replayHistory.add(entry)
            return entry
        }

        private fun findPacketLocked(body: ByteArray): ReplayEntry? {
            return replayHistory.firstOrNull { it.body.contentEquals(body) }
        }

        private fun trimHistoryLocked(now: Long) {
            var retainedBytes = replayHistory.sumOf { it.body.size }
            while (replayHistory.size > REPLAY_HISTORY_PACKETS || retainedBytes > REPLAY_HISTORY_BYTES) {
                val victim = replayHistory.firstOrNull { entry ->
                    entry.originals.isEmpty() &&
                        !(entry.retired && entry.attempts < REPLAY_MAX_ATTEMPTS && (now - entry.sentAtMs) <= REPLAY_MAX_AGE_MS)
                } ?: replayHistory.first()
                replayHistory.remove(victim)
                retainedBytes -= victim.body.size
            }
        }

        private fun failChannel(error: Exception) {
            if (closed.compareAndSet(false, true)) {
                recoveryWakeup.trySend(Unit)
                capacityChanged.trySend(Unit)
                replyQueue.trySend(Result.failure(error))
                replyQueue.close()
            }
        }

        suspend fun close() {
            closed.set(true)
            recoveryWakeup.trySend(Unit)
            capacityChanged.trySend(Unit)
            replyQueue.close()
            val activeJobs = stateMutex.withLock { pending.keys.toList() }
            activeJobs.forEach { it.cancel() }
            activeJobs.forEach { runCatching { it.join() } }
            lane.channels.remove(this)
            scope.cancel()
        }
    }
}

private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) {
                cont.resume(response)
            } else {
                response.close()
            }
        }
    })
}
