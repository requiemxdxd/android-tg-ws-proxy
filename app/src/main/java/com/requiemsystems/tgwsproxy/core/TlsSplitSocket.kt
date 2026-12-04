package com.requiemsystems.tgwsproxy.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

enum class TlsSplitMode(val prefValue: String, val shortLabel: String) {
    AUTO("auto", "Авто"),
    OFF("off", "Выкл"),
    TLS_RECORD("tlsrec", "TLS-rec"),
    SNI("sni", "SNI"),
    HEADER_2B("2b", "2B");

    val isSplitting: Boolean
        get() = this == TLS_RECORD || this == SNI || this == HEADER_2B

    companion object {
        fun fromPref(raw: String?): TlsSplitMode = when (raw?.trim()?.lowercase()) {
            "off", "false", "none" -> OFF
            "tlsrec", "record", "tls_record" -> TLS_RECORD
            "sni", "true" -> SNI
            "2b", "header", "header_2b" -> HEADER_2B
            else -> AUTO
        }
    }
}

/**
 * Splits the first outgoing TLS ClientHello record via a real loopback `Socket` relay:
 * - [TlsSplitMode.TLS_RECORD]: fragments the single ClientHello handshake into two valid
 *   RFC-compliant TLS records (`0x16 0x03 ...`) right inside the SNI hostname — immune to
 *   TCP coalescing/NAT reassembly and effective against single-record DPI parsers.
 * - [TlsSplitMode.SNI]: splits the TCP stream inside the SNI hostname with `TCP_NODELAY` + 4ms pause.
 * - [TlsSplitMode.HEADER_2B]: splits after byte 2 of the TLS record header (`split-pos=2`).
 *
 * Extending `Socket` and calling `super.connect(loopback)` gives Android Conscrypt (BoringSSL)
 * a real kernel `FileDescriptor` so JNI TLS handshakes always pass through the splitter for
 * both `RawWebSocket` and `OkHttp` (`CfH2Pool`).
 */
object TlsSplitRelay {
    // 15ms once per ClientHello prevents Android LTE/Wi-Fi TX coalescing without hurting UX
    private const val SPLIT_PAUSE_MS = 15L
    private const val COPY_BUF_SIZE = 32 * 1024

    private val threadCounter = AtomicInteger(1)
    private val relayPool = Executors.newCachedThreadPool { r ->
        Thread(r, "tls-split-${threadCounter.getAndIncrement()}").apply {
            isDaemon = true
        }
    }

    /**
     * Parses a TLS Handshake ClientHello record and returns a byte offset strictly inside
     * the SNI hostname extension (`0x0000`).
     *
     * Returns `-1` if [buf] does not start with a TLS ClientHello record.
     * Falls back to offset `2` if SNI cannot be located inside [len] bytes.
     */
    fun findClientHelloSplitOffset(buf: ByteArray, len: Int): Int {
        if (len < 6) return -1
        val contentType = buf[0].toInt() and 0xFF
        val versionMajor = buf[1].toInt() and 0xFF
        val handshakeType = buf[5].toInt() and 0xFF
        if (contentType != 0x16 || versionMajor != 0x03 || handshakeType != 0x01) {
            return -1
        }

        // TLS record header (5) + handshake header (4) + client_version (2) + random (32) = 43
        var pos = 43
        if (pos >= len) return 2

        val sessionIdLen = buf[pos].toInt() and 0xFF
        pos += 1 + sessionIdLen
        if (pos + 2 > len) return 2

        val cipherSuitesLen = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
        pos += 2 + cipherSuitesLen
        if (pos + 1 > len) return 2

        val compressionLen = buf[pos].toInt() and 0xFF
        pos += 1 + compressionLen
        if (pos + 2 > len) return 2

        val extensionsLen = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
        pos += 2
        val extensionsEnd = minOf(len, pos + extensionsLen)

        while (pos + 4 <= extensionsEnd) {
            val extType = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
            val extLen = ((buf[pos + 2].toInt() and 0xFF) shl 8) or (buf[pos + 3].toInt() and 0xFF)
            pos += 4
            if (pos + extLen > extensionsEnd) break

            if (extType == 0x0000 && extLen >= 5) {
                val nameType = buf[pos + 2].toInt() and 0xFF
                val hostLen = ((buf[pos + 3].toInt() and 0xFF) shl 8) or (buf[pos + 4].toInt() and 0xFF)
                val hostStart = pos + 5
                if (nameType == 0x00 && hostLen >= 2 && hostStart + hostLen <= pos + extLen) {
                    return hostStart + (hostLen / 2)
                }
            }
            pos += extLen
        }

        return 2
    }

