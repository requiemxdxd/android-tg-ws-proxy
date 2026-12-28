package com.requiemsystems.tgwsproxy.core

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor
import kotlin.math.abs
import kotlin.random.Random

interface ClientStream {
    val label: String
    suspend fun read(buf: ByteArray, offset: Int = 0, len: Int = buf.size - offset): Int
    suspend fun readExactly(n: Int): ByteArray
    suspend fun writeAll(data: ByteArray, offset: Int = 0, len: Int = data.size - offset)
    fun close()
}

class PlainClientStream(
    private val socket: Socket,
    override val label: String,
    bufferSize: Int = 65536
) : ClientStream {
    private val input: InputStream = BufferedInputStream(socket.getInputStream(), bufferSize)
    private val output: OutputStream = BufferedOutputStream(socket.getOutputStream(), bufferSize)
    private val writeLock = Any()

    override suspend fun read(buf: ByteArray, offset: Int, len: Int): Int = withContext(ProxyDispatchers.network) {
        input.read(buf, offset, len)
    }

    override suspend fun readExactly(n: Int): ByteArray = withContext(ProxyDispatchers.network) {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(out, off, n - off)
            if (r < 0) throw EOFException("Incomplete read ($off/$n bytes)")
            off += r
        }
        out
    }

    override suspend fun writeAll(data: ByteArray, offset: Int, len: Int) = withContext(ProxyDispatchers.network) {
        synchronized(writeLock) {
            output.write(data, offset, len)
            output.flush()
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }
}

object FakeTls {
    const val TLS_RECORD_HANDSHAKE = 0x16
    const val TLS_RECORD_CCS = 0x14
    const val TLS_RECORD_APPDATA = 0x17

    private const val CLIENT_RANDOM_OFFSET = 11
    private const val CLIENT_RANDOM_LEN = 32
    private const val SESSION_ID_OFFSET = 44
    private const val SESSION_ID_LEN = 32
    private const val SH_RANDOM_OFF = 11

    private const val TIMESTAMP_TOLERANCE_SEC = 120L
    private const val TLS_APPDATA_MAX = 16384

    private const val EXT_SUPPORTED_VERSIONS = 0x002B
    private const val EXT_KEY_SHARE = 0x0033
    private const val GROUP_X25519 = 0x001D
    private const val GROUP_X25519MLKEM768 = 0x11EC

    private const val X25519_KEY_LEN = 32
    private const val X25519MLKEM768_CLIENT_SHARE_LEN = 1216
    private const val MLKEM768_CIPHERTEXT_LEN = 1088

    private val CIPHER_PREFERENCE = intArrayOf(0x1301, 0x1303, 0x1302)
    private const val APPDATA_MIN = 64
    private const val FALLBACK_APPDATA_MIN = 64
    private const val FALLBACK_APPDATA_MAX = 160

    private val CCS_FRAME = byteArrayOf(0x14, 0x03, 0x03, 0x00, 0x01, 0x01)

    @Volatile
    var profiledAppDataLen: Int? = null

