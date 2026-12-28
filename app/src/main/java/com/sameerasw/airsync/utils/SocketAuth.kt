package com.sameerasw.airsync.utils

import javax.crypto.SecretKey

class SocketAuth(
    private val key: SecretKey,
    val clientNonce: ByteArray = AuthProof.nonce()
) {

    var serverVerified = false
        private set

    private var challenged = false

    fun helloJson(): String =
        """{"type":"authHello","data":{"clientNonce":"${AuthProof.encode(clientNonce)}"}}"""

    fun onChallenge(serverNonce: String?, proof: String?): String? {
        if (challenged) return null
        challenged = true
        val nonce = AuthProof.decode(serverNonce) ?: return null
        val serverProof = AuthProof.decode(proof) ?: return null
        if (!AuthProof.isValidServerProof(serverProof, key, clientNonce, nonce)) return null
        serverVerified = true
        val clientProof = AuthProof.clientProof(key, clientNonce, nonce)
        return """{"type":"authResponse","data":{"proof":"${AuthProof.encode(clientProof)}"}}"""
    }

    fun acceptsMacInfo(version: Int?): Boolean = version == null || version < 2 || serverVerified

    companion object {
        fun isAuthMessage(type: String): Boolean =
            type == "authHello" || type == "authChallenge" || type == "authResponse"
    }
}
