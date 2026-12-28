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
import kotlinx.coroutines.channels.ClosedReceiveChannelException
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlin.math.pow

class TgWsProxyServer(
    val config: ProxyConfig,
    initialScreenOn: Boolean = true,
    private val onRouteModeChanged: (String?) -> Unit = {}
) {

    companion object {
        private const val LISTENER_RESTART_DELAY_MS = 1_000L
        private const val MAX_ACTIVE_CLIENTS = 128
        private const val HANDSHAKE_READ_TIMEOUT_MS = 10_000
        private const val BAD_HANDSHAKE_THROTTLE_MS = 1_000L
        private const val MAX_THROTTLED_BAD_HANDSHAKES = 16
        private const val BAD_HANDSHAKE_DEBUG_INTERVAL_MS = 30_000L
        private const val TCP_BACKOFF_INITIAL_MS = 15_000L
        private const val TCP_BACKOFF_MAX_MS = 60_000L
        private const val TCP_BACKOFF_BLOCKED_INITIAL_MS = 45_000L
        private const val TCP_BACKOFF_BLOCKED_MAX_MS = 180_000L
        private const val HAPPY_EYEBALLS_DELAY_MS = 2_000L

        // Screen-aware Idle Mode & Event-Driven Anti-Freeze Watchdog thresholds
        private const val IDLE_MODE_THRESHOLD_MS = 30_000L
        private const val SCREEN_OFF_SLEEP_DELAY_MS = 60_000L
        private const val SUBSTANTIVE_CHUNK_BYTES = 1024
        private const val IDLE_WAKEUP_THRESHOLD_MS = 25_000L
        private const val WS_FIRST_REPLY_TIMEOUT_MS = 8_500L
        private const val WS_MEDIA_FIRST_REPLY_TIMEOUT_MS = 10_000L
        private const val WS_WRITE_STALL_MEDIA_MS = 10_000L
        private const val WS_WRITE_STALL_CHAT_MS = 12_000L
        private const val WS_MEDIA_UPLOAD_PING_MS = 6_500L
        private const val WS_MEDIA_UPLOAD_ACK_TIMEOUT_MS = 12_000L
        private const val WS_POST_IDLE_GAP_MS = 20_000L
        private const val WS_POST_IDLE_REPLY_TIMEOUT_MS = 5_000L
        private const val ZOMBIE_STALL_WINDOW_MS = 15_000L
        private const val ZOMBIE_DEMOTE_THRESHOLD = 2
        private const val ZOMBIE_REPROBE_THRESHOLD = 3
        private const val WS_PING_IDLE_MS = 55_000L
        private const val WS_BACKGROUND_PING_WINDOW_MS = 120_000L
        private const val WS_PONG_TIMEOUT_MS = 6_000L
        private const val WATCHDOG_ACTIVE_POLL_MS = 1_500L
        private const val STREAM_IO_BUFFER_BYTES = 128 * 1024
    }

    private sealed interface FallbackWinner {
        data class CfWs(val ws: RawWebSocket, val domain: String) : FallbackWinner
        data class DirectTcp(val socket: Socket) : FallbackWinner
    }

    val stats = ProxyStats()
    private val balancer = CfBalancer()
    private val domainManager = CfDomainManager(balancer, config.cacheDir)

    private val scope = CoroutineScope(SupervisorJob() + ProxyDispatchers.network)
    private var wsPool: WsPool? = null
    private var cfWorkerPool: CfWorkerPool? = null
    private var cfWsPool: CfWsPool? = null
    private var cfH2Pool: CfH2Pool? = null
    private var tcpWarmPool: TcpWarmPool? = null
    private var autoTuner: RouteAutoTuner? = null

    @Volatile
    private var appliedSplitMode: TlsSplitMode =
        if (config.tlsSplitMode.isSplitting) config.tlsSplitMode else TlsSplitMode.OFF

    @Volatile
    private var screenOn: Boolean = initialScreenOn
    private var screenOffSleepJob: Job? = null

    private val lastActivityMonoMs = AtomicLong(0L)
    private val lastSubstantiveTrafficMonoMs = AtomicLong(0L)
    private val zombieStallCount = AtomicInteger(0)
    private val zombieStallWindowStartMs = AtomicLong(0L)
    private val mediaDomainCursor = AtomicInteger(0)
    private val badHandshakeThrottled = AtomicInteger(0)
    private val lastBadHandshakeDebugMonoMs = AtomicLong(0L)

    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var stopping = false
    private val stopped = AtomicBoolean(false)
    private var acceptJob: Job? = null

    private val activeClientSockets: MutableSet<Socket> =
        Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    private val tcpFailures = ConcurrentHashMap<Pair<String, Int>, Int>()
    private val tcpRetryAfterMs = ConcurrentHashMap<Pair<String, Int>, Long>()
    private val tcpConnecting: MutableSet<Pair<String, Int>> =
        Collections.newSetFromMap(ConcurrentHashMap<Pair<String, Int>, Boolean>())

    private fun monoMs(): Long = System.nanoTime() / 1_000_000L

    fun currentAutoTuneSummary(): String? = autoTuner?.summary

    fun currentRouteModeBadge(): String? = autoTuner?.activeModeBadge

    fun isTrafficIdle(thresholdMs: Long = IDLE_MODE_THRESHOLD_MS): Boolean {
        val last = lastActivityMonoMs.get()
        if (last == 0L) return false
        return (monoMs() - last) >= thresholdMs
    }

    private fun shouldPauseBackgroundPools(): Boolean = !screenOn || isTrafficIdle()

    private fun markTrafficActivity(bytes: Int = SUBSTANTIVE_CHUNK_BYTES, now: Long = monoMs()) {
        lastActivityMonoMs.set(now)
        // While screen is OFF, ignore tiny (< 1 KB) MTProto keepalive pings for the sleep countdown
        // so background keepalives never prevent suspendForSleep(), while real video/audio transfers do.
        if (screenOn || bytes >= SUBSTANTIVE_CHUNK_BYTES) {
            lastSubstantiveTrafficMonoMs.set(now)
        }
    }

    /**
     * Called on Intent.ACTION_SCREEN_OFF:
     * Once substantive byte transfer (>= 1 KB chunks, e.g. video/audio downloads) has been quiet
     * for 60s with screen off, stops all background pool rotations, closes idle sockets and evicts
     * idle H2 lanes so CPU & radio enter deep sleep (active client streams are untouched).
     */
    fun onScreenOff() {
        if (stopping) return
        screenOn = false
        val offAt = monoMs()
        lastSubstantiveTrafficMonoMs.compareAndSet(0L, offAt)
        screenOffSleepJob?.cancel()
        screenOffSleepJob = scope.launch(ProxyDispatchers.network) {
            while (isActive && !stopping && !screenOn) {
                val lastReal = maxOf(offAt, lastSubstantiveTrafficMonoMs.get())
                val idleFor = monoMs() - lastReal
                val remaining = SCREEN_OFF_SLEEP_DELAY_MS - idleFor
                if (remaining > 0L) {
                    delay(remaining)
                    continue
                }
                if (!screenOn && !stopping) {
                    wsPool?.suspendForSleep()
                    cfWsPool?.suspendForSleep()
                    cfWorkerPool?.suspendForSleep()
                    tcpWarmPool?.suspendForSleep()
                    cfH2Pool?.closeIdleLanesForSleep()
                }
                break
            }
        }
    }

    /**
     * Called on Intent.ACTION_SCREEN_ON / ACTION_USER_PRESENT:
     * Immediately warms the active working pool while the user is unlocking the phone (0.5-1s),
     * without running any RouteAutoTuner benchmark probes.
     */
    suspend fun onScreenOn() {
        if (stopping) return
        screenOffSleepJob?.cancel()
        screenOffSleepJob = null
        val wasOff = !screenOn
        screenOn = true
        if (!wasOff) return

        markTrafficActivity()
        tcpFailures.clear()
        tcpRetryAfterMs.clear()
        CfWebSocket.clearTemporaryCooldowns()

        // Warm only active working pools in parallel on the lock screen (0 probes, 0 blocked-IP spam)
        wsPool?.flushIdleOnWakeup()
        cfWorkerPool?.flushIdleOnWakeup()
        if (!CfWebSocket.isCfInGlobalCooldown()) {
            cfWsPool?.flushIdleOnWakeup()
            if (CfWebSocket.cfPrefersTls()) {
                cfH2Pool?.warmup(scope, intArrayOf(2, 4))
            }
        } else {
            tcpWarmPool?.warmupDcs(intArrayOf(2, 4))
        }
        if (autoTuner?.summary == null) {
            autoTuner?.scheduleProbe("wakeup-recover", force = false)
        }
    }

    private fun currentEffectiveTlsSplit(): TlsSplitMode {
        return if (config.tlsSplitMode == TlsSplitMode.AUTO) {
            autoTuner?.activeTlsSplitMode ?: TlsSplitMode.OFF
        } else {
            config.tlsSplitMode
        }
    }

    /**
     * HealthMonitor on client activity after idle gap:
     * - While screen is OFF (background Telegram push check): does NOT warm pools or run probes,
     *   simply serves the single connection with cached DNS + TLS 1.3 PSK so the radio returns to sleep.
     * - While screen is ON after >= 25s silence: discards stale NAT-dropped idle sockets and warms active pools.
     * - NEVER triggers RouteAutoTuner in idle/wakeup (probes run strictly on start, network switch, or real errors).
     */
    private suspend fun maybeHandleIdleWakeup() {
        if (stopping) return
        val now = monoMs()
        val prev = lastActivityMonoMs.get()
        if (prev == 0L) {
            lastActivityMonoMs.compareAndSet(0L, now)
            return
        }
        if ((now - prev) < IDLE_WAKEUP_THRESHOLD_MS) {
            lastActivityMonoMs.set(now)
            return
        }
        if (!lastActivityMonoMs.compareAndSet(prev, now)) {
            return
        }
        if (!screenOn) {
            // Keep sleep silent: clear only temporary cooldowns so push connection succeeds immediately
            CfWebSocket.clearTemporaryCooldowns()
            return
        }
        val idleSec = (now - prev) / 1000L
        ProxyLogger.info(
            "Пробуждение после ${idleSec}с простоя: обновление пула активного маршрута",
            essential = true
        )
        flushStalePoolsAfterIdle(triggerAutoProbe = false, probeReason = "wakeup")
    }

    private suspend fun flushStalePoolsAfterIdle(triggerAutoProbe: Boolean, probeReason: String) {
        if (stopping) return
        tcpFailures.clear()
        tcpRetryAfterMs.clear()
        CfWebSocket.clearTemporaryCooldowns()
        cfH2Pool?.evictIdleAndClearCooldowns()
        if (screenOn) {
            cfWsPool?.flushIdleOnWakeup()
            wsPool?.flushIdleOnWakeup()
            cfWorkerPool?.flushIdleOnWakeup()
            tcpWarmPool?.flushIdleOnWakeup()
        }
        if (triggerAutoProbe || autoTuner?.summary == null) {
            autoTuner?.scheduleProbe(probeReason, force = false)
        }
    }

    suspend fun start() = withContext(ProxyDispatchers.network) {
        ProxyLogger.verbose.set(config.verbose)
        stats.reset()
        tcpFailures.clear()
        tcpRetryAfterMs.clear()
        tcpConnecting.clear()
        CfWebSocket.resetTimeouts()
        lastActivityMonoMs.set(monoMs())
        zombieStallCount.set(0)
        zombieStallWindowStartMs.set(0L)
        appliedSplitMode = if (config.tlsSplitMode.isSplitting) config.tlsSplitMode else TlsSplitMode.OFF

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

        val wp = WsPool(scope, config, stats, isIdleProvider = { shouldPauseBackgroundPools() })
        val cwp = CfWorkerPool(scope, config, stats, isIdleProvider = { shouldPauseBackgroundPools() })
        val cwsp = if (config.fallbackCfProxy) {
            CfWsPool(
                scope = scope,
                config = config,
                balancer = balancer,
                stats = stats,
                tlsSplitProvider = { currentEffectiveTlsSplit() },
                isIdleProvider = { shouldPauseBackgroundPools() }
            )
        } else {
            null
        }
        val h2p = if (config.h2Enabled) {
            CfH2Pool(balancer, stats, initialTlsSplitMode = appliedSplitMode)
        } else {
            null
        }
        val twp = TcpWarmPool(scope, config, isIdleProvider = { shouldPauseBackgroundPools() })
        val tuner = RouteAutoTuner(
            scope = scope,
            config = config,
            balancer = balancer,
            onTlsSplitResolved = { newMode ->
                if (newMode != appliedSplitMode) {
                    appliedSplitMode = newMode
                    h2p?.updateTlsSplitMode(newMode)
                    if (screenOn) {
                        scope.launch { cwsp?.flushIdleOnWakeup() }
                    }
                }
            },
            onCfPreferred = {
                onRouteModeChanged(autoTuner?.activeModeBadge)
                if (screenOn) {
                    scope.launch { cwsp?.warmup(intArrayOf(2, 4)) }
                    if (CfWebSocket.cfPrefersTls()) {
                        h2p?.warmup(scope, intArrayOf(2, 4))
                    }
                }
            },
            onTcpPreferred = {
                onRouteModeChanged(autoTuner?.activeModeBadge)
                if (screenOn) {
                    scope.launch { twp.warmupDcs(intArrayOf(2, 4)) }
                }
            }
        )
        wsPool = wp
        cfWorkerPool = cwp
        cfWsPool = cwsp
        cfH2Pool = h2p
        tcpWarmPool = twp
        autoTuner = tuner

        domainManager.start(scope, config.cfProxyUserDomains)
        tuner.scheduleProbe("start", force = true)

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
            val splitDesc = when {
                config.tlsSplitMode == TlsSplitMode.AUTO -> " + Автоподбор"
                config.tlsSplitMode.isSplitting -> " + TLS Split (${config.tlsSplitMode.shortLabel})"
                else -> ""
            }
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

        if (screenOn) {
            scope.launch {
                wp.warmup()
                cwp.warmup()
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
        markTrafficActivity()
        ProxyLogger.info("Смена сети: сброс пулов, кэша автоподбора и кулдаунов маршрутов...", essential = true)
        DnsResolver.clearCache()
        CfWebSocket.resetTimeouts()
        tcpFailures.clear()
        tcpRetryAfterMs.clear()
        zombieStallCount.set(0)
        zombieStallWindowStartMs.set(0L)
        appliedSplitMode = if (config.tlsSplitMode.isSplitting) config.tlsSplitMode else TlsSplitMode.OFF
        autoTuner?.reset()
        cfH2Pool?.updateTlsSplitMode(appliedSplitMode)
        cfH2Pool?.onNetworkChanged()
        cfWsPool?.reset()
        tcpWarmPool?.close()
        wsPool?.resetAndWarmup()
        cfWorkerPool?.resetAndWarmup()
        autoTuner?.scheduleProbe("network", force = true)
    }

    /**
     * Non-blocking emergency abort called immediately on ACTION_STOP so active sockets
     * and accept loop unblock in < 1 ms even if cleanup coroutines are still running.
     */
    fun abortImmediately() {
        stopping = true
        runCatching { serverSocket?.close() }
        val clients = activeClientSockets.toList()
        clients.forEach { runCatching { it.close() } }
    }

    suspend fun stop() = withContext(ProxyDispatchers.network) {
        if (!stopped.compareAndSet(false, true)) return@withContext
        stopping = true
        ProxyLogger.info("Остановка прокси-сервера...", essential = true)

        runCatching { serverSocket?.close() }
        serverSocket = null

        screenOffSleepJob?.cancel()
        screenOffSleepJob = null
        autoTuner?.reset()
        autoTuner = null
        domainManager.stop()
        acceptJob?.cancelAndJoin()

        val clients = activeClientSockets.toList()
        activeClientSockets.clear()
        clients.forEach { runCatching { it.close() } }

        wsPool?.close()
        cfWorkerPool?.close()
        cfWsPool?.close()
        cfH2Pool?.close()
        tcpWarmPool?.close()
        wsPool = null
        cfWorkerPool = null
        cfWsPool = null
        cfH2Pool = null
        tcpWarmPool = null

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
        while (isActive && !stopping) {
            var srv = serverSocket
            if (srv == null || srv.isClosed || !srv.isBound) {
                ProxyLogger.warn("Listening socket died, restarting server on ${config.host}:${config.port}")
                delay(LISTENER_RESTART_DELAY_MS)
                if (stopping) break
                srv = runCatching {
                    bindServerSocket().also {
                        serverSocket = it
                        ProxyLogger.info("Server restored on ${config.host}:${config.port}", essential = true)
                    }
                }.onFailure { e ->
                    ProxyLogger.error("Failed to restore listening socket", e)
                }.getOrNull() ?: continue
            }

            val client = try {
                withContext(ProxyDispatchers.network) { srv.accept() }
            } catch (e: IOException) {
                if (stopping) break
                delay(200L)
                continue
            }

            if (stats.connectionsActive.get() >= MAX_ACTIVE_CLIENTS) {
                runCatching { client.close() }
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
    }

    private suspend fun readClientInit(
        socket: Socket,
        secretBytes: ByteArray,
        initialLabel: String
    ): Pair<ByteArray, ClientStream>? = withContext(ProxyDispatchers.network) {
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                runCatching { socket.close() }
            }
        }
        try {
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

            val stream = PlainClientStream(socket, label, maxOf(STREAM_IO_BUFFER_BYTES, config.bufferSize))
            val rest = withTimeout(10_000L) {
                stream.readExactly(ProxyConstants.HANDSHAKE_LEN - 1)
            }
            val handshake = ByteArray(ProxyConstants.HANDSHAKE_LEN)
            handshake[0] = firstByte
            System.arraycopy(rest, 0, handshake, 1, rest.size)
            handshake to stream
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun handleClient(socket: Socket, secretBytes: ByteArray) {
        stats.connectionsTotal.incrementAndGet()
        stats.connectionsActive.incrementAndGet()
        var activeCounted = true

        val peerAddr = socket.inetAddress?.hostAddress ?: "127.0.0.1"
        val initialLabel = "$peerAddr:${socket.port}"
        RawWebSocket.configureSocket(socket, config.bufferSize, soTimeoutMs = HANDSHAKE_READ_TIMEOUT_MS)

        try {
            maybeHandleIdleWakeup()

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
                // Free active slot immediately so a misconfigured background client cannot starve real sessions
                if (activeCounted) {
                    activeCounted = false
                    stats.connectionsActive.decrementAndGet()
                }
                val now = monoMs()
                val prevDbg = lastBadHandshakeDebugMonoMs.get()
                if (prevDbg == 0L || (now - prevDbg) >= BAD_HANDSHAKE_DEBUG_INTERVAL_MS) {
                    if (lastBadHandshakeDebugMonoMs.compareAndSet(prevDbg, now)) {
                        val prefixHex = handshake.take(4).joinToString("") { "%02x".format(it) }
                        ProxyLogger.debug("[$label] Bad MTProto handshake prefix=0x$prefixHex")
                    }
                }
                ProxyLogger.warn("[$label] Неверный MTProto handshake (несовпадающий секрет или протокол)")
                // Zero-thread coroutine delay throttles tight 200/s reconnect loops from stale-secret clients
                if (badHandshakeThrottled.incrementAndGet() <= MAX_THROTTLED_BAD_HANDSHAKES) {
                    try {
                        delay(BAD_HANDSHAKE_THROTTLE_MS)
                    } finally {
                        badHandshakeThrottled.decrementAndGet()
                    }
                } else {
                    badHandshakeThrottled.decrementAndGet()
                }
                return
            }
            runCatching { socket.soTimeout = 0 }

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
            val splitter = runCatching { MsgSplitter(hs.protoInt) }.getOrNull()
            val wsReady = if (ws != null) {
                try {
                    ws.sendInit(relayInit)
                    true
                } catch (_: Exception) {
                    ws.closeNow()
                    false
                }
            } else {
                false
            }
            if (!wsReady || ws == null) {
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
                    splitter = splitter,
                    protoTag = hs.protoTag
                )
                if (!ok) {
                    stats.routeFailures.incrementAndGet()
                    ProxyLogger.warn("[$label] DC$dc$mediaTag: все маршруты недоступны", dcBadge = dcBadge)
                    autoTuner?.scheduleProbe("failure")
                }
                return
            }

            ProxyLogger.info("[$label] DC$dc$mediaTag -> WS Pool", dcBadge = dcBadge, routeBadge = "WS Pool")
            stats.connectionsWs.incrementAndGet()
            stats.recordRoute("WS Pool")

            bridgeWsReencrypt(
                clientStream = clientStream,
                ws = ws,
                label = label,
                ctx = ctx,
                dc = dc,
                dcBadge = dcBadge,
                routeBadge = "WS Pool",
                splitter = splitter,
                isMedia = isMedia
            )
        } catch (_: CancellationException) {
        } catch (_: ClosedReceiveChannelException) {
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
            if (activeCounted) {
                stats.connectionsActive.decrementAndGet()
            }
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
            if (isMedia &&
                h2 != null &&
                !CfWebSocket.isCfInGlobalCooldown() &&
                !CfWebSocket.isCfTlsBlocked() &&
                CfWebSocket.cfPrefersTls() &&
                autoTuner?.isInitialProbeRunning() != true
            ) {
                val channel = h2.open(dc, label)
                if (channel != null) {
                    CfWebSocket.recordCfSuccess()
                    stats.connectionsH2.incrementAndGet()
                    stats.connectionsCfProxy.incrementAndGet()
                    stats.recordRoute("CF H2")
                    CfH2Pool.bridgeH2(clientStream, channel, ctx, protoTag, stats) { bytes ->
                        markTrafficActivity(bytes = bytes)
                    }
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
                val winner = raceCfAndTcp(dc, fallbackDst, label, dcBadge, isMedia = isMedia)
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

    private fun candidatesForDc(dc: Int, isMedia: Boolean): List<Pair<String, String>> {
        val baseList = balancer.getDomainsForDc(dc).map { base -> base to "kws$dc.$base" }
        if (!isMedia || baseList.size <= 1) return baseList
        // Spread parallel Telegram media streams across the top 3 fastest CF domains
        // instead of concentrating all 8 video sockets onto a single CF edge domain.
        val spread = minOf(baseList.size, 3)
        val shift = (mediaDomainCursor.getAndIncrement() and 0x7FFFFFFF) % spread
        return if (shift == 0) baseList else baseList.drop(shift) + baseList.take(shift)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun raceCfAndTcp(
        dc: Int,
        fallbackDst: String,
        label: String,
        dcBadge: String,
        isMedia: Boolean = false
    ): FallbackWinner? = coroutineScope {
        val secure = !config.disableSecure
        val candidates = candidatesForDc(dc, isMedia)
        val cfFailedEarly = CompletableDeferred<Unit>()

        val cfDeferred = async(ProxyDispatchers.network) {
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
                tlsSplitMode = currentEffectiveTlsSplit()
            )
            if (res == null) {
                cfFailedEarly.complete(Unit)
                null
            } else {
                FallbackWinner.CfWs(res.first, res.second)
            }
        }

        val tcpDeferred = async(ProxyDispatchers.network) {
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

        try {
            ws.sendInit(relayInit)
        } catch (e: Exception) {
            runCatching { ws.close() }
            if (e !is CancellationException && e !is ClosedReceiveChannelException) {
                if (!wasPooled && chosenDomain.isNotEmpty() && balancer.demoteDomain(dc, chosenDomain)) {
                    autoTuner?.scheduleProbe("cf-init-err")
                }
                ProxyLogger.warn("[$label] CF WS init failed: ${e.message}", dcBadge = dcBadge, routeBadge = "CF WS")
            }
            return false
        }

        stats.connectionsCfProxy.incrementAndGet()
        stats.recordRoute("CF WS")
        bridgeWsReencrypt(
            clientStream = clientStream,
            ws = ws,
            label = label,
            ctx = ctx,
            dc = dc,
            dcBadge = dcBadge,
            routeBadge = "CF WS",
            splitter = splitter,
            cfDomain = chosenDomain,
            isMedia = mediaTag.isNotEmpty()
        )
        return true
    }

    private suspend fun openDirectTcpSocket(
        dst: String,
        port: Int,
        label: String,
        dcBadge: String
    ): Socket? = withContext(ProxyDispatchers.network) {
        val warm = tcpWarmPool?.get(dst, port)
        if (warm != null) {
            return@withContext warm
        }
        val key = dst to port
        val now = monoMs()
        if (key in tcpConnecting || now < (tcpRetryAfterMs[key] ?: 0L)) {
            ProxyLogger.debug("[$label] TCP fallback to $dst:$port skipped (backoff)", dcBadge = dcBadge, routeBadge = "TCP")
            return@withContext null
        }

        if (!tcpConnecting.add(key)) return@withContext null
        try {
            val sock = Socket()
            RawWebSocket.configureSocket(sock, config.bufferSize, soTimeoutMs = 3_000)
            try {
                sock.connect(InetSocketAddress(dst, port), 3_000)
                sock.soTimeout = 0
                tcpFailures.remove(key)
                tcpRetryAfterMs.remove(key)
                tcpWarmPool?.warmEndpoint(dst, port)
                sock
            } catch (e: Exception) {
                runCatching { sock.close() }
                val failures = (tcpFailures[key] ?: 0) + 1
                tcpFailures[key] = failures
                val baseMs = if (CfWebSocket.isCfTlsBlocked()) TCP_BACKOFF_BLOCKED_INITIAL_MS else TCP_BACKOFF_INITIAL_MS
                val maxMs = if (CfWebSocket.isCfTlsBlocked()) TCP_BACKOFF_BLOCKED_MAX_MS else TCP_BACKOFF_MAX_MS
                val delayMs = min(
                    (baseMs * 2.0.pow(min(failures - 1, 7))).toLong(),
                    maxMs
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
    ): Boolean = withContext(ProxyDispatchers.network) {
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

        try {
            ws.sendInit(relayInit)
        } catch (e: Exception) {
            runCatching { ws.close() }
            if (e !is CancellationException && e !is ClosedReceiveChannelException) {
                ProxyLogger.warn("[$label] CF Worker sendInit failed ($workerDomain): ${e.message}", dcBadge = dcBadge, routeBadge = "Worker")
            }
            return false
        }

        stats.connectionsCfProxy.incrementAndGet()
        stats.recordRoute("Worker")
        bridgeWsReencrypt(
            clientStream = clientStream,
            ws = ws,
            label = label,
            ctx = ctx,
            dc = dc,
            dcBadge = dcBadge,
            routeBadge = "Worker",
            splitter = null,
            isMedia = mediaTag.isNotEmpty()
        )
        return true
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
            val candidates = candidatesForDc(dc, isMedia = mediaTag.isNotEmpty())
            if (candidates.isEmpty()) return false
            CfWebSocket.connectCfDomains(
                candidates = candidates,
                label = label,
                dcBadge = dcBadge,
                secure = secure,
                path = ProxyConstants.WS_PATH,
                timeoutMs = 10_000L,
                bufferSize = config.bufferSize,
                tlsSplitMode = currentEffectiveTlsSplit()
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

        try {
            ws.sendInit(relayInit)
        } catch (e: Exception) {
            runCatching { ws.close() }
            if (e !is CancellationException && e !is ClosedReceiveChannelException) {
                if (pooled == null && chosenDomain.isNotEmpty() && balancer.demoteDomain(dc, chosenDomain)) {
                    autoTuner?.scheduleProbe("cf-init-err")
                }
                ProxyLogger.warn("[$label] CF WS init failed: ${e.message}", dcBadge = dcBadge, routeBadge = "CF WS")
            }
            return false
        }

        stats.connectionsCfProxy.incrementAndGet()
        stats.recordRoute("CF WS")
        bridgeWsReencrypt(
            clientStream = clientStream,
            ws = ws,
            label = label,
            ctx = ctx,
            dc = dc,
            dcBadge = dcBadge,
            routeBadge = "CF WS",
            splitter = splitter,
            cfDomain = chosenDomain,
            isMedia = mediaTag.isNotEmpty()
        )
        return true
    }

    private suspend fun tcpFallback(
        clientStream: ClientStream,
        dst: String,
        port: Int,
        relayInit: ByteArray,
        label: String,
        dcBadge: String,
        ctx: CryptoCtx
    ): Boolean = withContext(ProxyDispatchers.network) {
        val warm = tcpWarmPool?.get(dst, port)
        if (warm != null) {
            return@withContext bridgeConnectedTcp(clientStream, warm, dst, port, relayInit, label, dcBadge, ctx)
        }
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
                RawWebSocket.configureSocket(sock, config.bufferSize, soTimeoutMs = 5_000)
                sock.connect(InetSocketAddress(dst, port), 5_000)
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

    internal suspend fun bridgeWsReencrypt(
        clientStream: ClientStream,
        ws: RawWebSocket,
        label: String,
        ctx: CryptoCtx,
        dc: Int,
        dcBadge: String,
        routeBadge: String,
        splitter: MsgSplitter?,
        cfDomain: String? = null,
        isMedia: Boolean = false
    ) = coroutineScope {
        val upBytes = AtomicLong(0L)
        var downBytes = 0L
        val upPackets = AtomicLong(0L)
        val downPackets = AtomicLong(0L)
        val firstUpAtMs = AtomicLong(0L)
        val lastUpAtMs = AtomicLong(0L)
        val pendingUploadSinceMs = AtomicLong(0L)
        val lastPingSentAtMs = AtomicLong(0L)
        val startedMs = monoMs()
        val closeReason = AtomicReference("normal")

        val sendQueue = Channel<List<ByteArray>>(capacity = 32)
        val watchdogWakeup = Channel<Unit>(capacity = Channel.CONFLATED)

        val upReadJob = launch(ProxyDispatchers.network) {
            val buf = ByteArray(STREAM_IO_BUFFER_BYTES)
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
                    val now = monoMs()
                    markTrafficActivity(bytes = n, now = now)
                    val wasFirstUp = firstUpAtMs.compareAndSet(0L, now)
                    val startedUploadWindow = pendingUploadSinceMs.compareAndSet(0L, now)
                    lastUpAtMs.set(now)
                    stats.bytesUp.addAndGet(n.toLong())
                    val totalUp = upBytes.addAndGet(n.toLong())
                    upPackets.incrementAndGet()

                    // Wake watchdog immediately on first upload, start of any real bulk upload (>= 32 KB),
                    // or post-idle resume so blackholed sockets are caught within seconds.
                    val idleSinceRecv = now - ws.lastRecvMonoMs
                    val isBulkUpload = totalUp >= 32 * 1024L
                    if (wasFirstUp || (isBulkUpload && startedUploadWindow) || idleSinceRecv >= WS_POST_IDLE_GAP_MS) {
                        watchdogWakeup.trySend(Unit)
                    }
                    if (idleSinceRecv >= WS_POST_IDLE_GAP_MS &&
                        (now - lastPingSentAtMs.get()) >= WS_PONG_TIMEOUT_MS
                    ) {
                        lastPingSentAtMs.set(now)
                        launch(ProxyDispatchers.network) {
                            runCatching { ws.trySendPing() }
                        }
                    }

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
                closeReason.compareAndSet("normal", "client: ${e.javaClass.simpleName}")
            } finally {
                sendQueue.close()
            }
        }

        val upWriteJob = launch(ProxyDispatchers.network) {
            val batch = ArrayList<ByteArray>(8)
            try {
                for (parts in sendQueue) {
                    batch.clear()
                    batch.addAll(parts)
                    // Coalesce immediately queued chunks into a single batched WS write + flush
                    // to eliminate redundant small-record flushes during high-speed media uploads.
                    var coalescedBytes = parts.sumOf { it.size }
                    while (coalescedBytes < 512 * 1024) {
                        val next = sendQueue.tryReceive().getOrNull() ?: break
                        batch.addAll(next)
                        coalescedBytes += next.sumOf { it.size }
                    }
                    if (batch.size > 1) {
                        ws.sendBatch(batch)
                    } else if (batch.size == 1) {
                        ws.send(batch[0])
                    }
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                closeReason.compareAndSet("normal", "upstream-write: ${e.javaClass.simpleName}")
            }
        }

        val downJob = launch(ProxyDispatchers.network) {
            try {
                while (isActive) {
                    val data = ws.recv()
                    if (data == null) {
                        closeReason.compareAndSet("normal", "upstream: ws_close")
                        break
                    }
                    val n = data.size
                    markTrafficActivity(bytes = n)
                    pendingUploadSinceMs.set(0L)
                    stats.bytesDown.addAndGet(n.toLong())
                    downBytes += n
                    if (downPackets.incrementAndGet() == 1L) {
                        zombieStallCount.set(0)
                    }

                    val plain = ctx.tgDec.update(data)
                    val reencrypted = ctx.cltEnc.update(plain)
                    clientStream.writeAll(reencrypted)
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                closeReason.compareAndSet("normal", "upstream: ${e.javaClass.simpleName}")
            }
        }

        fun recordZombieStall(now: Long, reason: String) {
            if (routeBadge == "WS Pool") {
                scope.launch { wsPool?.reportSessionStall(reason) }
                return
            }
            val winStart = zombieStallWindowStartMs.get()
            val stalls = if (winStart == 0L || (now - winStart) > ZOMBIE_STALL_WINDOW_MS) {
                zombieStallWindowStartMs.set(now)
                zombieStallCount.set(1)
                1
            } else {
                zombieStallCount.incrementAndGet()
            }
            if (stalls >= ZOMBIE_DEMOTE_THRESHOLD && routeBadge == "CF WS" && !cfDomain.isNullOrEmpty()) {
                balancer.demoteDomain(dc, cfDomain)
                scope.launch { cfWsPool?.evictDomain(dc, cfDomain) }
            }
            if (stalls >= ZOMBIE_REPROBE_THRESHOLD) {
                zombieStallCount.set(0)
                autoTuner?.scheduleProbe("stall", force = false)
            }
        }

        // Pure event-driven zero-CPU session watchdog:
        // - When screen is OFF or quiet (> 2 min) and no upload is in flight: suspends indefinitely
        //   on watchdogWakeup.receive() (0 CPU ticks, 0 background pings while locked).
        // - Uses non-blocking ws.trySendPing() so watchdog NEVER deadlocks on writeMutex.
        // 1) First-reply guard (8.5s chat / 10s media): kills blackholed routes immediately.
        // 2) TCP write-stall guard (10s media / 12s chat): breaks deadlocked kernel send buffers.
        // 3) Active media upload ACK guard (6.5s ping, 12s reset): prevents mid-upload freezes.
        // 4) Post-idle wakeup guard (5s): kills NAT-dropped sockets as soon as Telegram sends data.
        // 5) Periodic WS OP_PING keepalive (55s): ONLY while screen is ON and recently active.
        val watchdogJob = launch(Dispatchers.Default) {
            var pingInFlightSinceMs = 0L
            var recvSnapshotBeforePing = 0L
            try {
                while (isActive && !ws.isClosed) {
                    val nowBeforeSleep = monoMs()
                    val recvBefore = ws.lastRecvMonoMs
                    val upPktsBefore = upPackets.get()
                    val downPktsBefore = downPackets.get()
                    val lastUpBefore = lastUpAtMs.get()
                    val writeInFlightBefore = ws.writeInFlightSinceMs
                    val uploadPendingBefore = pendingUploadSinceMs.get()
                    val isBulkUploadBefore = upBytes.get() >= 32 * 1024L
                    val awaitingFirstReply = upPktsBefore > 0L && downPktsBefore == 0L
                    val awaitingMediaUploadAck = isBulkUploadBefore && uploadPendingBefore > 0L
                    val awaitingWriteFlush = writeInFlightBefore > 0L
                    val awaitingPostIdleReply = lastUpBefore > recvBefore && (lastUpBefore - recvBefore) >= WS_POST_IDLE_GAP_MS
                    val activePingEligible = screenOn &&
                        (nowBeforeSleep - lastActivityMonoMs.get()) < WS_BACKGROUND_PING_WINDOW_MS

                    val closedSignal = when {
                        awaitingFirstReply || awaitingMediaUploadAck || awaitingWriteFlush ||
                            awaitingPostIdleReply || pingInFlightSinceMs > 0L -> {
                            withTimeoutOrNull(WATCHDOG_ACTIVE_POLL_MS) {
                                watchdogWakeup.receiveCatching().isClosed
                            } == true
                        }
                        activePingEligible -> {
                            val untilPingMs = (WS_PING_IDLE_MS - (nowBeforeSleep - recvBefore)).coerceAtLeast(1_500L)
                            withTimeoutOrNull(untilPingMs) {
                                watchdogWakeup.receiveCatching().isClosed
                            } == true
                        }
                        else -> {
                            // Deep sleep / screen OFF: zero timer wakeups until Telegram actually sends a packet!
                            watchdogWakeup.receiveCatching().isClosed
                        }
                    }
                    if (closedSignal || !isActive || ws.isClosed) break

                    val now = monoMs()
                    val recvAt = ws.lastRecvMonoMs
                    val upPkts = upPackets.get()
                    val downPkts = downPackets.get()
                    val firstUp = firstUpAtMs.get()
                    val lastUp = lastUpAtMs.get()
                    val writeInFlightAt = ws.writeInFlightSinceMs
                    val uploadPendingAt = pendingUploadSinceMs.get()

                    // 1) TCP send-buffer write-stall guard (breaks hung upload writes immediately)
                    val isBulkUpload = upBytes.get() >= 32 * 1024L
                    val writeStallLimitMs = if (isBulkUpload) WS_WRITE_STALL_MEDIA_MS else WS_WRITE_STALL_CHAT_MS
                    if (writeInFlightAt > 0L && (now - writeInFlightAt) >= writeStallLimitMs) {
                        closeReason.set("upload-write-stall")
                        ProxyLogger.warn(
                            "[$label] $dcBadge зависла отправка в сокет (${writeStallLimitMs / 1000}с) — переподключение",
                            dcBadge = dcBadge,
                            routeBadge = routeBadge
                        )
                        ws.closeNow()
                        clientStream.close()
                        recordZombieStall(now, "upload-write-stall")
                        break
                    }

                    // 2) First-reply zombie check
                    val firstReplyTimeoutMs = if (isMedia) WS_MEDIA_FIRST_REPLY_TIMEOUT_MS else WS_FIRST_REPLY_TIMEOUT_MS
                    if (upPkts > 0L && downPkts == 0L && firstUp > 0L &&
                        (now - firstUp) >= firstReplyTimeoutMs
                    ) {
                        closeReason.set("zombie-no-reply")
                        ProxyLogger.warn(
                            "[$label] $dcBadge нет ответа от сервера (${firstReplyTimeoutMs / 1000}с) — сброс",
                            dcBadge = dcBadge,
                            routeBadge = routeBadge
                        )
                        ws.closeNow()
                        clientStream.close()
                        recordZombieStall(now, "zombie-no-reply")
                        break
                    }

                    // 3) Active media/bulk mid-upload ACK stall guard (catches silent blackholes on DC2 & DC2m)
                    if (isBulkUpload && uploadPendingAt > 0L && recvAt < uploadPendingAt) {
                        val silentMs = now - uploadPendingAt
                        if (silentMs >= WS_MEDIA_UPLOAD_ACK_TIMEOUT_MS) {
                            closeReason.set("media-upload-stall")
                            ProxyLogger.warn(
                                "[$label] $dcBadge зависла отправка медиа (нет ACK ${WS_MEDIA_UPLOAD_ACK_TIMEOUT_MS / 1000}с) — сброс",
                                dcBadge = dcBadge,
                                routeBadge = routeBadge
                            )
                            ws.closeNow()
                            clientStream.close()
                            recordZombieStall(now, "media-upload-stall")
                            break
                        } else if (silentMs >= WS_MEDIA_UPLOAD_PING_MS &&
                            (now - lastPingSentAtMs.get()) >= WS_PONG_TIMEOUT_MS
                        ) {
                            lastPingSentAtMs.set(now)
                            runCatching { ws.trySendPing() }
                        }
                    }

                    // 4) Post-idle wakeup zombie check (Telegram sent packet on a NAT-dropped idle socket)
                    if (lastUp > recvAt &&
                        (lastUp - recvAt) >= WS_POST_IDLE_GAP_MS &&
                        (now - lastUp) >= WS_POST_IDLE_REPLY_TIMEOUT_MS
                    ) {
                        closeReason.set("zombie-stale-wakeup")
                        ProxyLogger.warn(
                            "[$label] $dcBadge зависший сокет после простоя — разморозка и переподключение",
                            dcBadge = dcBadge,
                            routeBadge = routeBadge
                        )
                        ws.closeNow()
                        clientStream.close()
                        if (routeBadge == "WS Pool") {
                            recordZombieStall(now, "zombie-stale-wakeup")
                        }
                        break
                    }

                    // 5) Periodic RFC 6455 Ping/Pong keepalive (ONLY while screen is ON & recently active)
                    val recentlyActive = screenOn && (now - lastActivityMonoMs.get()) < WS_BACKGROUND_PING_WINDOW_MS
                    if (pingInFlightSinceMs > 0L) {
                        if (recvAt > recvSnapshotBeforePing) {
                            pingInFlightSinceMs = 0L
                        } else if ((now - pingInFlightSinceMs) >= WS_PONG_TIMEOUT_MS) {
                            closeReason.set("ping-timeout")
                            ProxyLogger.debug(
                                "[$label] $dcBadge WS ping timeout — закрытие мёртвого сокета",
                                dcBadge = dcBadge,
                                routeBadge = routeBadge
                            )
                            ws.closeNow()
                            break
                        }
                    } else if (recentlyActive && (now - recvAt) >= WS_PING_IDLE_MS) {
                        try {
                            if (ws.trySendPing()) {
                                recvSnapshotBeforePing = recvAt
                                pingInFlightSinceMs = now
                                lastPingSentAtMs.set(now)
                            }
                        } catch (_: Exception) {
                            closeReason.set("ping-write-err")
                            ws.closeNow()
                            break
                        }
                    }
                }
            } catch (_: CancellationException) {
            } catch (_: ClosedReceiveChannelException) {
            }
        }

        try {
            select<Unit> {
                upWriteJob.onJoin {}
                downJob.onJoin {}
            }
        } finally {
            val reason = closeReason.get()
            watchdogJob.cancel()
            watchdogWakeup.close()
            sendQueue.close()
            upReadJob.cancel()
            upWriteJob.cancel()
            downJob.cancel()
            val totalUpFinal = upBytes.get()
            val elapsedMs = monoMs() - startedMs
            // If direct WS Pool returned 0 bytes on a stalled/aborted upload (even if client timed out first),
            // quarantine WS Pool so subsequent retries go straight to working Cloudflare tunnels.
            if (routeBadge == "WS Pool" && totalUpFinal > 0L && downBytes == 0L &&
                (reason != "normal" || elapsedMs >= 4_000L)
            ) {
                scope.launch { wsPool?.reportSessionStall(if (reason == "normal") "client-timeout-0b" else reason) }
            }
            val elapsedSec = elapsedMs / 1000.0
            ProxyLogger.debug(
                "[$label] $dcBadge WS session closed ($reason): " +
                    "^${ProxyConstants.humanBytes(totalUpFinal)} (${upPackets.get()} pkts) " +
                    "v${ProxyConstants.humanBytes(downBytes)} (${downPackets.get()} pkts) in ${"%.1f".format(elapsedSec)}s",
                dcBadge = dcBadge,
                routeBadge = routeBadge
            )
            // Always close clientStream + raw upstream socket immediately so blocked I/O threads exit in < 1ms
            clientStream.close()
            if (reason == "normal") {
                runCatching { ws.close() }
            } else {
                ws.closeNow()
            }
        }
    }

    private suspend fun bridgeTcpReencrypt(
        clientStream: ClientStream,
        remoteSocket: Socket,
        ctx: CryptoCtx
    ) = coroutineScope {
        val remoteIn = BufferedInputStream(remoteSocket.getInputStream(), STREAM_IO_BUFFER_BYTES)
        val remoteOut = remoteSocket.getOutputStream()
        val firstUpAtMs = AtomicLong(0L)
        val lastUpAtMs = AtomicLong(0L)
        val lastDownAtMs = AtomicLong(monoMs())
        val downBytes = AtomicLong(0L)
        val watchdogWakeup = Channel<Unit>(capacity = Channel.CONFLATED)

        val upJob = launch(ProxyDispatchers.network) {
            val buf = ByteArray(STREAM_IO_BUFFER_BYTES)
            try {
                while (isActive) {
                    val n = clientStream.read(buf)
                    if (n <= 0) break
                    val now = monoMs()
                    markTrafficActivity(bytes = n, now = now)
                    val wasFirst = firstUpAtMs.compareAndSet(0L, now)
                    lastUpAtMs.set(now)
                    if (wasFirst || (now - lastDownAtMs.get()) >= WS_POST_IDLE_GAP_MS) {
                        watchdogWakeup.trySend(Unit)
                    }
                    stats.bytesUp.addAndGet(n.toLong())
                    val plain = ctx.cltDec.update(buf, 0, n)
                    val enc = ctx.tgEnc.update(plain)
                    remoteOut.write(enc)
                    remoteOut.flush()
                }
            } catch (_: Exception) {
            }
        }

        val downJob = launch(ProxyDispatchers.network) {
            val buf = ByteArray(STREAM_IO_BUFFER_BYTES)
            try {
                while (isActive) {
                    val n = remoteIn.read(buf)
                    if (n <= 0) break
                    val now = monoMs()
                    markTrafficActivity(bytes = n, now = now)
                    lastDownAtMs.set(now)
                    downBytes.addAndGet(n.toLong())
                    stats.bytesDown.addAndGet(n.toLong())
                    val plain = ctx.tgDec.update(buf, 0, n)
                    val enc = ctx.cltEnc.update(plain)
                    clientStream.writeAll(enc)
                }
            } catch (_: Exception) {
            }
        }

        val watchdogJob = launch(Dispatchers.Default) {
            try {
                while (isActive && !remoteSocket.isClosed) {
                    val firstUpBefore = firstUpAtMs.get()
                    val lastUpBefore = lastUpAtMs.get()
                    val lastDownBefore = lastDownAtMs.get()
                    val awaitingReply = (firstUpBefore > 0L && downBytes.get() == 0L) ||
                        (lastUpBefore > lastDownBefore && (lastUpBefore - lastDownBefore) >= WS_POST_IDLE_GAP_MS)
                    val closedSignal = if (awaitingReply) {
                        withTimeoutOrNull(WATCHDOG_ACTIVE_POLL_MS) {
                            watchdogWakeup.receiveCatching().isClosed
                        } == true
                    } else {
                        watchdogWakeup.receiveCatching().isClosed
                    }
                    if (closedSignal || !isActive || remoteSocket.isClosed) break
                    val now = monoMs()
                    val firstUp = firstUpAtMs.get()
                    val lastUp = lastUpAtMs.get()
                    val lastDown = lastDownAtMs.get()
                    if (firstUp > 0L && downBytes.get() == 0L && (now - firstUp) >= WS_FIRST_REPLY_TIMEOUT_MS) {
                        runCatching { remoteSocket.close() }
                        break
                    }
                    if (lastUp > lastDown &&
                        (lastUp - lastDown) >= WS_POST_IDLE_GAP_MS &&
                        (now - lastUp) >= WS_POST_IDLE_REPLY_TIMEOUT_MS
                    ) {
                        runCatching { remoteSocket.close() }
                        scope.launch { flushStalePoolsAfterIdle(triggerAutoProbe = false, probeReason = "tcp-stale-wakeup") }
                        break
                    }
                }
            } catch (_: CancellationException) {
            } catch (_: ClosedReceiveChannelException) {
            }
        }

        try {
            select<Unit> {
                upJob.onJoin {}
                downJob.onJoin {}
            }
        } finally {
            watchdogJob.cancel()
            watchdogWakeup.close()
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
