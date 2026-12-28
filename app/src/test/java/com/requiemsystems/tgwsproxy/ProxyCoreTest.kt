package com.requiemsystems.tgwsproxy

import com.requiemsystems.tgwsproxy.core.AesCtrStream
import com.requiemsystems.tgwsproxy.core.AppUpdater
import com.requiemsystems.tgwsproxy.core.CfBalancer
import com.requiemsystems.tgwsproxy.core.CfH2Pool
import com.requiemsystems.tgwsproxy.core.CfWebSocket
import com.requiemsystems.tgwsproxy.core.FakeTls
import com.requiemsystems.tgwsproxy.core.MsgSplitter
import com.requiemsystems.tgwsproxy.core.MtProtoCrypto
import com.requiemsystems.tgwsproxy.core.ProxyConfig
import com.requiemsystems.tgwsproxy.core.ProxyConstants
import com.requiemsystems.tgwsproxy.core.ProxyLogger
import com.requiemsystems.tgwsproxy.core.ProxyStats
import com.requiemsystems.tgwsproxy.core.RawWebSocket
import com.requiemsystems.tgwsproxy.core.PlainClientStream
import com.requiemsystems.tgwsproxy.core.TgWsProxyServer
import com.requiemsystems.tgwsproxy.core.TlsSplitMode
import com.requiemsystems.tgwsproxy.core.TlsSplitRelay
import com.requiemsystems.tgwsproxy.core.TlsSplitSocket
import com.requiemsystems.tgwsproxy.core.hexToBytes
import com.requiemsystems.tgwsproxy.core.randomBytes
import com.requiemsystems.tgwsproxy.core.sha256
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.experimental.xor

class ProxyCoreTest {

    @Test
    fun testDecodeCfDomainsMatchesUpstream() {
        val decoded = ProxyConstants.CFPROXY_DEFAULT_DOMAINS
        assertEquals(20, decoded.size)
        for (domain in decoded) {
            assertTrue("Expected .co.uk domain, got: $domain", domain.endsWith(".co.uk"))
            assertTrue("Domain must be valid: $domain", ProxyConstants.isValidDomain(domain))
        }
        assertEquals("pclead.co.uk", ProxyConstants.decodeCfDomain("virkgj.com"))
    }

    @Test
    fun testMtProtoHandshakeAndReencryptionRoundTrip() {
        val secretHex = "0123456789abcdef0123456789abcdef"
        val secret = hexToBytes(secretHex)

        val init = randomBytes(64)
        init[0] = 0x11
        val prekeyIv = init.copyOfRange(8, 56)
        val decKey = sha256(prekeyIv.copyOfRange(0, 32), secret)
        val decIv = prekeyIv.copyOfRange(32, 48)
        val initStream = AesCtrStream(decKey, decIv)
        val keystream64 = initStream.update(ByteArray(64))

        val tailPlain = ByteArray(8)
        System.arraycopy(ProxyConstants.PROTO_TAG_SECURE, 0, tailPlain, 0, 4)
        val dcIdx = -2
        tailPlain[4] = (dcIdx and 0xFF).toByte()
        tailPlain[5] = ((dcIdx ushr 8) and 0xFF).toByte()
        tailPlain[6] = 0x42
        tailPlain[7] = 0x24
        for (i in 0 until 8) {
            init[56 + i] = tailPlain[i] xor keystream64[56 + i]
        }

        val parsed = MtProtoCrypto.tryHandshake(init, secret)
        assertNotNull(parsed)
        assertEquals(2, parsed!!.dcId)
        assertTrue(parsed.isMedia)
        assertEquals(ProxyConstants.PROTO_PADDED_INTERMEDIATE_INT, parsed.protoInt)

        val relayInit = MtProtoCrypto.generateRelayInit(parsed.protoTag, -2)
        val ctx = MtProtoCrypto.buildCryptoCtx(parsed.clientDecPrekeyIv, secret, relayInit)

        val payloadUp = "Hello Telegram Media DC2!".toByteArray()
        val clientCiphertext = initStream.update(payloadUp)
        val proxyPlainUp = ctx.cltDec.update(clientCiphertext)
        assertArrayEquals(payloadUp, proxyPlainUp)
        val tgCiphertext = ctx.tgEnc.update(proxyPlainUp)

        val tgServerDec = AesCtrStream(relayInit.copyOfRange(8, 40), relayInit.copyOfRange(40, 56))
        val decRelayInit = tgServerDec.update(relayInit)
        assertArrayEquals(ProxyConstants.PROTO_TAG_SECURE, decRelayInit.copyOfRange(56, 60))
        assertArrayEquals(payloadUp, tgServerDec.update(tgCiphertext))

        val revRelay = relayInit.copyOfRange(8, 56).reversedArray()
        val tgServerEnc = AesCtrStream(revRelay.copyOfRange(0, 32), revRelay.copyOfRange(32, 48))
        val payloadDown = "ACK from Telegram server".toByteArray()
        val fromTgCipher = tgServerEnc.update(payloadDown)

        val proxyPlainDown = ctx.tgDec.update(fromTgCipher)
        val toClientCipher = ctx.cltEnc.update(proxyPlainDown)

        val revClient = prekeyIv.reversedArray()
        val clientRecvDec = AesCtrStream(
            sha256(revClient.copyOfRange(0, 32), secret),
            revClient.copyOfRange(32, 48)
        )
        assertArrayEquals(payloadDown, clientRecvDec.update(toClientCipher))
    }

