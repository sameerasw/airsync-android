package com.sameerasw.airsync.data.ble

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.io.ByteArrayOutputStream

class BleCipher(pairingKey: ByteArray, macNonce: ByteArray, phoneNonce: ByteArray, isPhone: Boolean = true) {

    private val sendKey: ByteArray
    private val receiveKey: ByteArray
    val traceLabel: String
    private var sendSeq = 0L
    private val lastAccepted = HashMap<UUID, Long>()

    init {
        val root = hmac(pairingKey, "airsync/v2/ble".toByteArray(Charsets.US_ASCII))
        val phoneKey = hmac(root, "airsync/v2/ble/phone".toByteArray(Charsets.US_ASCII) + macNonce + phoneNonce)
        val macKey = hmac(root, "airsync/v2/ble/mac".toByteArray(Charsets.US_ASCII) + macNonce + phoneNonce)
        sendKey = if (isPhone) phoneKey else macKey
        receiveKey = if (isPhone) macKey else phoneKey
        traceLabel = hmac(phoneKey, "airsync/v2/ble/trace".toByteArray(Charsets.US_ASCII))
            .copyOf(4).joinToString("") { "%02x".format(it) }
    }

    @Synchronized
    fun seal(plain: ByteArray, characteristic: UUID): ByteArray {
        val seq = ++sendSeq
        return seal(sendKey, seq, plain, characteristic)
    }

    @Synchronized
    fun open(frame: ByteArray, characteristic: UUID): ByteArray? {
        if (frame.size < OVERHEAD || frame[0] != VERSION) return null
        val seq = ByteBuffer.wrap(frame, 1, 8).long
        if (seq <= (lastAccepted[characteristic] ?: 0L)) return null
        val plain = try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(receiveKey, "AES"), GCMParameterSpec(128, nonce(seq)))
                updateAAD(aad(characteristic))
                doFinal(frame, 9, frame.size - 9)
            }
        } catch (_: Exception) {
            return null
        }
        lastAccepted[characteristic] = seq
        return plain
    }

    companion object {
        fun seqOf(frame: ByteArray): Long = ByteBuffer.wrap(frame, 1, 8).long

        const val VERSION: Byte = 0x01
        const val OVERHEAD = 1 + 8 + 16

        fun seal(key: ByteArray, seq: Long, plain: ByteArray, characteristic: UUID): ByteArray {
            val sealed = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(seq)))
                updateAAD(aad(characteristic))
                doFinal(plain)
            }
            return ByteBuffer.allocate(9 + sealed.size).put(VERSION).putLong(seq).put(sealed).array()
        }

        fun fingerprint(pairingKey: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(pairingKey).joinToString("") { "%02x".format(it) }

        fun truncateUtf8(text: String, maxBytes: Int): String {
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size <= maxBytes) return text
            var end = maxOf(maxBytes, 0)
            while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
            return String(bytes, 0, end, Charsets.UTF_8)
        }

        internal fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(key, "HmacSHA256"))
                doFinal(data)
            }

        private fun nonce(seq: Long): ByteArray = ByteBuffer.allocate(12).putInt(0).putLong(seq).array()

        private fun aad(characteristic: UUID): ByteArray =
            characteristic.toString().lowercase().toByteArray(Charsets.US_ASCII)
    }
}

object BleAuthPolicy {

    const val PLAIN_VERSION = 2
    const val ENCRYPTED_VERSION = 3

    fun versionFor(helloOpcode: Byte): Int? = when (helloOpcode) {
        BleConstants.AUTH_HELLO -> PLAIN_VERSION
        BleConstants.AUTH_HELLO_ENCRYPTED -> ENCRYPTED_VERSION
        else -> null
    }

    fun acceptsHello(version: Int, encryptedFingerprint: String?, keyFingerprint: String): Boolean =
        version == ENCRYPTED_VERSION || encryptedFingerprint != keyFingerprint

    fun proof(label: Char, version: Int, token: String, clientNonce: ByteArray, serverNonce: ByteArray): ByteArray {
        val prefix = if (version >= ENCRYPTED_VERSION) byteArrayOf(label.code.toByte(), version.toByte())
        else byteArrayOf(label.code.toByte())
        return BleCipher.hmac(token.toByteArray(Charsets.UTF_8), prefix + clientNonce + serverNonce)
            .copyOf(BleConstants.AUTH_PROOF_BYTES)
    }
}

class BleFrameReassembler {
    private val chunks = HashMap<Int, ByteArray>()
    private var total = -1

    fun add(packet: ByteArray): ByteArray? {
        if (packet.size < BleConstants.CHUNK_HEADER_SIZE) return null
        val buffer = ByteBuffer.wrap(packet)
        val index = buffer.short.toInt() and 0xFFFF
        val count = buffer.short.toInt() and 0xFFFF
        if (count == 0 || index >= count) return null
        if (index == 0 || count != total) {
            chunks.clear()
            total = count
        }
        chunks[index] = packet.copyOfRange(BleConstants.CHUNK_HEADER_SIZE, packet.size)
        if (chunks.size != total) return null
        val out = ByteArrayOutputStream()
        for (i in 0 until total) out.write(chunks.getValue(i))
        clear()
        return out.toByteArray()
    }

    fun clear() {
        chunks.clear()
        total = -1
    }

    companion object {
        fun split(data: ByteArray, maxValueLength: Int): List<ByteArray> {
            val room = maxValueLength - BleConstants.CHUNK_HEADER_SIZE
            if (room <= 0) return emptyList()
            val count = maxOf(1, (data.size + room - 1) / room)
            if (count > 0xFFFF) return emptyList()
            return (0 until count).map { i ->
                val part = data.copyOfRange(i * room, minOf((i + 1) * room, data.size))
                ByteBuffer.allocate(BleConstants.CHUNK_HEADER_SIZE + part.size)
                    .putShort(i.toShort()).putShort(count.toShort()).put(part).array()
            }
        }
    }
}
