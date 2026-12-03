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

/**
 * Splits the first outgoing TLS ClientHello record into two separate TCP segments
 * (with `TCP_NODELAY` and a short flush gap) via a real loopback `Socket` relay.
 *
 * Why a loopback relay instead of wrapping `Socket.getOutputStream()`:
 * Android's Conscrypt (BoringSSL) `SSLSocket` operates directly on the underlying
 * socket's native `FileDescriptor` via JNI and bypasses Java `OutputStream` wrappers.
 * Extending `Socket` and calling `super.connect(loopback)` gives Conscrypt a genuine
 * kernel `FileDescriptor` while letting Kotlin split the ClientHello on the wire for
 * both `RawWebSocket` and `OkHttp` (`CfH2Pool`).
 */
object TlsSplitRelay {
    private const val SPLIT_PAUSE_MS = 4L
    private const val COPY_BUF_SIZE = 32 * 1024

    private val threadCounter = AtomicInteger(1)
    private val relayPool = Executors.newCachedThreadPool { r ->
        Thread(r, "tls-split-${threadCounter.getAndIncrement()}").apply {
            isDaemon = true
        }
    }

    /**
     * Parses a TLS Handshake ClientHello record and returns a byte offset right inside
     * the SNI hostname extension (`0x0000`) so stateless/single-packet SNI filters see
     * neither the full hostname in segment 1 nor a TLS record header in segment 2.
     *
     * Returns `-1` if [buf] does not start with a TLS ClientHello record.
     * Falls back to offset `2` (splitting inside the 5-byte TLS record header) if SNI
     * cannot be located within the captured bytes.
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

        // session_id
        val sessionIdLen = buf[pos].toInt() and 0xFF
        pos += 1 + sessionIdLen
        if (pos + 2 > len) return 2

        // cipher_suites
        val cipherSuitesLen = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
        pos += 2 + cipherSuitesLen
        if (pos + 1 > len) return 2

        // compression_methods
        val compressionLen = buf[pos].toInt() and 0xFF
        pos += 1 + compressionLen
        if (pos + 2 > len) return 2

        // extensions length
        val extensionsLen = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
        pos += 2
        val extensionsEnd = minOf(len, pos + extensionsLen)

        while (pos + 4 <= extensionsEnd) {
            val extType = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
            val extLen = ((buf[pos + 2].toInt() and 0xFF) shl 8) or (buf[pos + 3].toInt() and 0xFF)
            pos += 4
            if (pos + extLen > extensionsEnd) break

            if (extType == 0x0000 && extLen >= 5) {
                // server_name_list_len (2) + name_type (1, 0x00=host_name) + host_name_len (2)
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

    internal fun startBridge(localPeer: Socket, upstream: Socket) {
        relayPool.execute {
            try {
                relayClientToUpstream(localPeer.getInputStream(), upstream.getOutputStream())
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

    private fun relayClientToUpstream(input: InputStream, output: OutputStream) {
        val buf = ByteArray(COPY_BUF_SIZE)
        val firstRead = input.read(buf)
        if (firstRead <= 0) return

        val splitAt = findClientHelloSplitOffset(buf, firstRead)
        if (splitAt in 1 until firstRead) {
            output.write(buf, 0, splitAt)
            output.flush()
            try {
                Thread.sleep(SPLIT_PAUSE_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            output.write(buf, splitAt, firstRead - splitAt)
            output.flush()
        } else {
            output.write(buf, 0, firstRead)
            output.flush()
        }

        relayTransparent(input, output, buf)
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

class TlsSplitSocket(private val bufferSize: Int = 256 * 1024) : Socket() {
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
            // Keep long-lived relayed streams open; read timeouts are enforced on the client SSLSocket.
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
                TlsSplitRelay.startBridge(peer, up)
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

class TlsSplitSocketFactory(private val bufferSize: Int = 256 * 1024) : SocketFactory() {
    override fun createSocket(): Socket = TlsSplitSocket(bufferSize)

    override fun createSocket(host: String, port: Int): Socket =
        TlsSplitSocket(bufferSize).apply { connect(InetSocketAddress(host, port), 10_000) }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        createSocket(host, port)

    override fun createSocket(host: InetAddress, port: Int): Socket =
        TlsSplitSocket(bufferSize).apply { connect(InetSocketAddress(host, port), 10_000) }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        createSocket(address, port)
}