    @Test
    fun testMsgSplitterIntermediateFrames() {
        val splitter = MsgSplitter(ProxyConstants.PROTO_INTERMEDIATE_INT)
        val p1 = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(8).putLong(111L).array()
        val p2 = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(12).putLong(222L).putInt(333).array()
        val combined = p1 + p2

        val firstChunk = combined.copyOfRange(0, 15)
        val secondChunk = combined.copyOfRange(15, combined.size)

        val parts1 = splitter.split(firstChunk, firstChunk)
        assertEquals(1, parts1.size)
        assertArrayEquals(p1, parts1[0])

        val parts2 = splitter.split(secondChunk, secondChunk)
        assertEquals(1, parts2.size)
        assertArrayEquals(p2, parts2[0])
        assertTrue(splitter.flush().isEmpty())
    }

    @Test
    fun testFakeTlsVerifyAndReplayProtection() {
        val secret = hexToBytes("abcdef0123456789abcdef0123456789")
        val nowSec = 1_750_000_000L

        val hello = ByteArray(128)
        hello[0] = FakeTls.TLS_RECORD_HANDSHAKE.toByte()
        hello[1] = 0x03
        hello[2] = 0x01
        hello[3] = 0x00
        hello[4] = (128 - 5).toByte()
        hello[5] = 0x01
        hello[43] = 0x20
        for (i in 44 until 76) hello[i] = i.toByte()

        val hmac = FakeTls.hmacSha256(secret, hello)
        System.arraycopy(hmac, 0, hello, 11, 28)
        for (i in 0 until 4) {
            val tsByte = ((nowSec ushr (i * 8)) and 0xFF).toByte()
            hello[11 + 28 + i] = hmac[28 + i] xor tsByte
        }

        val verified = FakeTls.verifyClientHello(hello, secret, nowEpochSec = nowSec)
        assertNotNull(verified)
        assertEquals(nowSec, verified!!.timestamp)

        val cache = FakeTls.ReplayCache()
        assertTrue(cache.firstSeen(verified.clientRandom))
        assertFalse(cache.firstSeen(verified.clientRandom))

        val sh = FakeTls.buildServerHello(secret, verified.clientRandom, verified.sessionId)
        assertEquals(FakeTls.TLS_RECORD_HANDSHAKE, sh[0].toInt() and 0xFF)
        assertNull(FakeTls.verifyClientHello(hello, secret, nowEpochSec = nowSec + 500))
    }

    @Test
    fun testRawWebSocketSingleAllocationFrameRoundTripIncluding512KBChunk() {
        val payloads = listOf(
            ByteArray(0),
            "small-control".toByteArray(),
            ByteArray(4096) { (it * 7).toByte() },
            ByteArray(512 * 1024) { ((it * 31) xor (it ushr 8)).toByte() }
        )
        for (payload in payloads) {
            val frame = RawWebSocket.buildFrame(RawWebSocket.OP_BINARY, payload, mask = true)
            val decoded = RawWebSocket.readFrame(ByteArrayInputStream(frame))
            assertTrue(decoded.fin)
            assertEquals(RawWebSocket.OP_BINARY, decoded.opcode)
            assertArrayEquals(payload, decoded.payload)
        }
    }

    @Test
    fun testCfH2IdlePollReplayRecoversDelayedAck() = runBlocking {
        val stats = ProxyStats()
        val lane = CfH2Pool.HttpLane("kws2.example.co.uk", 1, OkHttpClient(), stats)
        val postAttempts = AtomicInteger(0)
        val delayedAck = ByteArray(24) { (it + 10).toByte() }

        // First POST finishes with empty body (simulating Telegram queuing ACK for later HTTP poll).
        // Second POST (triggered by recoverLoop idle poll!) returns the delayed ACK!
        val channel = CfH2Pool.HttpChannel(
            lane = lane,
            channelId = 1,
            label = "test-h2",
            dc = 2,
            stats = stats,
            postFn = { _, onBodySent, onHeadersStarted ->
                onBodySent()
                onHeadersStarted()
                val n = postAttempts.incrementAndGet()
                if (n == 1) ByteArray(0) else delayedAck
            }
        )

        val recoverJob = launch { channel.recoverLoop() }
        try {
            // Encrypted packet (first 8 bytes non-zero, <= 64 KB so it's retained for idle polling)
            val packet = ByteArray(48) { (it + 1).toByte() }
            assertTrue(channel.send(packet, quick = false, replay = false))

            val received = withTimeout(5_000L) { channel.receive() }
            assertArrayEquals(delayedAck, received)
            assertTrue("Expected idle poll replay to execute at least twice", postAttempts.get() >= 2)
        } finally {
            recoverJob.cancel()
            channel.close()
        }
    }

