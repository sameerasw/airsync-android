package com.sameerasw.airsync.utils

import javax.crypto.SecretKey

class SocketAuth(
    private val key: SecretKey,
    val clientNonce: ByteArray = AuthProof.nonce()
) {

    enum class State { WAITING, LEGACY, SEQUENCED }

    @Volatile
    var state = State.WAITING
        private set

    val serverVerified: Boolean get() = state == State.SEQUENCED

    var clientSid: String? = null
        private set
    var serverSid: String? = null
        private set

    private var challenged = false
    private var outSeq = 0L
    private var lastInSeq = 0L

    fun helloJson(): String =
        """{"type":"authHello","data":{"clientNonce":"${AuthProof.encode(clientNonce)}"}}"""

    @Synchronized
    fun fallBackToLegacy(): Boolean {
        if (state != State.WAITING) return false
        state = State.LEGACY
        return true
    }

    @Synchronized
    fun onChallenge(serverNonce: String?, proof: String?): String? {
        if (challenged || state == State.SEQUENCED) return null
        challenged = true
        val nonce = AuthProof.decode(serverNonce) ?: return null
        val serverProof = AuthProof.decode(proof) ?: return null
        if (!AuthProof.isValidServerProof(serverProof, key, clientNonce, nonce)) return null
        clientSid = AuthProof.sessionId(AuthProof.Direction.CLIENT, key, clientNonce, nonce)
        serverSid = AuthProof.sessionId(AuthProof.Direction.SERVER, key, clientNonce, nonce)
        val clientProof = AuthProof.clientProof(key, clientNonce, nonce)
        return """{"type":"authResponse","data":{"proof":"${AuthProof.encode(clientProof)}"}}"""
    }

    @Synchronized
    fun respondAndSequence(response: String, send: (String) -> Boolean): Boolean {
        if (clientSid == null || state == State.SEQUENCED) return false
        if (!send(response)) return false
        state = State.SEQUENCED
        return true
    }

    @Synchronized
    fun write(message: String, send: (String) -> Boolean): Boolean {
        val framed = when (state) {
            State.WAITING -> return false
            State.LEGACY -> message
            State.SEQUENCED -> MessageEnvelope.sequence(message, clientSid!!, ++outSeq)
        }
        return send(framed)
    }

    @Synchronized
    fun writeUnsequenced(message: String, send: (String) -> Boolean): Boolean = send(message)

    @Synchronized
    fun accept(message: String): String? {
        if (state != State.SEQUENCED) return null
        val match = SEQUENCE_PREFIX.find(message) ?: return "missing sid or seq"
        if (match.groupValues[1] != serverSid) return "wrong sid"
        val seq = match.groupValues[2].toLongOrNull() ?: return "missing sid or seq"
        if (seq <= lastInSeq) return "stale seq"
        lastInSeq = seq
        return null
    }

    fun acceptsMacInfo(version: Int?): Boolean = version == null || version < 2 || serverVerified

    companion object {
        private val SEQUENCE_PREFIX = Regex("""^\s*\{\s*"sid"\s*:\s*"([A-Za-z0-9+/=]{1,64})"\s*,\s*"seq"\s*:\s*(-?\d{1,20})\s*[,}]""")

        fun isAuthMessage(type: String): Boolean =
            type == "authHello" || type == "authChallenge" || type == "authResponse"
    }
}
