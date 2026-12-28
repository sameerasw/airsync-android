package com.sameerasw.airsync.utils

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

object AuthProof {

    const val NONCE_SIZE = 32

    private const val HMAC = "HmacSHA256"
    private val AUTH_LABEL = "airsync/v2/auth".toByteArray(Charsets.US_ASCII)
    private val SERVER_LABEL = "airsync/v2/server".toByteArray(Charsets.US_ASCII)
    private val CLIENT_LABEL = "airsync/v2/client".toByteArray(Charsets.US_ASCII)

    enum class Direction(val label: String) { CLIENT("client"), SERVER("server") }

    fun nonce(): ByteArray = ByteArray(NONCE_SIZE).also { SecureRandom().nextBytes(it) }

    fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun decode(base64: String?): ByteArray? {
        if (base64.isNullOrEmpty()) return null
        return try {
            Base64.getDecoder().decode(base64).takeIf { it.size == NONCE_SIZE }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun authKey(key: SecretKey): ByteArray = hmac(key.encoded, AUTH_LABEL)

    fun serverProof(key: SecretKey, clientNonce: ByteArray, serverNonce: ByteArray): ByteArray =
        hmac(authKey(key), SERVER_LABEL + clientNonce + serverNonce)

    fun clientProof(key: SecretKey, clientNonce: ByteArray, serverNonce: ByteArray): ByteArray =
        hmac(authKey(key), CLIENT_LABEL + clientNonce + serverNonce)

    fun sessionId(direction: Direction, key: SecretKey, clientNonce: ByteArray, serverNonce: ByteArray): String {
        val label = "airsync/v2/session/${direction.label}".toByteArray(Charsets.US_ASCII)
        return encode(hmac(authKey(key), label + clientNonce + serverNonce).copyOf(16))
    }

    fun isValidServerProof(
        proof: ByteArray,
        key: SecretKey,
        clientNonce: ByteArray,
        serverNonce: ByteArray
    ): Boolean {
        if (proof.size != NONCE_SIZE || clientNonce.size != NONCE_SIZE || serverNonce.size != NONCE_SIZE) return false
        return MessageDigest.isEqual(proof, serverProof(key, clientNonce, serverNonce))
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance(HMAC).run {
            init(SecretKeySpec(key, HMAC))
            doFinal(data)
        }
}