    @Test
    fun testCfH2EncodeReplyFormats() {
        val body = ByteArray(32) { it.toByte() }

        val abridged = CfH2Pool.encodeReply(body, ProxyConstants.PROTO_TAG_ABRIDGED)
        assertEquals(33, abridged.size)
        assertEquals(8, abridged[0].toInt() and 0xFF)

        val inter = CfH2Pool.encodeReply(body, ProxyConstants.PROTO_TAG_INTERMEDIATE)
        assertEquals(36, inter.size)
        assertEquals(32, ByteBuffer.wrap(inter, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int)

        val secure = CfH2Pool.encodeReply(body, ProxyConstants.PROTO_TAG_SECURE)
        assertTrue(secure.size in 36..39)
        assertEquals(secure.size - 4, ByteBuffer.wrap(secure, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int)
    }

    @Test
    fun testProxyConfigLinkAndFormatting() {
        val secret = "0123456789abcdef0123456789abcdef"
        val ddCfg = ProxyConfig(host = "127.0.0.1", port = 1443, secret = secret)
        assertEquals("tg://proxy?server=127.0.0.1&port=1443&secret=dd$secret", ddCfg.buildTgProxyUri())

        val eeCfg = ProxyConfig(host = "0.0.0.0", port = 2443, secret = secret, fakeTlsDomain = "google.com")
        assertEquals("tg://proxy?server=127.0.0.1&port=2443&secret=ee${secret}676f6f676c652e636f6d", eeCfg.buildTgProxyUri())

        assertEquals("512B/s", ProxyConstants.humanSpeed(512))
        assertEquals("2.0KB/s", ProxyConstants.humanSpeed(2048))
    }

    @Test
    fun testDomainCensoringKeepsTelegramAndMasksOthers() {
        val msg = "Connecting kws2.web.telegram.org and fallback kws2.pcland.co.uk via 149.154.167.220"
        val censored = ProxyLogger.censorDomains(msg)
        assertTrue(censored.contains("kws2.web.telegram.org"))
        assertTrue(censored.contains("149.154.167.220"))
        assertFalse(censored.contains("pcland.co.uk"))
        assertTrue(censored.contains("kw**.pcl***.c*.uk"))
    }

    @Test
    fun testSemanticVersionComparisonForUpdates() {
        assertEquals(listOf(1, 1, 0), AppUpdater.parseVersionParts("v1.1.0"))
        assertEquals(listOf(1, 0, 5), AppUpdater.parseVersionParts("1.0.5-hotfix"))

        assertTrue(AppUpdater.isNewerVersion("v1.1.0", "1.0.5"))
        assertTrue(AppUpdater.isNewerVersion("v1.0.6", "1.0.5"))
        assertTrue(AppUpdater.isNewerVersion("v1.10.0", "1.2.0"))
        assertTrue(AppUpdater.isNewerVersion("2.0", "1.9.9"))

        assertFalse(AppUpdater.isNewerVersion("v1.0.5", "1.0.5"))
        assertFalse(AppUpdater.isNewerVersion("v1.0.4", "1.0.5"))
        assertFalse(AppUpdater.isNewerVersion("1.0", "1.0.0"))
        assertFalse(AppUpdater.isNewerVersion("", "1.0.5"))
    }

    private fun buildSyntheticTlsClientHello(sniHost: String): ByteArray {
        val hostBytes = sniHost.toByteArray(Charsets.US_ASCII)
        val sniEntryLen = 1 + 2 + hostBytes.size
        val sniExtData = java.io.ByteArrayOutputStream().apply {
            write((sniEntryLen ushr 8) and 0xFF)
            write(sniEntryLen and 0xFF)
            write(0x00) // host_name
            write((hostBytes.size ushr 8) and 0xFF)
            write(hostBytes.size and 0xFF)
            write(hostBytes)
        }.toByteArray()

        val extensions = java.io.ByteArrayOutputStream().apply {
            write(0x00); write(0x00) // ext type: server_name
            write((sniExtData.size ushr 8) and 0xFF)
            write(sniExtData.size and 0xFF)
            write(sniExtData)
        }.toByteArray()

        val body = java.io.ByteArrayOutputStream().apply {
            write(0x03); write(0x03) // TLS 1.2
            write(ByteArray(32) { 0x42 }) // random
            write(0x00) // session_id len
            write(0x00); write(0x02); write(0x13); write(0x01) // cipher suites
            write(0x01); write(0x00) // compression
            write((extensions.size ushr 8) and 0xFF)
            write(extensions.size and 0xFF)
            write(extensions)
        }.toByteArray()

        val hs = java.io.ByteArrayOutputStream().apply {
            write(0x01) // ClientHello
            write((body.size ushr 16) and 0xFF)
            write((body.size ushr 8) and 0xFF)
            write(body.size and 0xFF)
            write(body)
        }.toByteArray()

        return java.io.ByteArrayOutputStream().apply {
            write(0x16); write(0x03); write(0x01)
            write((hs.size ushr 8) and 0xFF)
            write(hs.size and 0xFF)
            write(hs)
        }.toByteArray()
    }

    @Test
    fun testTlsClientHelloSplitOffsetAndRelayIntegrity() {
        val host = "kws2.pclead.co.uk"
        val clientHello = buildSyntheticTlsClientHello(host)
        val splitPos = TlsSplitRelay.findClientHelloSplitOffset(clientHello, clientHello.size)

        val hostIdx = String(clientHello, Charsets.ISO_8859_1).indexOf(host)
        assertTrue("SNI host should be present", hostIdx > 40)
        assertTrue(
            "Split offset ($splitPos) must fall strictly inside SNI hostname [$hostIdx..${hostIdx + host.length})",
            splitPos in (hostIdx + 1) until (hostIdx + host.length)
        )
        assertEquals(-1, TlsSplitRelay.findClientHelloSplitOffset("GET / HTTP/1.1".toByteArray(), 14))

        // End-to-end loopback relay test: verify ClientHello arrives split cleanly and reply echoes back
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val chunks = mutableListOf<Int>()
            val received = java.io.ByteArrayOutputStream()
            val serverThread = Thread {
                server.accept().use { peer ->
                    peer.soTimeout = 3_000
                    val inp = peer.getInputStream()
                    val buf = ByteArray(2048)
                    while (received.size() < clientHello.size) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        chunks.add(n)
                        received.write(buf, 0, n)
                    }
                    peer.getOutputStream().write("SERVER_HELLO_OK".toByteArray())
                    peer.getOutputStream().flush()
                }
            }
            serverThread.start()

            TlsSplitSocket(TlsSplitMode.SNI, 32 * 1024).use { client ->
                client.soTimeout = 3_000
                client.connect(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), server.localPort), 3_000)
                client.getOutputStream().write(clientHello)
                client.getOutputStream().flush()

                val reply = ByteArray(15)
                var readTotal = 0
                while (readTotal < reply.size) {
                    val n = client.getInputStream().read(reply, readTotal, reply.size - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                assertEquals("SERVER_HELLO_OK", String(reply, 0, readTotal))
            }
            serverThread.join(3_000)
            assertArrayEquals(clientHello, received.toByteArray())
            assertTrue("Expected ClientHello to arrive in >= 2 chunks, got $chunks", chunks.size >= 2)
        }
    }