    /**
     * Fragments a single TLS ClientHello record into two valid TLS records split inside SNI.
     * Returns `Pair(firstRecordBytes, secondRecordAndTailBytes)`, or `null` if [buf] is not
     * a complete single ClientHello record.
     */
    fun splitIntoTwoTlsRecords(buf: ByteArray, len: Int): Pair<ByteArray, ByteArray>? {
        if (len < 10) return null
        val contentType = buf[0].toInt() and 0xFF
        val verMajor = buf[1].toInt() and 0xFF
        val verMinor = buf[2].toInt() and 0xFF
        val handshakeType = buf[5].toInt() and 0xFF
        if (contentType != 0x16 || verMajor != 0x03 || handshakeType != 0x01) {
            return null
        }
        val recordLen = ((buf[3].toInt() and 0xFF) shl 8) or (buf[4].toInt() and 0xFF)
        val recordEnd = 5 + recordLen
        if (recordLen < 8 || recordEnd > len) return null

        val sniOffset = findClientHelloSplitOffset(buf, recordEnd)
        val splitOffset = if (sniOffset in 6 until recordEnd) sniOffset else (5 + recordLen / 2)
        val payload1Len = splitOffset - 5
        val payload2Len = recordLen - payload1Len
        if (payload1Len <= 0 || payload2Len <= 0) return null

        val rec1 = ByteArray(5 + payload1Len)
        rec1[0] = 0x16
        rec1[1] = verMajor.toByte()
        rec1[2] = verMinor.toByte()
        rec1[3] = ((payload1Len ushr 8) and 0xFF).toByte()
        rec1[4] = (payload1Len and 0xFF).toByte()
        System.arraycopy(buf, 5, rec1, 5, payload1Len)

        val tailLen = len - recordEnd
        val rec2 = ByteArray(5 + payload2Len + tailLen)
        rec2[0] = 0x16
        rec2[1] = verMajor.toByte()
        rec2[2] = verMinor.toByte()
        rec2[3] = ((payload2Len ushr 8) and 0xFF).toByte()
        rec2[4] = (payload2Len and 0xFF).toByte()
        System.arraycopy(buf, splitOffset, rec2, 5, payload2Len)
        if (tailLen > 0) {
            System.arraycopy(buf, recordEnd, rec2, 5 + payload2Len, tailLen)
        }

        return rec1 to rec2
    }

    internal fun startBridge(localPeer: Socket, upstream: Socket, mode: TlsSplitMode) {
        relayPool.execute {
            try {
                relayClientToUpstream(localPeer.getInputStream(), upstream.getOutputStream(), mode)
            } catch (_: Throwable) {
            } finally {
                runCatching { upstream.close() }
                runCatching { localPeer.close() }
            }
        }
        relayPool.execute {
            try {
                relayTransparent(upstream.getInputStream(), localPeer.getOutputStream())
            } catch (_: Throwable) {
            } finally {
                runCatching { localPeer.close() }
                runCatching { upstream.close() }
            }
        }
    }