    class ReplayCache(
        private val windowMs: Long = (2 * TIMESTAMP_TOLERANCE_SEC + 1) * 1000L,
        private val maxSize: Int = 65536
    ) {
        private val map = LinkedHashMap<ByteBuffer, Long>(256, 0.75f, false)

        @Synchronized
        fun firstSeen(clientRandom: ByteArray): Boolean {
            val now = System.nanoTime() / 1_000_000L
            val iter = map.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.value <= now) {
                    iter.remove()
                } else {
                    break
                }
            }
            val key = ByteBuffer.wrap(clientRandom.copyOf())
            if (map.containsKey(key)) return false
            if (map.size >= maxSize) {
                val oldest = map.keys.firstOrNull()
                if (oldest != null) map.remove(oldest)
            }
            map[key] = now + windowMs
            return true
        }
    }

    val replayCache = ReplayCache()

    data class ClientHelloVerified(
        val clientRandom: ByteArray,
        val sessionId: ByteArray,
        val timestamp: Long
    )

    data class ClientHelloInfo(
        val cipherSuites: Set<Int> = emptySet(),
        val keyShares: Map<Int, Int> = emptyMap()
    )

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun verifyClientHello(
        data: ByteArray,
        secret: ByteArray,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): ClientHelloVerified? {
        if (data.size < 43) return null
        if ((data[0].toInt() and 0xFF) != TLS_RECORD_HANDSHAKE) return null
        if ((data[5].toInt() and 0xFF) != 0x01) return null

        val clientRandom = data.copyOfRange(CLIENT_RANDOM_OFFSET, CLIENT_RANDOM_OFFSET + CLIENT_RANDOM_LEN)
        val zeroed = data.copyOf()
        for (i in CLIENT_RANDOM_OFFSET until CLIENT_RANDOM_OFFSET + CLIENT_RANDOM_LEN) {
            zeroed[i] = 0
        }

        val expected = hmacSha256(secret, zeroed)
        if (!MessageDigest.isEqual(expected.copyOfRange(0, 28), clientRandom.copyOfRange(0, 28))) {
            return null
        }

        val b0 = (clientRandom[28] xor expected[28]).toLong() and 0xFF
        val b1 = (clientRandom[29] xor expected[29]).toLong() and 0xFF
        val b2 = (clientRandom[30] xor expected[30]).toLong() and 0xFF
        val b3 = (clientRandom[31] xor expected[31]).toLong() and 0xFF
        val timestamp = b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)

        if (abs(nowEpochSec - timestamp) > TIMESTAMP_TOLERANCE_SEC) {
            return null
        }

        val sessionId = if (data.size >= SESSION_ID_OFFSET + SESSION_ID_LEN && (data[43].toInt() and 0xFF) == 0x20) {
            data.copyOfRange(SESSION_ID_OFFSET, SESSION_ID_OFFSET + SESSION_ID_LEN)
        } else {
            ByteArray(SESSION_ID_LEN)
        }

        return ClientHelloVerified(clientRandom, sessionId, timestamp)
    }

    fun parseClientHello(data: ByteArray): ClientHelloInfo {
        return try {
            var pos = 5 + 4 + 2 + CLIENT_RANDOM_LEN
            val sessLen = data[pos].toInt() and 0xFF
            pos += 1 + sessLen

            val suitesLen = readU16BE(data, pos)
            pos += 2
            val suitesEnd = pos + suitesLen
            if (suitesEnd > data.size) return ClientHelloInfo()

            val suites = HashSet<Int>()
            var off = pos
            while (off < suitesEnd - 1) {
                suites.add(readU16BE(data, off))
                off += 2
            }
            pos = suitesEnd

            val compLen = data[pos].toInt() and 0xFF
            pos += 1 + compLen

            val extTotal = readU16BE(data, pos)
            pos += 2
            val extEnd = minOf(pos + extTotal, data.size)
            val keyShares = LinkedHashMap<Int, Int>()
            while (pos + 4 <= extEnd) {
                val extType = readU16BE(data, pos)
                val extLen = readU16BE(data, pos + 2)
                pos += 4
                if (extType == EXT_KEY_SHARE && pos + 2 <= extEnd) {
                    val sharesLen = readU16BE(data, pos)
                    val sharesEnd = minOf(pos + 2 + sharesLen, extEnd)
                    var sOff = pos + 2
                    while (sOff + 4 <= sharesEnd) {
                        val group = readU16BE(data, sOff)
                        val keyLen = readU16BE(data, sOff + 2)
                        sOff += 4 + keyLen
                        if (sOff <= sharesEnd && !keyShares.containsKey(group)) {
                            keyShares[group] = keyLen
                        }
                    }
                }
                pos += extLen
            }
            ClientHelloInfo(suites, keyShares)
        } catch (_: Exception) {
            ClientHelloInfo()
        }
    }

    private fun x25519PublicKey(): ByteArray {
        val key = randomBytes(X25519_KEY_LEN)
        key[key.lastIndex] = (key[key.lastIndex].toInt() and 0x7F).toByte()
        return key
    }

    fun buildServerHello(
        secret: ByteArray,
        clientRandom: ByteArray,
        sessionId: ByteArray,
        info: ClientHelloInfo = ClientHelloInfo()
    ): ByteArray {
        val selectedSuite = CIPHER_PREFERENCE.firstOrNull { it in info.cipherSuites } ?: CIPHER_PREFERENCE[0]
        val (group, keyExchange) = if (info.keyShares[GROUP_X25519MLKEM768] == X25519MLKEM768_CLIENT_SHARE_LEN) {
            GROUP_X25519MLKEM768 to (randomBytes(MLKEM768_CIPHERTEXT_LEN) + x25519PublicKey())
        } else {
            GROUP_X25519 to x25519PublicKey()
        }

        val extLen = 6 + 8 + keyExchange.size
        val extensions = ByteBuffer.allocate(extLen).apply {
            putShort(EXT_SUPPORTED_VERSIONS.toShort())
            putShort(2)
            putShort(0x0304)
            putShort(EXT_KEY_SHARE.toShort())
            putShort((4 + keyExchange.size).toShort())
            putShort(group.toShort())
            putShort(keyExchange.size.toShort())
            put(keyExchange)
        }.array()

        val bodyLen = 2 + 32 + 1 + sessionId.size + 2 + 1 + 2 + extensions.size
        val body = ByteBuffer.allocate(bodyLen).apply {
            put(0x03)
            put(0x03)
            put(ByteArray(32))
            put(sessionId.size.toByte())
            put(sessionId)
            putShort(selectedSuite.toShort())
            put(0x00)
            putShort(extensions.size.toShort())
            put(extensions)
        }.array()

        val messageLen = 4 + body.size
        val serverHello = ByteBuffer.allocate(5 + messageLen).apply {
            put(TLS_RECORD_HANDSHAKE.toByte())
            put(0x03)
            put(0x03)
            putShort(messageLen.toShort())
            put(0x02)
            put(((body.size ushr 16) and 0xFF).toByte())
            put(((body.size ushr 8) and 0xFF).toByte())
            put((body.size and 0xFF).toByte())
            put(body)
        }.array()

        val appDataLen = profiledAppDataLen?.coerceIn(APPDATA_MIN, TLS_APPDATA_MAX)
            ?: Random.nextInt(FALLBACK_APPDATA_MIN, FALLBACK_APPDATA_MAX + 1)
        val appRecord = ByteBuffer.allocate(5 + appDataLen).apply {
            put(TLS_RECORD_APPDATA.toByte())
            put(0x03)
            put(0x03)
            putShort(appDataLen.toShort())
            put(randomBytes(appDataLen))
        }.array()

        val response = ByteArray(serverHello.size + CCS_FRAME.size + appRecord.size)
        System.arraycopy(serverHello, 0, response, 0, serverHello.size)
        System.arraycopy(CCS_FRAME, 0, response, serverHello.size, CCS_FRAME.size)
        System.arraycopy(appRecord, 0, response, serverHello.size + CCS_FRAME.size, appRecord.size)

        val hmacInput = ByteArray(clientRandom.size + response.size)
        System.arraycopy(clientRandom, 0, hmacInput, 0, clientRandom.size)
        System.arraycopy(response, 0, hmacInput, clientRandom.size, response.size)

        val serverRandom = hmacSha256(secret, hmacInput)
        System.arraycopy(serverRandom, 0, response, SH_RANDOM_OFF, 32)
        return response
    }

    fun wrapTlsRecord(data: ByteArray, offset: Int = 0, len: Int = data.size - offset): ByteArray {
        val records = (len + TLS_APPDATA_MAX - 1) / TLS_APPDATA_MAX
        val out = ByteBuffer.allocate(len + records * 5)
        var pos = offset
        val end = offset + len
        while (pos < end) {
            val chunkLen = minOf(TLS_APPDATA_MAX, end - pos)
            out.put(TLS_RECORD_APPDATA.toByte())
            out.put(0x03)
            out.put(0x03)
            out.putShort(chunkLen.toShort())
            out.put(data, pos, chunkLen)
            pos += chunkLen
        }
        return out.array()
    }

    suspend fun probeAppDataLen(domain: String, port: Int = 443, timeoutMs: Int = 5000): Int? =
        withContext(ProxyDispatchers.network) {
            try {
                val raw = Socket()
                raw.soTimeout = timeoutMs
                raw.connect(InetSocketAddress(domain, port), timeoutMs)
                raw.use { sock ->
                    val ch = buildProbeClientHello(domain)
                    sock.getOutputStream().write(ch)
                    sock.getOutputStream().flush()
                    val inp = sock.getInputStream()
                    val flight = ByteArray(32768)
                    var total = 0
                    while (total < flight.size) {
                        val n = inp.read(flight, total, flight.size - total)
                        if (n <= 0) break
                        total += n
                        val found = firstAppDataRecordLen(flight, total)
                        if (found != null) {
                            return@withContext if (found > 0) found.coerceIn(APPDATA_MIN, TLS_APPDATA_MAX) else null
                        }
                    }
                }
                null
            } catch (e: Exception) {
                ProxyLogger.debug("Fake TLS profile probe failed for $domain:$port: ${e.message}", routeBadge = "FakeTLS")
                null
            }
        }

    private fun firstAppDataRecordLen(data: ByteArray, length: Int): Int? {
        var pos = 0
        while (pos + 5 <= length) {
            val rtype = data[pos].toInt() and 0xFF
            val recLen = readU16BE(data, pos + 3)
            if (rtype == TLS_RECORD_APPDATA) return recLen
            if (rtype != TLS_RECORD_HANDSHAKE && rtype != TLS_RECORD_CCS) return 0
            pos += 5 + recLen
        }
        return null
    }

    private fun buildProbeClientHello(domain: String): ByteArray {
        val domainBytes = domain.toByteArray(Charsets.US_ASCII)
        val x25519Pub = x25519PublicKey()
        val sniExtLen = 5 + domainBytes.size
        val extBuf = ByteBuffer.allocate(4 + sniExtLen + 9 + 8 + 42).apply {
            putShort(0x0000)
            putShort(sniExtLen.toShort())
            putShort((3 + domainBytes.size).toShort())
            put(0x00)
            putShort(domainBytes.size.toShort())
            put(domainBytes)
            putShort(0x002B)
            putShort(5)
            put(4)
            putShort(0x0304)
            putShort(0x0303)
            putShort(0x000A)
            putShort(4)
            putShort(2)
            putShort(0x001D)
            putShort(0x0033)
            putShort(38)
            putShort(36)
            putShort(0x001D)
            putShort(32)
            put(x25519Pub)
        }.array()

        val sessId = randomBytes(32)
        val chBodyLen = 2 + 32 + 1 + 32 + 2 + 6 + 1 + 1 + 2 + extBuf.size
        val chBody = ByteBuffer.allocate(chBodyLen).apply {
            putShort(0x0303)
            put(randomBytes(32))
            put(32)
            put(sessId)
            putShort(6)
            putShort(0x1301)
            putShort(0x1302)
            putShort(0x1303)
            put(1)
            put(0)
            putShort(extBuf.size.toShort())
            put(extBuf)
        }.array()

        val hsLen = 4 + chBody.size
        return ByteBuffer.allocate(5 + hsLen).apply {
            put(0x16)
            putShort(0x0301)
            putShort(hsLen.toShort())
            put(0x01)
            put(((chBody.size ushr 16) and 0xFF).toByte())
            put(((chBody.size ushr 8) and 0xFF).toByte())
            put((chBody.size and 0xFF).toByte())
            put(chBody)
        }.array()
    }

    suspend fun handleServerHandshake(
        socket: Socket,
        firstByte: Byte,
        secret: ByteArray,
        maskingDomain: String,
        label: String
    ): FakeTlsClientStream? = withContext(ProxyDispatchers.network) {
        val inp = BufferedInputStream(socket.getInputStream(), 65536)
        val out = BufferedOutputStream(socket.getOutputStream(), 65536)

        val hdrRest = try {
            withTimeout(10_000L) { readExactBlocking(inp, 4) }
        } catch (_: Exception) {
            ProxyLogger.debug("[$label] Incomplete TLS record header", routeBadge = "FakeTLS")
            return@withContext null
        }

        val tlsHeader = ByteArray(5)
        tlsHeader[0] = firstByte
        System.arraycopy(hdrRest, 0, tlsHeader, 1, 4)
        val recordLen = readU16BE(tlsHeader, 3)

        val recordBody = try {
            withTimeout(10_000L) { readExactBlocking(inp, recordLen) }
        } catch (_: Exception) {
            ProxyLogger.debug("[$label] Incomplete TLS record body", routeBadge = "FakeTLS")
            return@withContext null
        }

        val clientHello = ByteArray(5 + recordLen)
        System.arraycopy(tlsHeader, 0, clientHello, 0, 5)
        System.arraycopy(recordBody, 0, clientHello, 5, recordLen)

        val verified = verifyClientHello(clientHello, secret)
        val replayed = verified != null && !replayCache.firstSeen(verified.clientRandom)
        if (verified == null || replayed) {
            val reason = if (replayed) "hello replayed" else "verify failed"
            ProxyLogger.debug("[$label] Fake TLS $reason -> masking ($maskingDomain)", routeBadge = "FakeTLS")
            proxyToMaskingDomain(socket, inp, out, clientHello, maskingDomain, label)
            return@withContext null
        }

        ProxyLogger.debug("[$label] Fake TLS handshake ok (ts=${verified.timestamp})", routeBadge = "FakeTLS")
        val serverHello = buildServerHello(
            secret = secret,
            clientRandom = verified.clientRandom,
            sessionId = verified.sessionId,
            info = parseClientHello(clientHello)
        )
        delay(Random.nextLong(8L, 25L))
        out.write(serverHello)
        out.flush()

        FakeTlsClientStream(socket, inp, out, label)
    }

    private suspend fun proxyToMaskingDomain(
        clientSocket: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        initialData: ByteArray,
        domain: String,
        label: String
    ) = coroutineScope {
        val upstream = try {
            withContext(ProxyDispatchers.network) {
                Socket().apply {
                    connect(InetSocketAddress(domain, 443), 10_000)
                }
            }
        } catch (e: Exception) {
            ProxyLogger.warn("[$label] Masking: cannot connect to $domain:443: ${e.message}", routeBadge = "FakeTLS")
            return@coroutineScope
        }

        upstream.use { upSock ->
            val upOut = upSock.getOutputStream()
            val upIn = upSock.getInputStream()
            if (initialData.isNotEmpty()) {
                upOut.write(initialData)
                upOut.flush()
            }
            val upJob = async(ProxyDispatchers.network) {
                runCatching {
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = clientIn.read(buf)
                        if (n <= 0) break
                        upOut.write(buf, 0, n)
                        upOut.flush()
                    }
                }
                runCatching { upSock.shutdownOutput() }
            }
            val downJob = async(ProxyDispatchers.network) {
                runCatching {
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = upIn.read(buf)
                        if (n <= 0) break
                        clientOut.write(buf, 0, n)
                        clientOut.flush()
                    }
                }
                runCatching { clientSocket.shutdownOutput() }
            }
            upJob.await()
            downJob.await()
        }
    }

    private fun readExactBlocking(inp: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = inp.read(buf, off, n - off)
            if (r < 0) throw EOFException()
            off += r
        }
        return buf
    }

    private fun readU16BE(data: ByteArray, offset: Int): Int {
        return ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
    }
}

