package com.requiemsystems.tgwsproxy.core

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor
import kotlin.math.abs

private val secureRandom = SecureRandom()

fun randomBytes(size: Int): ByteArray = ByteArray(size).also { secureRandom.nextBytes(it) }

fun sha256(vararg parts: ByteArray): ByteArray {
    val md = MessageDigest.getInstance("SHA-256")
    for (p in parts) {
        md.update(p)
    }
    return md.digest()
}

fun hexToBytes(hex: String): ByteArray {
    val clean = hex.trim()
    require(clean.length % 2 == 0) { "Invalid hex length: ${clean.length}" }
    return ByteArray(clean.length / 2) { i ->
        val hi = Character.digit(clean[i * 2], 16)
        val lo = Character.digit(clean[i * 2 + 1], 16)
        require(hi >= 0 && lo >= 0) { "Invalid hex character at ${i * 2}" }
        ((hi shl 4) or lo).toByte()
    }
}

class AesCtrStream(key: ByteArray, iv: ByteArray) {
    private val cipher: Cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    }

    fun update(input: ByteArray, offset: Int = 0, len: Int = input.size - offset): ByteArray {
        if (len == 0) return ByteArray(0)
        return cipher.update(input, offset, len) ?: ByteArray(0)
    }
}

class CryptoCtx(
    val cltDec: AesCtrStream,
    val cltEnc: AesCtrStream,
    val tgEnc: AesCtrStream,
    val tgDec: AesCtrStream
)

data class HandshakeResult(
    val dcId: Int,
    val isMedia: Boolean,
    val protoTag: ByteArray,
    val protoInt: Int,
    val clientDecPrekeyIv: ByteArray
)

object MtProtoCrypto {

    private val reservedStarts: List<ByteArray> = listOf(
        "HEAD".toByteArray(Charsets.US_ASCII),
        "POST".toByteArray(Charsets.US_ASCII),
        "GET ".toByteArray(Charsets.US_ASCII),
        "OPTI".toByteArray(Charsets.US_ASCII),
        ProxyConstants.PROTO_TAG_INTERMEDIATE,
        ProxyConstants.PROTO_TAG_SECURE,
        byteArrayOf(0x16, 0x03, 0x01, 0x02)
    )

    private fun matchesPrefix4(data: ByteArray, prefix4: ByteArray): Boolean {
        return data[0] == prefix4[0] &&
            data[1] == prefix4[1] &&
            data[2] == prefix4[2] &&
            data[3] == prefix4[3]
    }