    private fun pauseBetweenChunks() {
        try {
            Thread.sleep(SPLIT_PAUSE_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun relayClientToUpstream(input: InputStream, output: OutputStream, mode: TlsSplitMode) {
        val buf = ByteArray(COPY_BUF_SIZE)
        val firstRead = input.read(buf)
        if (firstRead <= 0) return

        when (mode) {
            TlsSplitMode.TLS_RECORD -> {
                val pair = splitIntoTwoTlsRecords(buf, firstRead)
                if (pair != null) {
                    output.write(pair.first)
                    output.flush()
                    pauseBetweenChunks()
                    output.write(pair.second)
                    output.flush()
                } else {
                    writeTcpSplit(buf, firstRead, findClientHelloSplitOffset(buf, firstRead), output)
                }
            }
            TlsSplitMode.HEADER_2B -> {
                val isClientHello = findClientHelloSplitOffset(buf, firstRead) > 0
                val splitAt = if (isClientHello && firstRead > 2) 2 else -1
                writeTcpSplit(buf, firstRead, splitAt, output)
            }
            TlsSplitMode.SNI -> {
                val splitAt = findClientHelloSplitOffset(buf, firstRead)
                writeTcpSplit(buf, firstRead, splitAt, output)
            }
            TlsSplitMode.OFF, TlsSplitMode.AUTO -> {
                output.write(buf, 0, firstRead)
                output.flush()
            }
        }

        relayTransparent(input, output, buf)
    }

    private fun writeTcpSplit(buf: ByteArray, len: Int, splitAt: Int, output: OutputStream) {
        if (splitAt in 1 until len) {
            output.write(buf, 0, splitAt)
            output.flush()
            pauseBetweenChunks()
            output.write(buf, splitAt, len - splitAt)
            output.flush()
        } else {
            output.write(buf, 0, len)
            output.flush()
        }
    }

    private fun relayTransparent(
        input: InputStream,
        output: OutputStream,
        sharedBuf: ByteArray = ByteArray(COPY_BUF_SIZE)
    ) {
        while (true) {
            val n = input.read(sharedBuf)
            if (n <= 0) break
            output.write(sharedBuf, 0, n)
            output.flush()
        }
    }
}

class TlsSplitSocket(
    private val mode: TlsSplitMode = TlsSplitMode.SNI,
    private val bufferSize: Int = 256 * 1024
) : Socket() {
    @Volatile
    private var upstream: Socket? = null
    @Volatile
    private var localPeer: Socket? = null

    override fun connect(endpoint: SocketAddress) {
        connect(endpoint, 10_000)
    }

    override fun connect(endpoint: SocketAddress, timeout: Int) {
        val remoteAddr = endpoint as? InetSocketAddress
            ?: throw IOException("Unsupported endpoint: $endpoint")

        val up = Socket()
        RawWebSocket.configureSocket(up, bufferSize, soTimeoutMs = timeout.coerceAtLeast(0))
        try {
            up.connect(remoteAddr, timeout)
            up.soTimeout = 0
            upstream = up

            val loopback = InetAddress.getLoopbackAddress()
            val srv = ServerSocket(0, 1, loopback)
            try {
                val localPort = srv.localPort
                super.connect(InetSocketAddress(loopback, localPort), 2_000)
                runCatching { this.tcpNoDelay = true }
                val peer = srv.accept()
                RawWebSocket.configureSocket(peer, bufferSize, soTimeoutMs = 0)
                localPeer = peer
                TlsSplitRelay.startBridge(peer, up, mode)
            } finally {
                runCatching { srv.close() }
            }
        } catch (t: Throwable) {
            runCatching { localPeer?.close() }
            runCatching { up.close() }
            runCatching { super.close() }
            throw t
        }
    }

    override fun close() {
        runCatching { upstream?.close() }
        runCatching { localPeer?.close() }
        super.close()
    }
}

class TlsSplitSocketFactory(
    private val mode: TlsSplitMode = TlsSplitMode.SNI,
    private val bufferSize: Int = 256 * 1024
) : SocketFactory() {
    override fun createSocket(): Socket = TlsSplitSocket(mode, bufferSize)

    override fun createSocket(host: String, port: Int): Socket =
        TlsSplitSocket(mode, bufferSize).apply { connect(InetSocketAddress(host, port), 10_000) }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        createSocket(host, port)

    override fun createSocket(host: InetAddress, port: Int): Socket =
        TlsSplitSocket(mode, bufferSize).apply { connect(InetSocketAddress(host, port), 10_000) }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        createSocket(address, port)
}