class FakeTlsClientStream(
    private val socket: Socket,
    private val input: InputStream,
    private val output: OutputStream,
    override val label: String
) : ClientStream {
    private var readBuf = ByteArray(0)
    private var readPos = 0
    private var readLen = 0
    private var recordRemaining = 0
    private val writeLock = Any()

    override suspend fun read(buf: ByteArray, offset: Int, len: Int): Int = withContext(ProxyDispatchers.network) {
        if (len == 0) return@withContext 0
        if (readPos < readLen) {
            val n = minOf(len, readLen - readPos)
            System.arraycopy(readBuf, readPos, buf, offset, n)
            readPos += n
            return@withContext n
        }
        val payload = readNextTlsPayload() ?: return@withContext -1
        if (payload.size <= len) {
            System.arraycopy(payload, 0, buf, offset, payload.size)
            return@withContext payload.size
        }
        System.arraycopy(payload, 0, buf, offset, len)
        readBuf = payload
        readPos = len
        readLen = payload.size
        len
    }

    override suspend fun readExactly(n: Int): ByteArray = withContext(ProxyDispatchers.network) {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = read(out, off, n - off)
            if (r < 0) throw EOFException("Incomplete FakeTLS read ($off/$n bytes)")
            off += r
        }
        out
    }

    override suspend fun writeAll(data: ByteArray, offset: Int, len: Int) = withContext(ProxyDispatchers.network) {
        val wrapped = FakeTls.wrapTlsRecord(data, offset, len)
        synchronized(writeLock) {
            output.write(wrapped)
            output.flush()
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }

    private fun readNextTlsPayload(): ByteArray? {
        if (recordRemaining > 0) {
            val want = minOf(recordRemaining, 65536)
            val tmp = ByteArray(want)
            val n = input.read(tmp)
            if (n <= 0) return null
            recordRemaining -= n
            return if (n == want) tmp else tmp.copyOf(n)
        }

        val hdr = ByteArray(5)
        while (true) {
            var off = 0
            while (off < 5) {
                val r = input.read(hdr, off, 5 - off)
                if (r < 0) return null
                off += r
            }
            val rtype = hdr[0].toInt() and 0xFF
            val recLen = ((hdr[3].toInt() and 0xFF) shl 8) or (hdr[4].toInt() and 0xFF)
            if (rtype == FakeTls.TLS_RECORD_CCS) {
                var skipRem = recLen
                val skipBuf = ByteArray(minOf(recLen, 256))
                while (skipRem > 0) {
                    val r = input.read(skipBuf, 0, minOf(skipRem, skipBuf.size))
                    if (r < 0) return null
                    skipRem -= r
                }
                continue
            }
            if (rtype != FakeTls.TLS_RECORD_APPDATA) return null
            if (recLen == 0) continue

            val want = minOf(recLen, 65536)
            val data = ByteArray(want)
            val n = input.read(data)
            if (n <= 0) return null
            recordRemaining = recLen - n
            return if (n == want) data else data.copyOf(n)
        }
    }
}
