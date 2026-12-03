package com.requiemsystems.tgwsproxy.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.math.pow

class TgWsProxyServer(val config: ProxyConfig) {

    companion object {
        private const val LISTENER_CHECK_INTERVAL_MS = 5_000L
        private const val LISTENER_RESTART_DELAY_MS = 1_000L
        private const val BAD_HANDSHAKE_DRAIN_TIMEOUT_MS = 10_000L
        private const val BAD_HANDSHAKE_DRAIN_LIMIT = 64 * 1024
        private const val TCP_BACKOFF_INITIAL_MS = 30_000L
        private const val TCP_BACKOFF_MAX_MS = 3_600_000L
        private const val HAPPY_EYEBALLS_DELAY_MS = 1_800L
    }

    private sealed interface FallbackWinner {
        data class CfWs(val ws: RawWebSocket, val domain: String) : FallbackWinner
        data class DirectTcp(val socket: Socket) : FallbackWinner
    }

    val stats = ProxyStats()
    private val balancer = CfBalancer()
    private val domainManager = CfDomainManager(balancer, config.cacheDir)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wsPool: WsPool? = null
    private var cfWorkerPool: CfWorkerPool? = null
    private var cfWsPool: CfWsPool? = null
    private var cfH2Pool: CfH2Pool? = null

    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var stopping = false
    private var acceptJob: Job? = null
    private var statsJob: Job? = null

    private val activeClientSockets: MutableSet<Socket> =
        Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    private val tcpFailures = ConcurrentHashMap<Pair<String, Int>, Int>()
    private val tcpRetryAfterMs = ConcurrentHashMap<Pair<String, Int>, Long>()
    private val tcpConnecting: MutableSet<Pair<String, Int>> =
        Collections.newSetFromMap(ConcurrentHashMap<Pair<String, Int>, Boolean>())

    private fun monoMs(): Long = System.nanoTime() / 1_000_000L

    suspend fun start() = withContext(Dispatchers.IO) {
        ProxyLogger.verbose.set(config.verbose)
        stats.reset()
        tcpFailures.clear()
        tcpRetryAfterMs.clear()
        tcpConnecting.clear()
        CfWebSocket.resetTimeouts()

        val secretBytes = hexToBytes(config.secret)

        FakeTls.profiledAppDataLen = null
        if (config.fakeTlsDomain.isNotBlank()) {
            val len = FakeTls.probeAppDataLen(config.fakeTlsDomain.trim())
            FakeTls.profiledAppDataLen = len
            if (len != null) {
                ProxyLogger.info("Fake TLS profile: first encrypted record $len bytes", routeBadge = "FakeTLS")
            } else {
                ProxyLogger.warn("Fake TLS profile unavailable, using 64..160B record sizes", routeBadge = "FakeTLS")
            }
        }

        val listener = bindServerSocket()
        serverSocket = listener

        val wp = WsPool(scope, config, stats)
        val cwp = CfWorkerPool(scope, config, stats)
        val cwsp = if (config.fallbackCfProxy) CfWsPool(scope, config, balancer, stats) else null
        val h2p = if (config.h2Enabled) CfH2Pool(balancer, stats, tlsSplit = config.cfTlsSplit) else null
        wsPool = wp
        cfWorkerPool = cwp
        cfWsPool = cwsp
        cfH2Pool = h2p

        domainManager.start(scope, config.cfProxyUserDomains)

        ProxyLogger.info(
            "TG WS Proxy v${ProxyConstants.CORE_UPSTREAM_VERSION} запущен на ${config.host}:${config.port}",
            essential = true
        )
        for (dc in config.dcRedirects.keys.sorted()) {
            val ip = config.dcRedirects[dc] ?: continue
            val tag = if (dc < 0) "DC${-dc}m" else "DC$dc"
            ProxyLogger.info("Прямой WS маршрут $tag -> $ip", dcBadge = tag, routeBadge = "WS Pool")
        }
        if (config.fallbackCfProxy) {
            val cfDesc = if (config.cfProxyUserDomains.isNotEmpty()) {
                config.cfProxyUserDomains.joinToString(", ")
            } else {
                "auto (${ProxyConstants.CFPROXY_DEFAULT_DOMAINS.size} domains)"
            }
            val h2Desc = if (h2p != null) " + H2 media" else ""
            val splitDesc = if (config.cfTlsSplit) " + TLS Split" else ""
            ProxyLogger.info("Cloudflare fallback включён: $cfDesc$h2Desc$splitDesc", routeBadge = "CF WS", essential = true)
        }
        if (config.cfProxyWorkerDomains.isNotEmpty()) {
            ProxyLogger.info(
                "CF Worker включён (${config.cfProxyWorkerDomains.size} domain(s))",
                routeBadge = "Worker",
                essential = true
            )
        }
        if (config.fakeTlsDomain.isNotBlank()) {
            ProxyLogger.info("Fake TLS (ee-secret) включён: ${config.fakeTlsDomain}", routeBadge = "FakeTLS", essential = true)
        }

        scope.launch {
            wp.warmup()
            cwp.warmup()
        }

        statsJob = scope.launch {
            while (isActive && !stopping) {
                delay(60_000L)
                if (!stopping) {
                    ProxyLogger.info("stats: ${stats.summary()}")
                }
            }
        }

        acceptJob = scope.launch {
            runAcceptAndWatchdogLoop(secretBytes)
        }
    }