    private fun readInt32BE(buf: ByteArray, offset: Int): Int {
        return ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)
    }

    fun tryHandshake(handshake: ByteArray, secret: ByteArray): HandshakeResult? {
        if (handshake.size != ProxyConstants.HANDSHAKE_LEN) return null

        val decPrekeyAndIv = handshake.copyOfRange(
            ProxyConstants.SKIP_LEN,
            ProxyConstants.SKIP_LEN + ProxyConstants.PREKEY_LEN + ProxyConstants.IV_LEN
        )
        val decPrekey = decPrekeyAndIv.copyOfRange(0, ProxyConstants.PREKEY_LEN)
        val decIv = decPrekeyAndIv.copyOfRange(ProxyConstants.PREKEY_LEN, decPrekeyAndIv.size)

        val decKey = sha256(decPrekey, secret)
        val decryptor = AesCtrStream(decKey, decIv)
        val decrypted = decryptor.update(handshake)

        val protoTag = decrypted.copyOfRange(
            ProxyConstants.PROTO_TAG_POS,
            ProxyConstants.PROTO_TAG_POS + 4
        )
        val protoBe = readInt32BE(protoTag, 0)
        val protoInt = when (protoBe) {
            ProxyConstants.PROTO_ABRIDGED_INT -> ProxyConstants.PROTO_ABRIDGED_INT
            ProxyConstants.PROTO_INTERMEDIATE_INT -> ProxyConstants.PROTO_INTERMEDIATE_INT
            ProxyConstants.PROTO_PADDED_INTERMEDIATE_INT -> ProxyConstants.PROTO_PADDED_INTERMEDIATE_INT
            else -> return null
        }

        val dcLow = decrypted[ProxyConstants.DC_IDX_POS].toInt() and 0xFF
        val dcHigh = decrypted[ProxyConstants.DC_IDX_POS + 1].toInt()
        val dcIdx = ((dcHigh shl 8) or dcLow).toShort().toInt()
        val dcId = abs(dcIdx)
        val isMedia = dcIdx < 0

        return HandshakeResult(
            dcId = dcId,
            isMedia = isMedia,
            protoTag = protoTag,
            protoInt = protoInt,
            clientDecPrekeyIv = decPrekeyAndIv
        )
    }

    fun generateRelayInit(protoTag: ByteArray, dcIdx: Int): ByteArray {
        var rnd: ByteArray
        while (true) {
            rnd = randomBytes(ProxyConstants.HANDSHAKE_LEN)
            if ((rnd[0].toInt() and 0xFF) == 0xEF) continue
            if (reservedStarts.any { matchesPrefix4(rnd, it) }) continue
            if (rnd[4] == 0.toByte() && rnd[5] == 0.toByte() && rnd[6] == 0.toByte() && rnd[7] == 0.toByte()) {
                continue
            }
            break
        }

        val encKey = rnd.copyOfRange(ProxyConstants.SKIP_LEN, ProxyConstants.SKIP_LEN + ProxyConstants.PREKEY_LEN)
        val encIv = rnd.copyOfRange(
            ProxyConstants.SKIP_LEN + ProxyConstants.PREKEY_LEN,
            ProxyConstants.SKIP_LEN + ProxyConstants.PREKEY_LEN + ProxyConstants.IV_LEN
        )
        val encryptor = AesCtrStream(encKey, encIv)

        val tailPlain = ByteArray(8)
        System.arraycopy(protoTag, 0, tailPlain, 0, 4)
        val dcShort = dcIdx.toShort().toInt()
        tailPlain[4] = (dcShort and 0xFF).toByte()
        tailPlain[5] = ((dcShort ushr 8) and 0xFF).toByte()
        val pad2 = randomBytes(2)
        tailPlain[6] = pad2[0]
        tailPlain[7] = pad2[1]

        val encryptedFull = encryptor.update(rnd)
        val result = rnd.copyOf()
        for (i in 0 until 8) {
            val keystreamByte = encryptedFull[56 + i] xor rnd[56 + i]
            result[56 + i] = tailPlain[i] xor keystreamByte
        }
        return result
    }

    fun buildCryptoCtx(clientDecPrekeyIv: ByteArray, secret: ByteArray, relayInit: ByteArray): CryptoCtx {
        val cltDecPrekey = clientDecPrekeyIv.copyOfRange(0, ProxyConstants.PREKEY_LEN)
        val cltDecIv = clientDecPrekeyIv.copyOfRange(ProxyConstants.PREKEY_LEN, clientDecPrekeyIv.size)
        val cltDecKey = sha256(cltDecPrekey, secret)

        val cltEncPrekeyIv = clientDecPrekeyIv.reversedArray()
        val cltEncKey = sha256(cltEncPrekeyIv.copyOfRange(0, ProxyConstants.PREKEY_LEN), secret)
        val cltEncIv = cltEncPrekeyIv.copyOfRange(ProxyConstants.PREKEY_LEN, cltEncPrekeyIv.size)

        val cltDec = AesCtrStream(cltDecKey, cltDecIv)
        val cltEnc = AesCtrStream(cltEncKey, cltEncIv)
        cltDec.update(ProxyConstants.ZERO_64)

        val relayEncKey = relayInit.copyOfRange(
            ProxyConstants.SKIP_LEN,
            ProxyConstants.SKIP_LEN + ProxyConstants.PREKEY_LEN
        )
        val relayEncIv = relayInit.copyOfRange(
            ProxyConstants.SKIP_LEN + ProxyConstants.PREKEY_LEN,
            ProxyConstants.SKIP_LEN + ProxyConstants.PREKEY_LEN + ProxyConstants.IV_LEN
        )

        val relayDecPrekeyIv = relayInit.copyOfRange(
            ProxyConstants.SKIP_LEN,
            ProxyConstants.SKIP_LEN + ProxyConstants.PREKEY_LEN + ProxyConstants.IV_LEN
        ).reversedArray()
        val relayDecKey = relayDecPrekeyIv.copyOfRange(0, ProxyConstants.KEY_LEN)
        val relayDecIv = relayDecPrekeyIv.copyOfRange(ProxyConstants.KEY_LEN, relayDecPrekeyIv.size)

        val tgEnc = AesCtrStream(relayEncKey, relayEncIv)
        val tgDec = AesCtrStream(relayDecKey, relayDecIv)
        tgEnc.update(ProxyConstants.ZERO_64)

        return CryptoCtx(cltDec = cltDec, cltEnc = cltEnc, tgEnc = tgEnc, tgDec = tgDec)
    }
}

