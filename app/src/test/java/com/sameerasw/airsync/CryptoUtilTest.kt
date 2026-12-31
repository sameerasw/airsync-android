package com.sameerasw.airsync

import com.sameerasw.airsync.utils.CryptoUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

class CryptoUtilTest {

    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    private val vector = "AAECAwQFBgcICQoLPCCiYrWA4CGvMf7l1stUT+e381XSQSQBRcJWNK67P8odyRJJDOExQv4="
    private val vectorPlain = """{"type":"ping","data":{}}"""

    private fun flipped(message: String, index: Int): String {
        val bytes = Base64.getDecoder().decode(message)
        bytes[index] = (bytes[index].toInt() xor 0x01).toByte()
        return Base64.getEncoder().encodeToString(bytes)
    }

    @Test
    fun decryptsKnownVector() {
        assertEquals(vectorPlain, CryptoUtil.decryptMessage(vector, key))
    }

    @Test
    fun roundTripsUnicode() {
        val text = """{"type":"notification","data":{"title":"ආයුබෝවන් 👋","body":"🎉 ok"}}"""
        val enc = CryptoUtil.encryptMessage(text, key)
        assertNotNull(enc)
        assertEquals(text, CryptoUtil.decryptMessage(enc!!, key))
    }

    @Test
    fun encryptedLayoutIsNonceCiphertextTag() {
        val enc = CryptoUtil.encryptMessage(vectorPlain, key)!!
        val bytes = Base64.getDecoder().decode(enc)
        assertEquals(12 + vectorPlain.toByteArray().size + 16, bytes.size)
    }

    @Test
    fun rejectsTamperedNonce() {
        assertNull(CryptoUtil.decryptMessage(flipped(vector, 0), key))
    }

    @Test
    fun rejectsTamperedCiphertext() {
        assertNull(CryptoUtil.decryptMessage(flipped(vector, 12), key))
    }

    @Test
    fun rejectsTamperedTag() {
        val size = Base64.getDecoder().decode(vector).size
        assertNull(CryptoUtil.decryptMessage(flipped(vector, size - 1), key))
    }

    @Test
    fun rejectsWrongKey() {
        val other = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")
        assertNull(CryptoUtil.decryptMessage(vector, other))
    }

    @Test
    fun usesFreshNonceEachTime() {
        val a = CryptoUtil.encryptMessage(vectorPlain, key)
        val b = CryptoUtil.encryptMessage(vectorPlain, key)
        assertNotEquals(a, b)
    }

    @Test
    fun rejectsMalformedInput() {
        val short = Base64.getEncoder().encodeToString(ByteArray(20))
        listOf("", "not base64!", "AAAA", short, vector.dropLast(4)).forEach {
            assertNull(it, CryptoUtil.decryptMessage(it, key))
        }
    }
}