    /**
     * Called on Android Wi-Fi <-> Mobile network switch to avoid hung pools & stale cooldowns.
     */
    suspend fun onNetworkChanged() {
        if (stopping) return
        ProxyLogger.info("Смена сети: сброс пулов и кулдаунов маршрутов...", essential = true)
        DnsResolver.clearCache()
        CfWebSocket.resetTimeouts()
        tcpFailures.clear()
        tcpRetryAfterMs.clear()
        cfH2Pool?.onNetworkChanged()
        cfWsPool?.reset()
        wsPool?.resetAndWarmup()
        cfWorkerPool?.resetAndWarmup()
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        if (stopping) return@withContext
        stopping = true
        ProxyLogger.info("Остановка прокси-сервера...", essential = true)

        runCatching { serverSocket?.close() }
        serverSocket = null

        domainManager.stop()
        statsJob?.cancel()
        acceptJob?.cancelAndJoin()

        val clients = activeClientSockets.toList()
        activeClientSockets.clear()
        clients.forEach { runCatching { it.close() } }

        wsPool?.close()
        cfWorkerPool?.close()
        cfWsPool?.close()
        cfH2Pool?.close()
        wsPool = null
        cfWorkerPool = null
        cfWsPool = null
        cfH2Pool = null

        scope.cancel()
        ProxyLogger.info("Прокси остановлен", essential = true)
    }