class MsgSplitter(private val protoInt: Int) {
    private var cipherBuf = ByteArray(0)
    private var plainBuf = ByteArray(0)
    private var bufLen = 0
    private var disabled = false

    fun split(chunk: ByteArray, plain: ByteArray): List<ByteArray> {
        if (chunk.isEmpty()) return emptyList()
        if (disabled) return listOf(chunk)

        appendBuffers(chunk, plain)

        val parts = ArrayList<ByteArray>()
        var offset = 0
        while (offset < bufLen) {
            val packetLen = nextPacketLen(offset, bufLen - offset) ?: break
            if (packetLen <= 0) {
                parts.add(cipherBuf.copyOfRange(offset, bufLen))
                offset = bufLen
                disabled = true
                break
            }
            parts.add(cipherBuf.copyOfRange(offset, offset + packetLen))
            offset += packetLen
        }

        if (offset > 0) {
            val remaining = bufLen - offset
            if (remaining > 0) {
                System.arraycopy(cipherBuf, offset, cipherBuf, 0, remaining)
                System.arraycopy(plainBuf, offset, plainBuf, 0, remaining)
            }
            bufLen = remaining
        }
        return parts
    }

    fun flush(): List<ByteArray> {
        if (bufLen == 0) return emptyList()
        val tail = cipherBuf.copyOfRange(0, bufLen)
        bufLen = 0
        return listOf(tail)
    }

    private fun appendBuffers(chunk: ByteArray, plain: ByteArray) {
        val needed = bufLen + chunk.size
        if (cipherBuf.size < needed) {
            val newCap = maxOf(needed, cipherBuf.size * 2, 4096)
            cipherBuf = cipherBuf.copyOf(newCap)
            plainBuf = plainBuf.copyOf(newCap)
        }
        System.arraycopy(chunk, 0, cipherBuf, bufLen, chunk.size)
        System.arraycopy(plain, 0, plainBuf, bufLen, plain.size)
        bufLen += chunk.size
    }

    private fun nextPacketLen(offset: Int, avail: Int): Int? {
        if (avail <= 0) return null
        return when (protoInt) {
            ProxyConstants.PROTO_ABRIDGED_INT -> nextAbridgedLen(offset, avail)
            ProxyConstants.PROTO_INTERMEDIATE_INT,
            ProxyConstants.PROTO_PADDED_INTERMEDIATE_INT -> nextIntermediateLen(offset, avail)
            else -> 0
        }
    }

    private fun nextAbridgedLen(offset: Int, avail: Int): Int? {
        val first = plainBuf[offset].toInt() and 0xFF
        val payloadLen: Int
        val headerLen: Int
        if (first == 0x7F || first == 0xFF) {
            if (avail < 4) return null
            val words = (plainBuf[offset + 1].toInt() and 0xFF) or
                ((plainBuf[offset + 2].toInt() and 0xFF) shl 8) or
                ((plainBuf[offset + 3].toInt() and 0xFF) shl 16)
            payloadLen = words * 4
            headerLen = 4
        } else {
            payloadLen = (first and 0x7F) * 4
            headerLen = 1
        }
        if (payloadLen <= 0) return 0
        val packetLen = headerLen + payloadLen
        if (avail < packetLen) return null
        return packetLen
    }

    private fun nextIntermediateLen(offset: Int, avail: Int): Int? {
        if (avail < 4) return null
        val raw = (plainBuf[offset].toInt() and 0xFF) or
            ((plainBuf[offset + 1].toInt() and 0xFF) shl 8) or
            ((plainBuf[offset + 2].toInt() and 0xFF) shl 16) or
            ((plainBuf[offset + 3].toInt() and 0xFF) shl 24)
        val payloadLen = raw and 0x7FFFFFFF
        if (payloadLen <= 0) return 0
        val packetLen = 4 + payloadLen
        if (avail < packetLen) return null
        return packetLen
    }
}