    @Test
    fun testTlsRecordFragmentationAndHeader2BModes() {
        val host = "kws2.pclead.co.uk"
        val clientHello = buildSyntheticTlsClientHello(host)
        val records = TlsSplitRelay.splitIntoTwoTlsRecords(clientHello, clientHello.size)
        assertNotNull("Expected valid 2-record TLS fragmentation", records)

        val (rec1, rec2) = records!!
        assertEquals(0x16, rec1[0].toInt() and 0xFF)
        assertEquals(0x03, rec1[1].toInt() and 0xFF)
        assertEquals(0x16, rec2[0].toInt() and 0xFF)
        assertEquals(0x03, rec2[1].toInt() and 0xFF)
        val len1 = ((rec1[3].toInt() and 0xFF) shl 8) or (rec1[4].toInt() and 0xFF)
        val len2 = ((rec2[3].toInt() and 0xFF) shl 8) or (rec2[4].toInt() and 0xFF)
        assertEquals(rec1.size - 5, len1)
        assertEquals(rec2.size - 5, len2)
        // Reassembled handshake payload across both TLS records must match original ClientHello payload byte-for-byte
        val reassembledPayload = rec1.copyOfRange(5, rec1.size) + rec2.copyOfRange(5, rec2.size)
        assertArrayEquals(clientHello.copyOfRange(5, clientHello.size), reassembledPayload)

        // End-to-end loopback test for TLS_RECORD mode
        val expectedWireBytes = rec1 + rec2
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val received = java.io.ByteArrayOutputStream()
            val serverThread = Thread {
                server.accept().use { peer ->
                    peer.soTimeout = 3_000
                    val inp = peer.getInputStream()
                    val buf = ByteArray(2048)
                    while (received.size() < expectedWireBytes.size) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        received.write(buf, 0, n)
                    }
                    peer.getOutputStream().write("REC_OK".toByteArray())
                    peer.getOutputStream().flush()
                }
            }
            serverThread.start()

