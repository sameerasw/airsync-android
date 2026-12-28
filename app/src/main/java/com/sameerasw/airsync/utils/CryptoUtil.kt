package com.sameerasw.airsync.utils

import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object CryptoUtil {

    private const val AES_GCM_NOPADDING = "AES/GCM/NoPadding"
    private const val NONCE_SIZE_BYTES = 12
    private const val TAG_SIZE_BITS = 128

    fun parseKey(base64Key: String?): SecretKey? {
        val bytes = try {
            java.util.Base64.getDecoder().decode(base64Key?.trim() ?: return null)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return if (bytes.size == 32) SecretKeySpec(bytes, "AES") else null
    }

    fun decodeKey(base64Key: String): SecretKey {
        val keyBytes = Base64.decode(base64Key, Base64.DEFAULT)
        return SecretKeySpec(keyBytes, "AES")
    }

    fun decryptMessage(base64Combined: String, key: SecretKey): String? {
        return try {
            val combined = java.util.Base64.getDecoder().decode(base64Combined)

            if (combined.size < NONCE_SIZE_BYTES) {
                return null // Invalid message
            }

            val nonce = combined.copyOfRange(0, NONCE_SIZE_BYTES)
            val ciphertextWithTag = combined.copyOfRange(NONCE_SIZE_BYTES, combined.size)

            val cipher = Cipher.getInstance(AES_GCM_NOPADDING)
            val spec = GCMParameterSpec(TAG_SIZE_BITS, nonce)
            cipher.init(Cipher.DECRYPT_MODE, key, spec)

            val plainBytes = cipher.doFinal(ciphertextWithTag)
            String(plainBytes, StandardCharsets.UTF_8)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun encryptMessage(message: String, key: SecretKey): String? {
        return try {
            val nonce = ByteArray(NONCE_SIZE_BYTES)
            SecureRandom().nextBytes(nonce)

            val cipher = Cipher.getInstance(AES_GCM_NOPADDING)
            val spec = GCMParameterSpec(TAG_SIZE_BITS, nonce)
            cipher.init(Cipher.ENCRYPT_MODE, key, spec)

            val ciphertext = cipher.doFinal(message.toByteArray(StandardCharsets.UTF_8))

            val combined = nonce + ciphertext
            java.util.Base64.getEncoder().encodeToString(combined)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}


object ReplayGuard {
    private const val CAPACITY = 4096
    private const val NONCE_BASE64_CHARS = 16

    private val seen = object : LinkedHashMap<String, Boolean>(CAPACITY, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > CAPACITY
    }

    /** False if this message's GCM nonce (its first 12 bytes) was already accepted. */
    @Synchronized
    fun firstSighting(base64Message: String): Boolean {
        if (base64Message.length <= NONCE_BASE64_CHARS) return false
        return seen.put(base64Message.substring(0, NONCE_BASE64_CHARS), true) == null
    }
}