    private fun bindServerSocket(): ServerSocket {
        return ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName(config.host), config.port), 128)
        }
    }

    private suspend fun runAcceptAndWatchdogLoop(secretBytes: ByteArray) = coroutineScope {
        val watchdog = launch {
            while (isActive && !stopping) {
                delay(LISTENER_CHECK_INTERVAL_MS)
                val srv = serverSocket
                if (!stopping && (srv == null || srv.isClosed || !srv.isBound)) {
                    ProxyLogger.warn("Listening socket died, restarting server on ${config.host}:${config.port}")
                    delay(LISTENER_RESTART_DELAY_MS)
                    runCatching {
                        serverSocket = bindServerSocket()
                        ProxyLogger.info("Server restored on ${config.host}:${config.port}", essential = true)
                    }.onFailure { e ->
                        ProxyLogger.error("Failed to restore listening socket", e)
                    }
                }
            }
        }

        try {
            while (isActive && !stopping) {
                val srv = serverSocket
                if (srv == null || srv.isClosed) {
                    delay(250L)
                    continue
                }
                val client = try {
                    withContext(Dispatchers.IO) { srv.accept() }
                } catch (e: IOException) {
                    if (stopping) break
                    delay(200L)
                    continue
                }

                activeClientSockets.add(client)
                scope.launch {
                    try {
                        handleClient(client, secretBytes)
                    } finally {
                        activeClientSockets.remove(client)
                        runCatching { client.close() }
                    }
                }
            }
        } finally {
            watchdog.cancel()
        }
    }

    private suspend fun readClientInit(
        socket: Socket,
        secretBytes: ByteArray,
        initialLabel: String
    ): Pair<ByteArray, ClientStream>? = withContext(Dispatchers.IO) {
        var label = initialLabel
        val rawIn = socket.getInputStream()

        if (config.proxyProtocol) {
            val line = withTimeout(10_000L) { readAsciiLine(rawIn, 128) } ?: return@withContext null
            val text = line.trim()
            if (text.startsWith("PROXY ")) {
                val parts = text.split(Regex("\\s+"))
                if (parts.size >= 6) {
                    label = "${parts[2]}:${parts[4]}"
                }
            }
        }

        val firstByteArr = ByteArray(1)
        val n = withTimeout(10_000L) { rawIn.read(firstByteArr) }
        if (n <= 0) return@withContext null
        val firstByte = firstByteArr[0]
        val masking = config.fakeTlsDomain.trim()

        if (masking.isNotEmpty()) {
            if ((firstByte.toInt() and 0xFF) == FakeTls.TLS_RECORD_HANDSHAKE) {
                val tlsStream = FakeTls.handleServerHandshake(socket, firstByte, secretBytes, masking, label)
                    ?: return@withContext null
                val handshake = withTimeout(10_000L) {
                    tlsStream.readExactly(ProxyConstants.HANDSHAKE_LEN)
                }
                return@withContext handshake to tlsStream
            } else {
                val redirect = "HTTP/1.1 301 Moved Permanently\r\n" +
                    "Location: https://$masking/\r\n" +
                    "Content-Length: 0\r\n" +
                    "Connection: close\r\n\r\n"
                runCatching {
                    socket.getOutputStream().write(redirect.toByteArray(Charsets.US_ASCII))
                    socket.getOutputStream().flush()
                }
                return@withContext null
            }
        }

        val stream = PlainClientStream(socket, label, maxOf(65536, config.bufferSize))
        val rest = withTimeout(10_000L) {
            stream.readExactly(ProxyConstants.HANDSHAKE_LEN - 1)
        }
        val handshake = ByteArray(ProxyConstants.HANDSHAKE_LEN)
        handshake[0] = firstByte
        System.arraycopy(rest, 0, handshake, 1, rest.size)
        handshake to stream
    }

    private suspend fun drainBadHandshake(stream: ClientStream) {
        var remaining = BAD_HANDSHAKE_DRAIN_LIMIT
        val buf = ByteArray(4096)
        while (remaining > 0) {
            val n = stream.read(buf, 0, min(buf.size, remaining))
            if (n <= 0) break
            remaining -= n
        }
    }

    private suspend fun handleClient(socket: Socket, secretBytes: ByteArray) {
        stats.connectionsTotal.incrementAndGet()
        stats.connectionsActive.incrementAndGet()

        val peerAddr = socket.inetAddress?.hostAddress ?: "127.0.0.1"
        val initialLabel = "$peerAddr:${socket.port}"
        RawWebSocket.configureSocket(socket, config.bufferSize, soTimeoutMs = 0)

        try {
            val initPair = try {
                readClientInit(socket, secretBytes, initialLabel)
            } catch (_: EOFException) {
                return
            } catch (e: Exception) {
                ProxyLogger.debug("[$initialLabel] Client disconnected before handshake: ${e.message}")
                return
            } ?: return

            val (handshake, clientStream) = initPair
            val label = clientStream.label

            val hs = MtProtoCrypto.tryHandshake(handshake, secretBytes)
            if (hs == null) {
                stats.connectionsBad.incrementAndGet()
                ProxyLogger.warn("[$label] Неверный MTProto handshake (несовпадающий секрет или протокол)")
                runCatching {
                    withTimeout(BAD_HANDSHAKE_DRAIN_TIMEOUT_MS) {
                        drainBadHandshake(clientStream)
                    }
                }
                return
            }

            var dc = hs.dcId
            val isMedia = hs.isMedia
            val isTestDc = config.forceTestDc || dc >= 10000
            if (dc >= 10000) {
                ProxyLogger.info("[$label] Test DC$dc -> DC${dc - 10000}", dcBadge = "DC${dc - 10000}t")
                dc -= 10000
            }

            val dcIdx = if (isMedia) -dc else dc
            val mediaTag = if (isMedia) " media" else ""
            val dcBadge = "DC$dc${if (isTestDc) "t" else ""}${if (isMedia) "m" else ""}"

            ProxyLogger.debug(
                "[$label] Handshake OK: DC$dc$mediaTag proto=0x${"%08X".format(hs.protoInt)}",
                dcBadge = dcBadge
            )

            val relayInit = MtProtoCrypto.generateRelayInit(hs.protoTag, dcIdx)
            val ctx = MtProtoCrypto.buildCryptoCtx(hs.clientDecPrekeyIv, secretBytes, relayInit)

            val ws = wsPool?.get(dc, isMedia, isTestDc)
            if (ws == null) {
                val splitterFb = runCatching { MsgSplitter(hs.protoInt) }.getOrNull()
                val ok = doFallback(
                    clientStream = clientStream,
                    relayInit = relayInit,
                    label = label,
                    dc = dc,
                    dcBadge = dcBadge,
                    isTestDc = isTestDc,
                    isMedia = isMedia,
                    mediaTag = mediaTag,
                    ctx = ctx,
                    splitter = splitterFb,
                    protoTag = hs.protoTag
                )
                if (!ok) {
                    stats.routeFailures.incrementAndGet()
                    ProxyLogger.warn("[$label] DC$dc$mediaTag: все маршруты недоступны", dcBadge = dcBadge)
                }
                return
            }

            ProxyLogger.info("[$label] DC$dc$mediaTag -> WS Pool", dcBadge = dcBadge, routeBadge = "WS Pool")
            stats.connectionsWs.incrementAndGet()
            stats.recordRoute("WS Pool")

            val splitter = runCatching { MsgSplitter(hs.protoInt) }.getOrNull()
            ws.sendInit(relayInit)
            bridgeWsReencrypt(
                clientStream = clientStream,
                ws = ws,
                label = label,
                ctx = ctx,
                dcBadge = dcBadge,
                routeBadge = "WS Pool",
                splitter = splitter
            )
        } catch (_: CancellationException) {
        } catch (_: EOFException) {
        } catch (e: IOException) {
            if (!stopping) {
                ProxyLogger.debug("[$initialLabel] Connection ended: ${e.message}")
            }
        } catch (e: Exception) {
            if (!stopping) {
                ProxyLogger.error("[$initialLabel] Ошибка обработки соединения", e)
            }
        } finally {
            stats.connectionsActive.decrementAndGet()
            runCatching { socket.close() }
        }
    }

    private suspend fun doFallback(
        clientStream: ClientStream,
        relayInit: ByteArray,
        label: String,
        dc: Int,
        dcBadge: String,
        isTestDc: Boolean,
        isMedia: Boolean,
        mediaTag: String,
        ctx: CryptoCtx,
        splitter: MsgSplitter?,
        protoTag: ByteArray
    ): Boolean {
        val ipTable = if (isTestDc) ProxyConstants.DC_TEST_IPS else ProxyConstants.DC_DEFAULT_IPS
        val fallbackDst = ipTable[dc]
        val useCf = config.fallbackCfProxy && !isTestDc
        val workerDomains = config.cfProxyWorkerDomains

        if (workerDomains.isNotEmpty() && fallbackDst != null) {
            if (cfWorkerFallback(clientStream, relayInit, label, dc, dcBadge, isTestDc, mediaTag, fallbackDst, ctx)) {
                return true
            }
        }

        if (useCf) {
            // If CF failed repeatedly on this network, try direct TCP first without stalling on CF
            if (CfWebSocket.isCfInGlobalCooldown() && fallbackDst != null) {
                if (tcpFallback(clientStream, fallbackDst, 443, relayInit, label, dcBadge, ctx)) {
                    return true
                }
            }

            val h2 = cfH2Pool
            if (isMedia && h2 != null && !CfWebSocket.isCfInGlobalCooldown() && CfWebSocket.cfPrefersTls()) {
                val channel = h2.open(dc, label)
                if (channel != null) {
                    CfWebSocket.recordCfSuccess()
                    stats.connectionsH2.incrementAndGet()
                    stats.connectionsCfProxy.incrementAndGet()
                    stats.recordRoute("CF H2")
                    CfH2Pool.bridgeH2(clientStream, channel, ctx, protoTag, stats)
                    return true
                }
            }

            // Fast path: pre-warmed CF WS socket ready immediately (0 ms)
            val pooled = cfWsPool?.get(dc)
            if (pooled != null) {
                if (bridgeConnectedCfWs(clientStream, pooled.first, pooled.second, true, relayInit, label, dc, dcBadge, mediaTag, ctx, splitter)) {
                    return true
                }
            }

            // Happy Eyeballs: start CF WS immediately, and if CF doesn't connect within 1.8s (or fails early),
            // race direct TCP in parallel so networks blocking CF connect smoothly without a 20s hang.
            if (fallbackDst != null && !CfWebSocket.isCfInGlobalCooldown()) {
                val winner = raceCfAndTcp(dc, fallbackDst, label, dcBadge)
                if (winner != null) {
                    return when (winner) {
                        is FallbackWinner.CfWs -> {
                            CfWebSocket.recordCfSuccess()
                            bridgeConnectedCfWs(clientStream, winner.ws, winner.domain, false, relayInit, label, dc, dcBadge, mediaTag, ctx, splitter)
                        }
                        is FallbackWinner.DirectTcp -> {
                            bridgeConnectedTcp(clientStream, winner.socket, fallbackDst, 443, relayInit, label, dcBadge, ctx)
                        }
                    }
                }
                CfWebSocket.recordCfFailure()
                return false
            }

            if (cfProxyFallback(clientStream, relayInit, label, dc, dcBadge, mediaTag, ctx, splitter)) {
                return true
            }
            CfWebSocket.recordCfFailure()
        }

        if (fallbackDst != null) {
            if (tcpFallback(clientStream, fallbackDst, 443, relayInit, label, dcBadge, ctx)) {
                return true
            }
        }

        return false
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun raceCfAndTcp(
        dc: Int,
        fallbackDst: String,
        label: String,
        dcBadge: String
    ): FallbackWinner? = coroutineScope {
        val secure = !config.disableSecure
        val candidates = balancer.getDomainsForDc(dc).map { base -> base to "kws$dc.$base" }
        val cfFailedEarly = CompletableDeferred<Unit>()

        val cfDeferred = async(Dispatchers.IO) {
            if (candidates.isEmpty()) {
                cfFailedEarly.complete(Unit)
                return@async null
            }
            val res = CfWebSocket.connectCfDomains(
                candidates = candidates,
                label = label,
                dcBadge = dcBadge,
                secure = secure,
                path = ProxyConstants.WS_PATH,
                timeoutMs = 8_000L,
                bufferSize = config.bufferSize,
                splitClientHello = config.cfTlsSplit
            )
            if (res == null) {
                cfFailedEarly.complete(Unit)
                null
            } else {
                FallbackWinner.CfWs(res.first, res.second)
            }
        }

        val tcpDeferred = async(Dispatchers.IO) {
            withTimeoutOrNull(HAPPY_EYEBALLS_DELAY_MS) {
                cfFailedEarly.await()
            }
            val sock = openDirectTcpSocket(fallbackDst, 443, label, dcBadge) ?: return@async null
            FallbackWinner.DirectTcp(sock)
        }

        fun closeWinner(w: FallbackWinner?) {
            when (w) {
                is FallbackWinner.CfWs -> w.ws.closeNow()
                is FallbackWinner.DirectTcp -> runCatching { w.socket.close() }
                null -> Unit
            }
        }

        val firstPair = select<Pair<Boolean, FallbackWinner?>> {
            cfDeferred.onAwait { true to it }
            tcpDeferred.onAwait { false to it }
        }
        val (cfFinishedFirst, firstResult) = firstPair
        val otherDeferred = if (cfFinishedFirst) tcpDeferred else cfDeferred

        if (firstResult != null) {
            if (firstResult is FallbackWinner.DirectTcp) {
                CfWebSocket.recordCfFailure()
            }
            otherDeferred.cancel()
            otherDeferred.invokeOnCompletion {
                if (!otherDeferred.isCancelled) {
                    runCatching { closeWinner(otherDeferred.getCompleted()) }
                }
            }
            return@coroutineScope firstResult
        }

        otherDeferred.await()
    }

    private suspend fun bridgeConnectedCfWs(
        clientStream: ClientStream,
        ws: RawWebSocket,
        chosenDomain: String,
        wasPooled: Boolean,
        relayInit: ByteArray,
        label: String,
        dc: Int,
        dcBadge: String,
        mediaTag: String,
        ctx: CryptoCtx,
        splitter: MsgSplitter?
    ): Boolean {
        if (wasPooled) {
            ProxyLogger.info("[$label] DC$dc$mediaTag -> CF WS pool ($chosenDomain)", dcBadge = dcBadge, routeBadge = "CF WS")
        } else {
            if (chosenDomain.isNotEmpty() && balancer.updateDomainForDc(dc, chosenDomain)) {
                ProxyLogger.info("[$label] Активный CF домен для DC$dc -> $chosenDomain", dcBadge = dcBadge, routeBadge = "CF WS")
            } else {
                ProxyLogger.info("[$label] DC$dc$mediaTag -> CF WS ($chosenDomain)", dcBadge = dcBadge, routeBadge = "CF WS")
            }
            cfWsPool?.warmDc(dc)
        }

        return try {
            stats.connectionsCfProxy.incrementAndGet()
            stats.recordRoute("CF WS")
            ws.sendInit(relayInit)
            bridgeWsReencrypt(
                clientStream = clientStream,
                ws = ws,
                label = label,
                ctx = ctx,
                dcBadge = dcBadge,
                routeBadge = "CF WS",
                splitter = splitter
            )
            true
        } catch (e: Exception) {
            runCatching { ws.close() }
            ProxyLogger.warn("[$label] CF WS init failed: ${e.message}", dcBadge = dcBadge, routeBadge = "CF WS")
            false
        }
    }

    private suspend fun openDirectTcpSocket(
        dst: String,
        port: Int,
        label: String,
        dcBadge: String
    ): Socket? = withContext(Dispatchers.IO) {
        val key = dst to port
        val now = monoMs()
        if (key in tcpConnecting || now < (tcpRetryAfterMs[key] ?: 0L)) {
            ProxyLogger.debug("[$label] TCP fallback to $dst:$port skipped (backoff)", dcBadge = dcBadge, routeBadge = "TCP")
            return@withContext null
        }

        if (!tcpConnecting.add(key)) return@withContext null
        try {
            val sock = Socket()
            RawWebSocket.configureSocket(sock, config.bufferSize, soTimeoutMs = 6_000)
            try {
                sock.connect(InetSocketAddress(dst, port), 6_000)
                sock.soTimeout = 0
                tcpFailures.remove(key)
                tcpRetryAfterMs.remove(key)
                sock
            } catch (e: Exception) {
                runCatching { sock.close() }
                val failures = (tcpFailures[key] ?: 0) + 1
                tcpFailures[key] = failures
                val delayMs = min(
                    (TCP_BACKOFF_INITIAL_MS * 2.0.pow(min(failures - 1, 7))).toLong(),
                    TCP_BACKOFF_MAX_MS
                )
                tcpRetryAfterMs[key] = monoMs() + delayMs
                ProxyLogger.warn(
                    "[$label] TCP fallback $dst:$port failed: ${e.message}; retry in ${delayMs / 1000}s",
                    dcBadge = dcBadge,
                    routeBadge = "TCP"
                )
                null
            }
        } finally {
            tcpConnecting.remove(key)
        }
    }

    private suspend fun bridgeConnectedTcp(
        clientStream: ClientStream,
        remote: Socket,
        dst: String,
        port: Int,
        relayInit: ByteArray,
        label: String,
        dcBadge: String,
        ctx: CryptoCtx
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            ProxyLogger.info("[$label] $dcBadge -> TCP fallback ($dst:$port)", dcBadge = dcBadge, routeBadge = "TCP")
            remote.getOutputStream().write(relayInit)
            remote.getOutputStream().flush()
            stats.connectionsTcpFallback.incrementAndGet()
            stats.recordRoute("TCP")
            bridgeTcpReencrypt(clientStream, remote, ctx)
            true
        } catch (e: Exception) {
            ProxyLogger.warn("[$label] TCP fallback init failed: ${e.message}", dcBadge = dcBadge, routeBadge = "TCP")
            false
        } finally {
            runCatching { remote.close() }
        }
    }

    private suspend fun cfWorkerFallback(
        clientStream: ClientStream,
        relayInit: ByteArray,
        label: String,
        dc: Int,
        dcBadge: String,
        isTestDc: Boolean,
        mediaTag: String,
        fallbackDst: String,
        ctx: CryptoCtx
    ): Boolean {
        val pool = cfWorkerPool ?: return false
        val workerDomains = config.cfProxyWorkerDomains
        if (workerDomains.isEmpty()) return false

        val pooled = if (isTestDc) null else pool.get(dc, fallbackDst, workerDomains)
        val (ws, workerDomain) = if (pooled != null) {
            ProxyLogger.info(
                "[$label] DC$dc$mediaTag -> CF Worker pool (${pooled.second})",
                dcBadge = dcBadge,
                routeBadge = "Worker"
            )
            pooled
        } else {
            val connected = pool.connectOne(workerDomains, fallbackDst, dc, timeoutMs = 10_000L) ?: return false
            ProxyLogger.info(
                "[$label] DC$dc$mediaTag -> CF Worker (${connected.second})",
                dcBadge = dcBadge,
                routeBadge = "Worker"
            )
            connected
        }

        return try {
            stats.connectionsCfProxy.incrementAndGet()
            stats.recordRoute("Worker")
            ws.sendInit(relayInit)
            bridgeWsReencrypt(
                clientStream = clientStream,
                ws = ws,
                label = label,
                ctx = ctx,
                dcBadge = dcBadge,
                routeBadge = "Worker",
                splitter = null
            )
            true
        } catch (e: Exception) {
            runCatching { ws.close() }
            ProxyLogger.warn("[$label] CF Worker sendInit failed ($workerDomain): ${e.message}", dcBadge = dcBadge, routeBadge = "Worker")
            false
        }
    }

    private suspend fun cfProxyFallback(
        clientStream: ClientStream,
        relayInit: ByteArray,
        label: String,
        dc: Int,
        dcBadge: String,
        mediaTag: String,
        ctx: CryptoCtx,
        splitter: MsgSplitter?
    ): Boolean {
        val pooled = cfWsPool?.get(dc)
        val connected = pooled ?: run {
            val secure = !config.disableSecure
            val candidates = balancer.getDomainsForDc(dc).map { base -> base to "kws$dc.$base" }
            if (candidates.isEmpty()) return false
            CfWebSocket.connectCfDomains(
                candidates = candidates,
                label = label,
                dcBadge = dcBadge,
                secure = secure,
                path = ProxyConstants.WS_PATH,
                timeoutMs = 10_000L,
                bufferSize = config.bufferSize,
                splitClientHello = config.cfTlsSplit
            )
        } ?: return false

        val (ws, chosenDomain) = connected
        if (pooled != null) {
            ProxyLogger.info("[$label] DC$dc$mediaTag -> CF WS pool ($chosenDomain)", dcBadge = dcBadge, routeBadge = "CF WS")
        } else {
            if (chosenDomain.isNotEmpty() && balancer.updateDomainForDc(dc, chosenDomain)) {
                ProxyLogger.info("[$label] Активный CF домен для DC$dc -> $chosenDomain", dcBadge = dcBadge, routeBadge = "CF WS")
            } else {
                ProxyLogger.info("[$label] DC$dc$mediaTag -> CF WS ($chosenDomain)", dcBadge = dcBadge, routeBadge = "CF WS")
            }
            cfWsPool?.warmDc(dc)
        }

        return try {
            stats.connectionsCfProxy.incrementAndGet()
            stats.recordRoute("CF WS")
            ws.sendInit(relayInit)
            bridgeWsReencrypt(
                clientStream = clientStream,
                ws = ws,
                label = label,
                ctx = ctx,
                dcBadge = dcBadge,
                routeBadge = "CF WS",
                splitter = splitter
            )
            true
        } catch (e: Exception) {
            runCatching { ws.close() }
            ProxyLogger.warn("[$label] CF WS init failed: ${e.message}", dcBadge = dcBadge, routeBadge = "CF WS")
            false
        }
    }

    private suspend fun tcpFallback(
        clientStream: ClientStream,
        dst: String,
        port: Int,
        relayInit: ByteArray,
        label: String,
        dcBadge: String,
        ctx: CryptoCtx
    ): Boolean = withContext(Dispatchers.IO) {
        val key = dst to port
        val now = monoMs()
        if (key in tcpConnecting || now < (tcpRetryAfterMs[key] ?: 0L)) {
            ProxyLogger.debug("[$label] TCP fallback to $dst:$port skipped (backoff)", dcBadge = dcBadge, routeBadge = "TCP")
            return@withContext false
        }

        if (!tcpConnecting.add(key)) return@withContext false
        var remote: Socket? = null
        try {
            try {
                ProxyLogger.info("[$label] $dcBadge -> TCP fallback ($dst:$port)", dcBadge = dcBadge, routeBadge = "TCP")
                val sock = Socket()
                RawWebSocket.configureSocket(sock, config.bufferSize, soTimeoutMs = 10_000)
                sock.connect(InetSocketAddress(dst, port), 10_000)
                sock.soTimeout = 0
                sock.getOutputStream().write(relayInit)
                sock.getOutputStream().flush()
                remote = sock
            } catch (e: Exception) {
                val failures = (tcpFailures[key] ?: 0) + 1
                tcpFailures[key] = failures
                val delayMs = min(
                    (TCP_BACKOFF_INITIAL_MS * 2.0.pow(min(failures - 1, 7))).toLong(),
                    TCP_BACKOFF_MAX_MS
                )
                tcpRetryAfterMs[key] = monoMs() + delayMs
                ProxyLogger.warn(
                    "[$label] TCP fallback $dst:$port failed: ${e.message}; retry in ${delayMs / 1000}s",
                    dcBadge = dcBadge,
                    routeBadge = "TCP"
                )
                remote?.runCatching { close() }
                return@withContext false
            } finally {
                tcpConnecting.remove(key)
            }

            tcpFailures.remove(key)
            tcpRetryAfterMs.remove(key)
            stats.connectionsTcpFallback.incrementAndGet()
            stats.recordRoute("TCP")
            bridgeTcpReencrypt(clientStream, remote!!, ctx)
            true
        } finally {
            remote?.runCatching { close() }
        }
    }

    private suspend fun bridgeWsReencrypt(
        clientStream: ClientStream,
        ws: RawWebSocket,
        label: String,
        ctx: CryptoCtx,
        dcBadge: String,
        routeBadge: String,
        splitter: MsgSplitter?
    ) = coroutineScope {
        var upBytes = 0L
        var downBytes = 0L
        var upPackets = 0L
        var downPackets = 0L
        val startedMs = monoMs()
        var closeReason = "normal"

        val sendQueue = Channel<List<ByteArray>>(capacity = 16)

        val upReadJob = launch(Dispatchers.IO) {
            val buf = ByteArray(65536)
            try {
                while (isActive) {
                    val n = clientStream.read(buf)
                    if (n <= 0) {
                        if (splitter != null) {
                            val tail = splitter.flush()
                            if (tail.isNotEmpty()) {
                                sendQueue.send(tail)
                            }
                        }
                        break
                    }
                    stats.bytesUp.addAndGet(n.toLong())
                    upBytes += n
                    upPackets++

                    val plain = ctx.cltDec.update(buf, 0, n)
                    val reencrypted = ctx.tgEnc.update(plain)
                    if (splitter != null) {
                        val parts = splitter.split(reencrypted, plain)
                        if (parts.isEmpty()) continue
                        sendQueue.send(parts)
                    } else {
                        sendQueue.send(listOf(reencrypted))
                    }
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                closeReason = "client: ${e.javaClass.simpleName}"
            } finally {
                sendQueue.close()
            }
        }

        val upWriteJob = launch(Dispatchers.IO) {
            try {
                for (parts in sendQueue) {
                    if (parts.size > 1) {
                        ws.sendBatch(parts)
                    } else {
                        ws.send(parts[0])
                    }
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                closeReason = "upstream-write: ${e.javaClass.simpleName}"
            }
        }

        val downJob = launch(Dispatchers.IO) {
            try {
                while (isActive) {
                    val data = ws.recv()
                    if (data == null) {
                        if (closeReason == "normal") closeReason = "upstream: ws_close"
                        break
                    }
                    val n = data.size
                    stats.bytesDown.addAndGet(n.toLong())
                    downBytes += n
                    downPackets++

                    val plain = ctx.tgDec.update(data)
                    val reencrypted = ctx.cltEnc.update(plain)
                    clientStream.writeAll(reencrypted)
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                closeReason = "upstream: ${e.javaClass.simpleName}"
            }
        }

        try {
            select<Unit> {
                upWriteJob.onJoin {}
                downJob.onJoin {}
            }
        } finally {
            sendQueue.close()
            upReadJob.cancel()
            upWriteJob.cancel()
            downJob.cancel()
            val elapsedSec = (monoMs() - startedMs) / 1000.0
            ProxyLogger.debug(
                "[$label] $dcBadge WS session closed ($closeReason): " +
                    "^${ProxyConstants.humanBytes(upBytes)} ($upPackets pkts) " +
                    "v${ProxyConstants.humanBytes(downBytes)} ($downPackets pkts) in ${"%.1f".format(elapsedSec)}s",
                dcBadge = dcBadge,
                routeBadge = routeBadge
            )
            runCatching { ws.close() }
            clientStream.close()
        }
    }

    private suspend fun bridgeTcpReencrypt(
        clientStream: ClientStream,
        remoteSocket: Socket,
        ctx: CryptoCtx
    ) = coroutineScope {
        val remoteIn = BufferedInputStream(remoteSocket.getInputStream(), 65536)
        val remoteOut = remoteSocket.getOutputStream()

        val upJob = launch(Dispatchers.IO) {
            val buf = ByteArray(65536)
            try {
                while (isActive) {
                    val n = clientStream.read(buf)
                    if (n <= 0) break
                    stats.bytesUp.addAndGet(n.toLong())
                    val plain = ctx.cltDec.update(buf, 0, n)
                    val enc = ctx.tgEnc.update(plain)
                    remoteOut.write(enc)
                    remoteOut.flush()
                }
            } catch (_: Exception) {
            }
        }

        val downJob = launch(Dispatchers.IO) {
            val buf = ByteArray(65536)
            try {
                while (isActive) {
                    val n = remoteIn.read(buf)
                    if (n <= 0) break
                    stats.bytesDown.addAndGet(n.toLong())
                    val plain = ctx.tgDec.update(buf, 0, n)
                    val enc = ctx.cltEnc.update(plain)
                    clientStream.writeAll(enc)
                }
            } catch (_: Exception) {
            }
        }

        try {
            select<Unit> {
                upJob.onJoin {}
                downJob.onJoin {}
            }
        } finally {
            upJob.cancel()
            downJob.cancel()
            runCatching { remoteSocket.close() }
            clientStream.close()
        }
    }

    private fun readAsciiLine(inp: java.io.InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream(maxBytes)
        while (out.size() < maxBytes) {
            val b = inp.read()
            if (b < 0) return if (out.size() == 0) null else out.toString("US-ASCII")
            out.write(b)
            if (b == '\n'.code) break
        }
        return out.toString("US-ASCII")
    }
}