            TlsSplitSocket(TlsSplitMode.TLS_RECORD, 32 * 1024).use { client ->
                client.soTimeout = 3_000
                client.connect(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), server.localPort), 3_000)
                client.getOutputStream().write(clientHello)
                client.getOutputStream().flush()
                val reply = ByteArray(6)
                var readTotal = 0
                while (readTotal < reply.size) {
                    val n = client.getInputStream().read(reply, readTotal, reply.size - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                assertEquals("REC_OK", String(reply, 0, readTotal))
            }
            serverThread.join(3_000)
            assertArrayEquals(expectedWireBytes, received.toByteArray())
        }

        // End-to-end loopback test for HEADER_2B mode
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val chunks = mutableListOf<Int>()
            val received = java.io.ByteArrayOutputStream()
            val serverThread = Thread {
                server.accept().use { peer ->
                    peer.soTimeout = 3_000
                    val inp = peer.getInputStream()
                    val buf = ByteArray(2048)
                    while (received.size() < clientHello.size) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        chunks.add(n)
                        received.write(buf, 0, n)
                    }
                    peer.getOutputStream().write("H2B_OK".toByteArray())
                    peer.getOutputStream().flush()
                }
            }
            serverThread.start()

            TlsSplitSocket(TlsSplitMode.HEADER_2B, 32 * 1024).use { client ->
                client.soTimeout = 3_000
                client.connect(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), server.localPort), 3_000)
                client.getOutputStream().write(clientHello)
                client.getOutputStream().flush()
                val reply = ByteArray(6)
                var readTotal = 0
                while (readTotal < reply.size) {
                    val n = client.getInputStream().read(reply, readTotal, reply.size - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                assertEquals("H2B_OK", String(reply, 0, readTotal))
            }
            serverThread.join(3_000)
            assertArrayEquals(clientHello, received.toByteArray())
            assertTrue("Expected HEADER_2B to split into >= 2 chunks, got $chunks", chunks.size >= 2)
        }
    }

    @Test
    fun testCfBalancerRankingAndDemotion() {
        val balancer = CfBalancer().apply {
            updateDomainsList(listOf("a.example", "b.example", "c.example"))
        }
        balancer.applyRankedDomains(listOf("c.example", "b.example"))
        val ranked = balancer.getDomainsForDc(2)
        assertEquals("c.example", ranked[0])
        assertEquals("b.example", ranked[1])
        assertEquals("a.example", ranked[2])

        // First demotion succeeds
        assertTrue(balancer.demoteDomain(2, "c.example"))
        val afterDemote = balancer.getDomainsForDc(2)
        assertEquals("b.example", afterDemote[0])
        assertEquals("c.example", afterDemote.last())

        // Burst of parallel demotions within 4s cooldown must NOT flap through remaining domains
        assertFalse(balancer.demoteDomain(2, "b.example"))
        assertEquals("b.example", balancer.getDomainsForDc(2)[0])
        assertFalse(balancer.updateDomainForDc(2, "a.example"))
        assertEquals("b.example", balancer.getDomainsForDc(2)[0])
    }

    @Test
    fun testBridgeWsReencryptConcurrentCloseNoClosedChannelException() = runBlocking {
        ProxyLogger.clear()
        val secretHex = "0123456789abcdef0123456789abcdef"
        val secret = hexToBytes(secretHex)
        val server = TgWsProxyServer(ProxyConfig(host = "127.0.0.1", port = 0, secret = secretHex))
        val sessionCount = 24
        val loopback = java.net.InetAddress.getLoopbackAddress()

        java.net.ServerSocket(0, 64, loopback).use { upstreamSrv ->
            java.net.ServerSocket(0, 64, loopback).use { clientSrv ->
                val pairs = (0 until sessionCount).map {
                    val upClientSock = java.net.Socket(loopback, upstreamSrv.localPort)
                    val upPeerSock = upstreamSrv.accept()
                    val cltSock = java.net.Socket(loopback, clientSrv.localPort)
                    val cltPeerSock = clientSrv.accept()
                    listOf(upClientSock, upPeerSock, cltSock, cltPeerSock)
                }
                val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
                val jobs = pairs.mapIndexed { idx, socks ->
                    launch(kotlinx.coroutines.Dispatchers.IO) {
                        try {
                            val (upClientSock, upPeerSock, cltSock, cltPeerSock) = socks

                            val payload = "media-chunk-$idx-${"x".repeat(120)}".toByteArray()
                            val replyPayload = "upstream-reply-$idx".toByteArray()

                            // Mock upstream WS: read 1 masked frame, reply with unmasked WS binary frame + OP_CLOSE
                            val upThread = Thread {
                                upPeerSock.use { sock ->
                                    sock.soTimeout = 5_000
                                    val inp = sock.getInputStream()
                                    val out = sock.getOutputStream()
                                    val reqFrame = RawWebSocket.readFrame(inp)
                                    assertEquals(RawWebSocket.OP_BINARY, reqFrame.opcode)
                                    out.write(RawWebSocket.buildFrame(RawWebSocket.OP_BINARY, replyPayload, mask = false))
                                    out.write(RawWebSocket.buildFrame(RawWebSocket.OP_CLOSE, byteArrayOf(0x03, 0xE8.toByte()), mask = false))
                                    out.flush()
                                }
                            }
                            upThread.start()

                            val cltThread = Thread {
                                cltSock.use { sock ->
                                    sock.soTimeout = 5_000
                                    val out = sock.getOutputStream()
                                    out.write(payload)
                                    out.flush()
                                    val got = ByteArray(replyPayload.size)
                                    var off = 0
                                    while (off < got.size) {
                                        val n = sock.getInputStream().read(got, off, got.size - off)
                                        if (n <= 0) break
                                        off += n
                                    }
                                    assertArrayEquals(replyPayload, got)
                                }
                            }
                            cltThread.start()

                            val key = ByteArray(32) { 0x11 }
                            val iv = ByteArray(16) { 0x22 }
                            val ctx = com.requiemsystems.tgwsproxy.core.CryptoCtx(
                                cltDec = AesCtrStream(key, iv),
                                cltEnc = AesCtrStream(key, iv),
                                tgEnc = AesCtrStream(key, iv),
                                tgDec = AesCtrStream(key, iv)
                            )
                            val ws = RawWebSocket.wrapConnectedSocketForTest(upClientSock)
                            val clientStream = PlainClientStream(cltPeerSock, "test-$idx", 32 * 1024)

                            withTimeout(5_000L) {
                                server.bridgeWsReencrypt(
                                    clientStream = clientStream,
                                    ws = ws,
                                    label = "test-$idx",
                                    ctx = ctx,
                                    dc = 2,
                                    dcBadge = "DC2m",
                                    routeBadge = "CF WS",
                                    splitter = null,
                                    cfDomain = "pclead.co.uk"
                                )
                            }

                            upThread.join(3_000)
                            cltThread.join(3_000)
                        } catch (t: Throwable) {
                            failures.add(t)
                        }
                    }
                }
                jobs.forEach { it.join() }
                assertTrue("Expected zero bridge failures, got: $failures", failures.isEmpty())
                val errorLogs = ProxyLogger.logs.value.filter { it.priority >= 6 }
                assertTrue("Expected zero error logs, got: $errorLogs", errorLogs.isEmpty())
            }
        }
    }

    @Test
    fun testCfGlobalCooldownLifecycle() {
        CfWebSocket.resetTimeouts()
        assertFalse(CfWebSocket.isCfInGlobalCooldown())
        CfWebSocket.recordCfFailure()
        CfWebSocket.recordCfFailure()
        assertFalse(CfWebSocket.isCfInGlobalCooldown())
        CfWebSocket.recordCfFailure()
        assertTrue(CfWebSocket.isCfInGlobalCooldown())
        CfWebSocket.recordCfSuccess()
        assertFalse(CfWebSocket.isCfInGlobalCooldown())
    }

    @Test
    fun testMarkdownParserBlocksAndInlineTokens() {
        val sample = """
            ## Исправления
            - **Стабильность:** фикс `ClosedReceiveChannelException` и *курсив*
              - Вложенный пункт с [ссылкой](https://github.com/requiemxdxd/android-tg-ws-proxy)
            1. Первый шаг
            > Цитата
            ---
            ```text
            sha256sum -c verify-SHA256SUMS
            ```
            Обычный текст с c*.uk
        """.trimIndent()

        val blocks = com.requiemsystems.tgwsproxy.ui.components.parseMarkdownBlocks(sample)
        assertEquals(8, blocks.size)
        assertEquals(
            com.requiemsystems.tgwsproxy.ui.components.MarkdownBlock.Heading(2, "Исправления"),
            blocks[0]
        )
        assertEquals(
            com.requiemsystems.tgwsproxy.ui.components.MarkdownBlock.Bullet(
                "**Стабильность:** фикс `ClosedReceiveChannelException` и *курсив*",
                indentLevel = 0
            ),
            blocks[1]
        )
        assertEquals(
            com.requiemsystems.tgwsproxy.ui.components.MarkdownBlock.Bullet(
                "Вложенный пункт с [ссылкой](https://github.com/requiemxdxd/android-tg-ws-proxy)",
                indentLevel = 1
            ),
            blocks[2]
        )
        assertEquals(
            com.requiemsystems.tgwsproxy.ui.components.MarkdownBlock.Numbered("1", "Первый шаг"),
            blocks[3]
        )
        assertEquals(
            com.requiemsystems.tgwsproxy.ui.components.MarkdownBlock.Quote("Цитата"),
            blocks[4]
        )
        assertEquals(
            com.requiemsystems.tgwsproxy.ui.components.MarkdownBlock.Divider,
            blocks[5]
        )
        assertEquals(
            com.requiemsystems.tgwsproxy.ui.components.MarkdownBlock.CodeBlock("sha256sum -c verify-SHA256SUMS"),
            blocks[6]
        )
        assertEquals(
            com.requiemsystems.tgwsproxy.ui.components.MarkdownBlock.Paragraph("Обычный текст с c*.uk"),
            blocks[7]
        )

        val inline = com.requiemsystems.tgwsproxy.ui.components.tokenizeInlineMarkdown(
            "**Bold** `code` *italic* ~~old~~ [GitHub](https://github.com/requiemxdxd)"
        )
        assertTrue(inline.contains(com.requiemsystems.tgwsproxy.ui.components.InlineToken.Bold("Bold")))
        assertTrue(inline.contains(com.requiemsystems.tgwsproxy.ui.components.InlineToken.Code("code")))
        assertTrue(inline.contains(com.requiemsystems.tgwsproxy.ui.components.InlineToken.Italic("italic")))
        assertTrue(inline.contains(com.requiemsystems.tgwsproxy.ui.components.InlineToken.Strikethrough("old")))
        assertTrue(
            inline.contains(
                com.requiemsystems.tgwsproxy.ui.components.InlineToken.Link("GitHub", "https://github.com/requiemxdxd")
            )
        )

        // Ensure wildcard domains like c*.uk are kept as plain text and not broken by italic parsing
        val wildcardTokens = com.requiemsystems.tgwsproxy.ui.components.tokenizeInlineMarkdown("soro*.c*.uk")
        assertEquals(listOf(com.requiemsystems.tgwsproxy.ui.components.InlineToken.Plain("soro*.c*.uk")), wildcardTokens)
    }

    @Test
    fun testBuildGitHubIssueUrlPrefillsDeviceAndAndroid() {
        assertEquals("Google Pixel 9", com.requiemsystems.tgwsproxy.ui.screens.formatDeviceName("google", "Pixel 9"))
        assertEquals("Xiaomi 14", com.requiemsystems.tgwsproxy.ui.screens.formatDeviceName("Xiaomi", "Xiaomi 14"))

        val url = com.requiemsystems.tgwsproxy.ui.screens.buildGitHubIssueUrl(
            manufacturer = "google",
            model = "Pixel 9",
            androidRelease = "15",
            sdkInt = 35,
            appVersion = "1.2.1",
            coreVersion = "1.12.0",
            port = "1443",
            poolSize = 4,
            cfEnabled = true,
            h2Enabled = true,
            tlsSplitMode = "auto",
            logs = listOf(
                LogEntry(
                    key = "err-1",
                    timestamp = "12:00:00",
                    message = "Sample timeout error",
                    isError = true,
                    priority = 6
                )
            )
        )
        assertTrue(url.startsWith("${AppUpdater.ISSUES_NEW_URL}?labels=bug&body="))
        val decoded = java.net.URLDecoder.decode(url.substringAfter("body="), "UTF-8")
        assertTrue(decoded.contains("Google Pixel 9"))
        assertTrue(decoded.contains("Android 15 (API 35)"))
        assertTrue(decoded.contains("v1.2.1 (Core v1.12.0)"))
        assertTrue(decoded.contains("Sample timeout error"))
    }

    @Test
    fun testCfWebSocketTlsPortBlockLifecycle() {
        CfWebSocket.resetTimeouts()
        assertFalse(CfWebSocket.isCfTlsBlocked())
        assertTrue(CfWebSocket.cfPrefersTls())

        CfWebSocket.markTlsPortBlocked(60_000L)
        assertTrue(CfWebSocket.isCfTlsBlocked())
        assertFalse(CfWebSocket.cfPrefersTls())

        // Port-level TLS block must survive idle wakeup clearTemporaryCooldowns()
        CfWebSocket.clearTemporaryCooldowns()
        assertTrue(CfWebSocket.isCfTlsBlocked())
        assertFalse(CfWebSocket.cfPrefersTls())

        // Cleared by explicit preferTlsNow()
        CfWebSocket.preferTlsNow()
        assertFalse(CfWebSocket.isCfTlsBlocked())
        assertTrue(CfWebSocket.cfPrefersTls())

        // Cleared by resetTimeouts()
        CfWebSocket.markTlsPortBlocked(60_000L)
        assertTrue(CfWebSocket.isCfTlsBlocked())
        CfWebSocket.resetTimeouts()
        assertFalse(CfWebSocket.isCfTlsBlocked())
        assertTrue(CfWebSocket.cfPrefersTls())
    }

    @Test
    fun testCfWebSocketRethrowsCancellation() = runBlocking {
        CfWebSocket.resetTimeouts()
        ProxyLogger.clear()
        val candidates = (1..10).map { i -> "domain$i.invalid" to "kws2.domain$i.invalid" }
        val job = launch(kotlinx.coroutines.Dispatchers.IO) {
            CfWebSocket.connectCfDomains(
                candidates = candidates,
                label = "cancel-test",
                dcBadge = "DC2",
                secure = false,
                timeoutMs = 1_500L
            )
        }
        job.cancel()
        job.join()
        assertTrue("Expected coroutine to be cancelled", job.isCancelled)
        val cancelWarns = ProxyLogger.logs.value.filter {
            it.message.contains("was cancelled", ignoreCase = true)
        }
        assertTrue("Expected no cancellation warning spam, got: $cancelWarns", cancelWarns.isEmpty())
    }

    @Test
    fun testCfBalancerPreserveExistingOnStall() {
        val balancer = CfBalancer().apply {
            updateDomainsList(listOf("a.example", "b.example", "c.example"))
        }
        // Put DC2 on a.example (which is still in ranked list) and DC4 on c.example (not in ranked list)
        balancer.updateDomainForDc(2, "a.example")
        balancer.updateDomainForDc(4, "c.example")

        balancer.applyRankedDomains(listOf("b.example", "a.example"), preserveExisting = true)
        assertEquals("a.example", balancer.getDomainsForDc(2)[0])
        assertEquals("b.example", balancer.getDomainsForDc(4)[0])

        // Non-preserving update switches all DCs to top ranked domain
        balancer.applyRankedDomains(listOf("b.example", "a.example"), preserveExisting = false)
        assertEquals("b.example", balancer.getDomainsForDc(2)[0])
        assertEquals("b.example", balancer.getDomainsForDc(4)[0])
    }

    @Test
    fun testCfH2RecordMtProto404BurstCoolsDownLane() {
        val stats = ProxyStats()
        val lane = CfH2Pool.HttpLane("kws2.example.co.uk", 1, OkHttpClient(), stats)
        assertEquals(0L, lane.failedUntilMs.get())

        lane.recordMtProto404()
        lane.recordMtProto404()
        lane.recordMtProto404()
        assertEquals("3 errors must not cool down lane yet", 0L, lane.failedUntilMs.get())

        lane.recordMtProto404()
        assertTrue("4th error in burst must cool down lane", lane.failedUntilMs.get() > 0L)
    }

    @Test
    fun testProxyControlReceiverIntentResolution() {
        assertEquals(ControlCommand.START, resolveControlCommand(ProxyService.ACTION_START))
        assertEquals(ControlCommand.STOP, resolveControlCommand(ProxyService.ACTION_STOP))
        assertEquals(ControlCommand.TOGGLE, resolveControlCommand(ProxyService.ACTION_TOGGLE))
        assertEquals(ControlCommand.RESTART, resolveControlCommand(ProxyService.ACTION_RESTART))
        assertNull(resolveControlCommand(null))
        assertNull(resolveControlCommand("com.example.UNKNOWN"))

        // Idempotency checks
        assertEquals(ControlCommand.START, resolveEffectiveAction(ControlCommand.START, isRunning = false))
        assertNull(resolveEffectiveAction(ControlCommand.START, isRunning = true))
        assertNull(resolveEffectiveAction(ControlCommand.STOP, isRunning = false))
        assertEquals(ControlCommand.STOP, resolveEffectiveAction(ControlCommand.STOP, isRunning = true))

        // Toggle flips both directions
        assertEquals(ControlCommand.START, resolveEffectiveAction(ControlCommand.TOGGLE, isRunning = false))
        assertEquals(ControlCommand.STOP, resolveEffectiveAction(ControlCommand.TOGGLE, isRunning = true))

        // Restart restarts when running and starts when stopped
        assertEquals(ControlCommand.START, resolveEffectiveAction(ControlCommand.RESTART, isRunning = false))
        assertEquals(ControlCommand.RESTART, resolveEffectiveAction(ControlCommand.RESTART, isRunning = true))
    }

    @Test
    fun testGroupMarkdownSections() {
        val sample = """
            Intro line
            ## Speed
            - Faster start
            ## UI
            - Cleaner layout
            ---
            Footer note
        """.trimIndent()
        val blocks = com.requiemsystems.tgwsproxy.ui.components.parseMarkdownBlocks(sample)
        val sections = com.requiemsystems.tgwsproxy.ui.components.groupMarkdownSections(blocks)
        assertEquals(4, sections.size)
        assertNull(sections[0].heading)
        assertEquals("Speed", sections[1].heading?.text)
        assertEquals(1, sections[1].body.size)
        assertEquals("UI", sections[2].heading?.text)
        assertEquals(1, sections[2].body.size)
        assertNull(sections[3].heading)
        assertEquals(1, sections[3].body.size)
    }

    @Test
    fun testRawWebSocketTrySendPingDoesNotDeadlock() = runBlocking {
        val loopback = java.net.InetAddress.getLoopbackAddress()
        java.net.ServerSocket(0, 1, loopback).use { srv ->
            val clientSock = java.net.Socket(loopback, srv.localPort)
            val peerSock = srv.accept()
            try {
                val ws = RawWebSocket.wrapConnectedSocketForTest(clientSock)
                assertEquals(0L, ws.writeInFlightSinceMs)
                val sent = withTimeout(2_000L) { ws.trySendPing() }
                assertTrue("Expected trySendPing to succeed on idle socket", sent)
                assertEquals(0L, ws.writeInFlightSinceMs)

                peerSock.soTimeout = 2_000
                val frame = RawWebSocket.readFrame(peerSock.getInputStream())
                assertEquals(RawWebSocket.OP_PING, frame.opcode)
                assertArrayEquals(byteArrayOf(0x54, 0x47), frame.payload)

                ws.closeNow()
                assertFalse("Closed socket must return false without throwing", ws.trySendPing())
            } finally {
                runCatching { peerSock.close() }
                runCatching { clientSock.close() }
            }
        }
    }

    @Test
    fun testCfH2ExpandedLimitsAndReplayHistory() {
        assertTrue(CfH2Pool.MAX_CHANNEL_REQUESTS >= 12)
        assertTrue(CfH2Pool.MAX_CHANNEL_BYTES >= 12 * 1024 * 1024)
        assertTrue(CfH2Pool.REPLAY_HISTORY_BYTES >= 128 * 1024)
        assertTrue(CfH2Pool.UPLOAD_BODY_STALL_MS < CfH2Pool.REQUEST_TIMEOUT_MS)
        assertTrue(CfH2Pool.UPLOAD_ACK_ROTATE_MS < CfH2Pool.REQUEST_TIMEOUT_MS)
    }

    @Test
    fun testRawWebSocketPoolHealthDetectsUnreadServerClose() = runBlocking {
        val loopback = java.net.InetAddress.getLoopbackAddress()
        java.net.ServerSocket(0, 1, loopback).use { srv ->
            val clientSock = java.net.Socket(loopback, srv.localPort)
            val peerSock = srv.accept()
            try {
                val ws = RawWebSocket.wrapConnectedSocketForTest(clientSock)
                assertTrue("Fresh idle socket must be healthy", ws.isHealthyForPool())

                // Server sends unsolicited OP_CLOSE while socket sits idle in pool
                peerSock.getOutputStream().write(
                    RawWebSocket.buildFrame(RawWebSocket.OP_CLOSE, byteArrayOf(0x03, 0xE8.toByte()), mask = false)
                )
                peerSock.getOutputStream().flush()
                delay(50L)

                assertFalse(
                    "Pooled socket with unread OP_CLOSE waiting in buffer must be rejected",
                    ws.isHealthyForPool()
                )
                ws.closeNow()
            } finally {
                runCatching { peerSock.close() }
                runCatching { clientSock.close() }
            }
        }
    }

    @Test
    fun testWsPoolQuarantinesOnRepeatedStalls() = runBlocking {
        CfWebSocket.resetTimeouts()
        val cfg = ProxyConfig(host = "127.0.0.1", port = 1443, secret = "0123456789abcdef0123456789abcdef")
        val poolScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val pool = com.requiemsystems.tgwsproxy.core.WsPool(poolScope, cfg, ProxyStats())
        try {
            assertFalse(pool.isQuarantined())
            pool.reportSessionStall("zombie-no-reply")
            assertFalse("Single stall should not quarantine immediately", pool.isQuarantined())
            pool.reportSessionStall("upload-write-stall")
            assertTrue("2nd stall in 30s window must quarantine WS Pool", pool.isQuarantined())
            assertNull("Quarantined WS Pool must return null immediately", pool.get(2, isMedia = false))
            pool.close()
            assertFalse("Close / network reset must clear quarantine", pool.isQuarantined())
        } finally {
            poolScope.cancel()
        }
    }

    @Test
    fun testBadHandshakeStormDoesNotStarveDispatchersIoAndStopsFast() = runBlocking {
        val port = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { it.localPort }
        val cfg = ProxyConfig(
            host = "127.0.0.1",
            port = port,
            secret = "0123456789abcdef0123456789abcdef",
            dcRedirects = emptyMap(),
            poolSize = 0,
            fallbackCfProxy = false,
            cfProxyH2Media = false
        )
        val server = TgWsProxyServer(cfg)
        val sockets = ArrayList<java.net.Socket>()
        try {
            server.start()
            val garbage = ByteArray(64) { i -> (i * 7 + 3).toByte() }
            repeat(72) {
                val sock = java.net.Socket("127.0.0.1", port)
                sock.getOutputStream().write(garbage)
                sock.getOutputStream().flush()
                sockets.add(sock)
            }

            // Even during a 72-connection bad-handshake storm (> 64 Dispatchers.IO limit),
            // global Dispatchers.IO (used by DataStore & AppUpdater) must stay instantaneous!
            val ioLatencyMs = withTimeout(1_000L) {
                val t0 = System.nanoTime()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    1 + 1
                }
                (System.nanoTime() - t0) / 1_000_000L
            }
            assertTrue("Dispatchers.IO must not starve during proxy storm (took ${ioLatencyMs}ms)", ioLatencyMs < 500L)

            // Wait briefly for bad handshakes to be drained & rejected quickly (< 2s instead of 10s+ hang)
            withTimeout(3_000L) {
                while (server.stats.connectionsBad.get() < 72L) {
                    delay(50L)
                }
            }
            assertTrue("Expected all 72 bad handshakes recorded", server.stats.connectionsBad.get() >= 72L)

            // Emergency abort + stop must finish cleanly in < 2s AND still run full teardown
            ProxyLogger.clear()
            val stopMs = withTimeout(2_500L) {
                val t0 = System.nanoTime()
                server.abortImmediately()
                server.stop()
                (System.nanoTime() - t0) / 1_000_000L
            }
            assertTrue("Server stop must finish fast (took ${stopMs}ms)", stopMs < 2_500L)
            assertTrue(
                "stop() after abortImmediately() must still run full cleanup",
                ProxyLogger.logs.value.any { it.message.contains("Прокси остановлен") }
            )
        } finally {
            sockets.forEach { runCatching { it.close() } }
            runCatching { server.abortImmediately() }
            runCatching { server.stop() }
        }
    }
}
