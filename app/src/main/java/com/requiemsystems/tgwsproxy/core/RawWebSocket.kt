package com.requiemsystems.tgwsproxy.core

import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.coroutineContext
import kotlin.experimental.xor

class TcpConnectTimeoutException(message: String) : SocketTimeoutException(message)
class TlsHandshakeTimeoutException(message: String) : SocketTimeoutException(message)

class WsHandshakeError(
    val statusCode: Int,
    val statusLine: String,
    val headers: Map<String, String> = emptyMap(),
    val location: String? = null
) : IOException("HTTP $statusCode: $statusLine") {
    val isRedirect: Boolean
        get() = statusCode in intArrayOf(301, 302, 303, 307, 308)
}

/**
 * RFC 6455 binary WebSocket client with:
 * - Minimal HTTP/1.1 Upgrade request (`Sec-WebSocket-Protocol: binary`, no `User-Agent`)
 * - Custom `SNIHostName` for SNI fronting (`sni="sprinthost.ru"`, `checkHostname=false`)
 * - Single-allocation masked frame builder optimized for 512 KB media chunks
 */
class RawWebSocket private constructor(
    private val socket: Socket,
    private val rawSocket: Socket,
    private val input: InputStream,
    private val output: OutputStream
) {
    private val closed = AtomicBoolean(false)
    private val writeMutex = Mutex()
    private val fragBuffer = ByteArrayOutputStream()

    @Volatile
    var lastRecvMonoMs: Long = System.nanoTime() / 1_000_000L
        private set

    @Volatile
    var writeInFlightSinceMs: Long = 0L
        private set

    val isClosed: Boolean
        get() = closed.get() || socket.isClosed || rawSocket.isClosed ||
            !socket.isConnected || socket.isInputShutdown || socket.isOutputShutdown

    /**
     * Checks whether a pooled idle WebSocket is still clean before handing it to a client.
     * If the upstream server already sent an unsolicited OP_CLOSE frame while idle,
     * `input.available() > 0` catches it in 0 ms before Telegram wastes an upload chunk on it.
     */
    fun isHealthyForPool(): Boolean {
        if (isClosed) return false
        return runCatching { input.available() == 0 }.getOrDefault(false)
    }

    /**
     * Non-blocking WS PING probe: skips immediately if an upload write currently holds [writeMutex],
     * eliminating any possibility of deadlocking the session watchdog on a stalled TCP write.
     */
    suspend fun trySendPing(): Boolean = withContext(ProxyDispatchers.network) {
        if (closed.get()) return@withContext false
        if (!writeMutex.tryLock()) return@withContext false
        try {
            if (closed.get()) return@withContext false
            val frame = buildFrame(OP_PING, byteArrayOf(0x54, 0x47), mask = true)
            writeInFlightSinceMs = System.nanoTime() / 1_000_000L
            output.write(frame)
            output.flush()
            true
        } catch (e: IOException) {
            closed.set(true)
            throw e
        } finally {
            writeInFlightSinceMs = 0L
            writeMutex.unlock()
        }
    }

    suspend fun sendPing() = withContext(ProxyDispatchers.network) {
        if (closed.get()) throw IOException("WebSocket closed")
        val frame = buildFrame(OP_PING, byteArrayOf(0x54, 0x47), mask = true)
        writeMutex.withLock {
            writeInFlightSinceMs = System.nanoTime() / 1_000_000L
            try {
                output.write(frame)
                output.flush()
            } catch (e: IOException) {
                closed.set(true)
                throw e
            } finally {
                writeInFlightSinceMs = 0L
            }
        }
    }

    suspend fun sendInit(data: ByteArray) {
        try {
            withTimeout(10_000L) {
                send(data)
            }
        } catch (t: Throwable) {
            closeNow()
            throw t
        }
    }

    suspend fun send(data: ByteArray) = withContext(ProxyDispatchers.network) {
        if (closed.get()) throw IOException("WebSocket closed")
        val frame = buildFrame(OP_BINARY, data, mask = true)
        writeMutex.withLock {
            writeInFlightSinceMs = System.nanoTime() / 1_000_000L
            try {
                output.write(frame)
                output.flush()
            } catch (e: IOException) {
                closed.set(true)
                throw e
            } finally {
                writeInFlightSinceMs = 0L
            }
        }
    }

    suspend fun sendBatch(parts: List<ByteArray>) = withContext(ProxyDispatchers.network) {
        if (parts.isEmpty()) return@withContext
        if (closed.get()) throw IOException("WebSocket closed")
        writeMutex.withLock {
            writeInFlightSinceMs = System.nanoTime() / 1_000_000L
            try {
                for (part in parts) {
                    output.write(buildFrame(OP_BINARY, part, mask = true))
                }
                output.flush()
            } catch (e: IOException) {
                closed.set(true)
                throw e
            } finally {
                writeInFlightSinceMs = 0L
            }
        }
    }

    suspend fun recv(): ByteArray? = withContext(ProxyDispatchers.network) {
        while (!closed.get()) {
            val frame = try {
                readFrame(input)
            } catch (e: EOFException) {
                closed.set(true)
                return@withContext null
            } catch (e: IOException) {
                closed.set(true)
                throw e
            }
            lastRecvMonoMs = System.nanoTime() / 1_000_000L

            when (frame.opcode) {
                OP_CLOSE -> {
                    closed.set(true)
                    val (code, reason) = parseClose(frame.payload)
                    ProxyLogger.debug("WS OP_CLOSE from upstream: code=$code reason=$reason")
                    val echo = if (frame.payload.size >= 2) frame.payload.copyOfRange(0, 2) else ByteArray(0)
                    runCatching {
                        writeMutex.withLock {
                            output.write(buildFrame(OP_CLOSE, echo, mask = true))
                            output.flush()
                        }
                    }
                    return@withContext null
                }
                OP_PING -> {
                    runCatching {
                        if (writeMutex.tryLock()) {
                            try {
                                output.write(buildFrame(OP_PONG, frame.payload, mask = true))
                                output.flush()
                            } finally {
                                writeMutex.unlock()
                            }
                        }
                    }
                }
                OP_PONG -> Unit
                OP_CONT, OP_TEXT, OP_BINARY -> {
                    if (frame.fin && fragBuffer.size() == 0) {
                        return@withContext frame.payload
                    }
                    if (fragBuffer.size() + frame.payload.size > MAX_MESSAGE_LEN) {
                        fragBuffer.reset()
                        closed.set(true)
                        throw IOException("WS message too large")
                    }
                    fragBuffer.write(frame.payload)
                    if (frame.fin) {
                        val message = fragBuffer.toByteArray()
                        fragBuffer.reset()
                        return@withContext message
                    }
                }
            }
        }
        null
    }

    suspend fun close() = withContext(ProxyDispatchers.network) {
        if (closed.compareAndSet(false, true)) {
            runCatching {
                withTimeout(CLOSE_TIMEOUT_MS) {
                    if (writeMutex.tryLock()) {
                        try {
                            output.write(buildFrame(OP_CLOSE, ByteArray(0), mask = true))
                            output.flush()
                        } finally {
                            writeMutex.unlock()
                        }
                    }
                }
            }
        }
        runCatching { rawSocket.close() }
        if (socket !== rawSocket) {
            runCatching { socket.close() }
        }
    }

    /**
     * Immediately aborts the underlying kernel TCP socket FIRST so Android Conscrypt SSLSocket
     * threads blocked in `write()` or `read()` wake up in < 1 ms instead of deadlocking on sslLock.
     */
    fun closeNow() {
        closed.set(true)
        runCatching { rawSocket.close() }
        if (socket !== rawSocket) {
            runCatching { socket.close() }
        }
    }

    companion object {
        const val OP_CONT = 0x0
        const val OP_TEXT = 0x1
        const val OP_BINARY = 0x2
        const val OP_CLOSE = 0x8
        const val OP_PING = 0x9
        const val OP_PONG = 0xA

        const val MAX_MESSAGE_LEN = 16 * 1024 * 1024
        const val CLOSE_TIMEOUT_MS = 2_000L

        private val sharedSslContext: SSLContext by lazy {
            SSLContext.getInstance("TLS").apply {
                init(null, null, null)
                // Enable larger TLS 1.3 PSK / session ticket cache for 1-RTT reconnects after idle
                runCatching {
                    clientSessionContext?.sessionCacheSize = 64
                    clientSessionContext?.sessionTimeout = 3600
                }
            }
        }

        private val sslSocketFactory: SSLSocketFactory by lazy {
            sharedSslContext.socketFactory
        }

        private val closeReasons = mapOf(
            1000 to "normal",
            1001 to "going_away",
            1002 to "protocol_error",
            1003 to "unsupported_data",
            1006 to "abnormal",
            1007 to "bad_data",
            1008 to "policy_violation",
            1009 to "too_big",
            1010 to "missing_extension",
            1011 to "internal_error"
        )

        data class DecodedFrame(val opcode: Int, val payload: ByteArray, val fin: Boolean)

        internal fun wrapConnectedSocketForTest(socket: Socket): RawWebSocket =
            RawWebSocket(
                socket = socket,
                rawSocket = socket,
                input = BufferedInputStream(socket.getInputStream(), 65536),
                output = BufferedOutputStream(socket.getOutputStream(), 65536)
            )

        suspend fun connect(
            host: String,
            domain: String,
            timeoutMs: Long = 10_000L,
            path: String = ProxyConstants.WS_PATH,
            sni: String? = null,
            secure: Boolean = true,
            tlsSplitMode: TlsSplitMode = TlsSplitMode.OFF,
            bufferSize: Int = 256 * 1024
        ): RawWebSocket = withContext(ProxyDispatchers.network) {
            val effectiveSni = sni ?: domain
            val checkHostname = (sni == null)
            val port = if (secure) 443 else 80
            val connectTimeoutMs = timeoutMs.coerceIn(500L, 10_000L).toInt()
            val deadlineMs = System.currentTimeMillis() + timeoutMs

            val activeRawSocket = AtomicReference<Socket?>(null)
            val activeTransportSocket = AtomicReference<Socket?>(null)
            fun closeActiveSockets() {
                val rawSock = activeRawSocket.getAndSet(null)
                val transportSock = activeTransportSocket.getAndSet(null)
                runCatching { rawSock?.close() }
                if (transportSock != null && transportSock !== rawSock) {
                    runCatching { transportSock.close() }
                }
            }
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    closeActiveSockets()
                }
            }
            try {
                val resolvedIp = DnsResolver.resolvePreferIpv4(host)
                val raw: Socket = if (secure && tlsSplitMode.isSplitting) {
                    TlsSplitSocket(mode = tlsSplitMode, bufferSize = bufferSize)
                } else {
                    Socket()
                }
                activeRawSocket.set(raw)
                activeTransportSocket.set(raw)
                configureSocket(raw, bufferSize, connectTimeoutMs)
                try {
                    raw.connect(InetSocketAddress(resolvedIp, port), connectTimeoutMs)
                } catch (e: SocketTimeoutException) {
                    DnsResolver.invalidate(host)
                    throw TcpConnectTimeoutException(e.message ?: "TCP connect timed out")
                } catch (e: IOException) {
                    DnsResolver.invalidate(host)
                    throw e
                }

                val transportSocket: Socket = if (secure) {
                    val ssl = sslSocketFactory.createSocket(raw, effectiveSni, port, true) as SSLSocket
                    activeTransportSocket.set(ssl)
                    val params: SSLParameters = ssl.sslParameters
                    runCatching {
                        if (!ProxyConstants.isValidIpv4(effectiveSni)) {
                            params.serverNames = listOf(SNIHostName(effectiveSni))
                        }
                    }
                    ssl.sslParameters = params
                    val remBeforeTls = (deadlineMs - System.currentTimeMillis()).coerceAtLeast(500L).toInt()
                    ssl.soTimeout = remBeforeTls
                    try {
                        ssl.startHandshake()
                    } catch (e: SocketTimeoutException) {
                        DnsResolver.invalidate(host)
                        throw TlsHandshakeTimeoutException(e.message ?: "TLS handshake timed out")
                    }

                    if (checkHostname && !ProxyConstants.isValidIpv4(domain)) {
                        val verified = HttpsURLConnection.getDefaultHostnameVerifier().verify(domain, ssl.session)
                        if (!verified) {
                            throw SSLException("Hostname verification failed for $domain")
                        }
                    }
                    ssl
                } else {
                    raw
                }

                val remForUpgrade = (deadlineMs - System.currentTimeMillis()).coerceAtLeast(500L).toInt()
                transportSocket.soTimeout = remForUpgrade

                val wsKey = try {
                    Base64.encodeToString(randomBytes(16), Base64.NO_WRAP)
                } catch (_: Throwable) {
                    encodeBase64Fallback(randomBytes(16))
                }

                val req = buildString {
                    append("GET ").append(path).append(" HTTP/1.1\r\n")
                    append("Host: ").append(domain).append("\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
                    append("Sec-WebSocket-Version: 13\r\n")
                    append("Sec-WebSocket-Protocol: binary\r\n")
                    append("\r\n")
                }

                val streamBuf = maxOf(131_072, bufferSize)
                val inp = BufferedInputStream(transportSocket.getInputStream(), streamBuf)
                val out = BufferedOutputStream(transportSocket.getOutputStream(), streamBuf)
                out.write(req.toByteArray(Charsets.US_ASCII))
                out.flush()

                val responseLines = ArrayList<String>()
                while (true) {
                    val line = readHttpHeaderLine(inp) ?: break
                    val trimmed = line.trimEnd('\r', '\n')
                    if (trimmed.isEmpty()) break
                    responseLines.add(trimmed)
                    if (responseLines.size > 100) {
                        throw IOException("Too many HTTP response headers")
                    }
                }

                if (responseLines.isEmpty()) {
                    throw WsHandshakeError(0, "empty response")
                }

                val firstLine = responseLines[0]
                val parts = firstLine.split(' ', limit = 3)
                val statusCode = if (parts.size >= 2) parts[1].toIntOrNull() ?: 0 else 0

                if (statusCode == 101) {
                    cancelHandle?.dispose()
                    activeRawSocket.set(null)
                    activeTransportSocket.set(null)
                    if (coroutineContext[Job]?.isCancelled == true) {
                        runCatching { raw.close() }
                        if (transportSocket !== raw) runCatching { transportSocket.close() }
                        throw CancellationException("WebSocket connect cancelled")
                    }
                    transportSocket.soTimeout = 0
                    return@withContext RawWebSocket(transportSocket, raw, inp, out)
                }

                val headers = LinkedHashMap<String, String>()
                for (i in 1 until responseLines.size) {
                    val hl = responseLines[i]
                    val colon = hl.indexOf(':')
                    if (colon > 0) {
                        val k = hl.substring(0, colon).trim().lowercase(Locale.ROOT)
                        val v = hl.substring(colon + 1).trim()
                        headers[k] = v
                    }
                }
                throw WsHandshakeError(
                    statusCode = statusCode,
                    statusLine = firstLine,
                    headers = headers,
                    location = headers["location"]
                )
            } catch (t: Throwable) {
                cancelHandle?.dispose()
                closeActiveSockets()
                throw t
            }
        }

        fun configureSocket(socket: Socket, bufferSize: Int, soTimeoutMs: Int = 0) {
            runCatching { socket.tcpNoDelay = true }
            runCatching { socket.keepAlive = true }
            if (bufferSize > 0) {
                runCatching { socket.receiveBufferSize = bufferSize }
                runCatching { socket.sendBufferSize = bufferSize }
            }
            if (soTimeoutMs >= 0) {
                runCatching { socket.soTimeout = soTimeoutMs }
            }
        }

        fun xorMaskInPlace(data: ByteArray, mask: ByteArray) {
            val m0 = mask[0]
            val m1 = mask[1]
            val m2 = mask[2]
            val m3 = mask[3]
            var i = 0
            val limit = data.size - 3
            while (i < limit) {
                data[i] = data[i] xor m0
                data[i + 1] = data[i + 1] xor m1
                data[i + 2] = data[i + 2] xor m2
                data[i + 3] = data[i + 3] xor m3
                i += 4
            }
            while (i < data.size) {
                data[i] = data[i] xor mask[i and 3]
                i++
            }
        }

        /**
         * Single-allocation RFC 6455 frame builder: avoids intermediate copy of 512 KB media chunks
         * and uses ThreadLocalRandom for non-blocking mask generation.
         */
        fun buildFrame(opcode: Int, data: ByteArray, mask: Boolean = true): ByteArray {
            val length = data.size
            val lenHeaderSize = when {
                length < 126 -> 2
                length < 65536 -> 4
                else -> 10
            }
            val maskSize = if (mask) 4 else 0
            val frame = ByteArray(lenHeaderSize + maskSize + length)
            var pos = 0

            frame[pos++] = (0x80 or (opcode and 0x0F)).toByte()
            val maskBit = if (mask) 0x80 else 0
            when {
                length < 126 -> {
                    frame[pos++] = (maskBit or length).toByte()
                }
                length < 65536 -> {
                    frame[pos++] = (maskBit or 126).toByte()
                    frame[pos++] = ((length ushr 8) and 0xFF).toByte()
                    frame[pos++] = (length and 0xFF).toByte()
                }
                else -> {
                    frame[pos++] = (maskBit or 127).toByte()
                    val lenLong = length.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        frame[pos++] = ((lenLong ushr shift) and 0xFFL).toByte()
                    }
                }
            }

            if (mask) {
                val maskInt = ThreadLocalRandom.current().nextInt()
                val m0 = ((maskInt ushr 24) and 0xFF).toByte()
                val m1 = ((maskInt ushr 16) and 0xFF).toByte()
                val m2 = ((maskInt ushr 8) and 0xFF).toByte()
                val m3 = (maskInt and 0xFF).toByte()
                frame[pos++] = m0
                frame[pos++] = m1
                frame[pos++] = m2
                frame[pos++] = m3

                var i = 0
                val limit = length - 3
                while (i < limit) {
                    frame[pos + i] = data[i] xor m0
                    frame[pos + i + 1] = data[i + 1] xor m1
                    frame[pos + i + 2] = data[i + 2] xor m2
                    frame[pos + i + 3] = data[i + 3] xor m3
                    i += 4
                }
                while (i < length) {
                    val m = when (i and 3) {
                        0 -> m0
                        1 -> m1
                        2 -> m2
                        else -> m3
                    }
                    frame[pos + i] = data[i] xor m
                    i++
                }
            } else if (length > 0) {
                System.arraycopy(data, 0, frame, pos, length)
            }
            return frame
        }

        fun readFrame(inp: InputStream): DecodedFrame {
            val hdr = readExact(inp, 2)
            val fin = (hdr[0].toInt() and 0x80) != 0
            val opcode = hdr[0].toInt() and 0x0F
            val isMasked = (hdr[1].toInt() and 0x80) != 0
            var length = (hdr[1].toInt() and 0x7F).toLong()
            if (length == 126L) {
                val ext = readExact(inp, 2)
                length = (((ext[0].toInt() and 0xFF) shl 8) or (ext[1].toInt() and 0xFF)).toLong()
            } else if (length == 127L) {
                val ext = readExact(inp, 8)
                length = ByteBuffer.wrap(ext).long
            }
            if (length < 0L || length > MAX_MESSAGE_LEN) {
                throw IOException("WS frame too large: $length bytes")
            }
            val maskKey = if (isMasked) readExact(inp, 4) else null
            val payload = if (length > 0) readExact(inp, length.toInt()) else ByteArray(0)
            if (maskKey != null && payload.isNotEmpty()) {
                xorMaskInPlace(payload, maskKey)
            }
            return DecodedFrame(opcode, payload, fin)
        }

        private fun readExact(inp: InputStream, n: Int): ByteArray {
            val buf = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = inp.read(buf, off, n - off)
                if (r < 0) throw EOFException("Unexpected EOF ($off/$n)")
                off += r
            }
            return buf
        }

        private fun readHttpHeaderLine(inp: InputStream): String? {
            val sb = ByteArrayOutputStream(128)
            while (true) {
                val b = inp.read()
                if (b < 0) {
                    return if (sb.size() == 0) null else sb.toString("UTF-8")
                }
                sb.write(b)
                if (b == '\n'.code) break
                if (sb.size() > 16384) throw IOException("HTTP header line too long")
            }
            return sb.toString("UTF-8")
        }

        private fun encodeBase64Fallback(input: ByteArray): String {
            val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            val out = StringBuilder(((input.size + 2) / 3) * 4)
            var i = 0
            while (i < input.size) {
                val b0 = input[i].toInt() and 0xFF
                val hasB1 = i + 1 < input.size
                val hasB2 = i + 2 < input.size
                val b1 = if (hasB1) input[i + 1].toInt() and 0xFF else 0
                val b2 = if (hasB2) input[i + 2].toInt() and 0xFF else 0
                val triple = (b0 shl 16) or (b1 shl 8) or b2
                out.append(table[(triple ushr 18) and 0x3F])
                out.append(table[(triple ushr 12) and 0x3F])
                out.append(if (hasB1) table[(triple ushr 6) and 0x3F] else '=')
                out.append(if (hasB2) table[triple and 0x3F] else '=')
                i += 3
            }
            return out.toString()
        }

        private fun parseClose(payload: ByteArray): Pair<Int?, String> {
            if (payload.size < 2) return null to ""
            val code = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
            val text = if (payload.size > 2) String(payload, 2, payload.size - 2, Charsets.UTF_8) else ""
            val name = closeReasons[code]
            val formatted = when {
                name != null && text.isNotEmpty() -> "$text ($name)"
                name != null -> name
                else -> text
            }
            return code to formatted
        }
    }
}
