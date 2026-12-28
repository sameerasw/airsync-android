package com.sameerasw.airsync

import com.google.gson.JsonParser
import com.sameerasw.airsync.utils.AuthProof
import com.sameerasw.airsync.utils.SocketAuth
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

class SocketAuthTest {

    private fun b64(s: String) = Base64.getDecoder().decode(s)

    private val key = SecretKeySpec(b64("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="), "AES")
    private val clientNonce = b64("ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8=")
    private val serverNonce = "QEFCQ0RFRkdISUpLTE1OT1BRUlNUVVZXWFlaW1xdXl8="
    private val serverProof = "qTZKBW43ijgBnzoLpL1F1kxmekra2P21+19Rz2/7njE="
    private val clientProof = "R5HzAd37ndsZR5o39WsAlENPfJl2bOSiUfzbseinrJs="

    private fun proofOf(json: String) =
        JsonParser.parseString(json).asJsonObject.getAsJsonObject("data").get("proof").asString

    @Test
    fun matchesVector() {
        assertEquals("aAONz/WMrPxQid2V734a+0Nh62cwgISDl/gPr9qrBAI=", AuthProof.encode(AuthProof.authKey(key)))
        assertEquals(serverProof, AuthProof.encode(AuthProof.serverProof(key, clientNonce, b64(serverNonce))))
        assertEquals(clientProof, AuthProof.encode(AuthProof.clientProof(key, clientNonce, b64(serverNonce))))
    }

    @Test
    fun fullSuccess() {
        val auth = SocketAuth(key, clientNonce)
        val hello = JsonParser.parseString(auth.helloJson()).asJsonObject
        assertEquals("authHello", hello.get("type").asString)
        assertEquals("ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8=", hello.getAsJsonObject("data").get("clientNonce").asString)

        val response = auth.onChallenge(serverNonce, serverProof)
        assertNotNull(response)
        assertEquals("authResponse", JsonParser.parseString(response).asJsonObject.get("type").asString)
        assertEquals(clientProof, proofOf(response!!))
        assertFalse(auth.serverVerified)
        assertTrue(auth.respondAndSequence(response) { true })
        assertTrue(auth.serverVerified)
        assertTrue(auth.acceptsMacInfo(2))
    }

    @Test
    fun rejectsWrongKey() {
        val other = SecretKeySpec(ByteArray(32) { 7 }, "AES")
        assertNull(SocketAuth(other, clientNonce).onChallenge(serverNonce, serverProof))
    }

    @Test
    fun rejectsReflectedClientProof() {
        assertNull(SocketAuth(key, clientNonce).onChallenge(serverNonce, clientProof))
    }

    @Test
    fun rejectsChangedNonce() {
        val changed = clientNonce.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertNull(SocketAuth(key, changed).onChallenge(serverNonce, serverProof))
        assertFalse(AuthProof.isValidServerProof(b64(serverProof), key, b64(serverNonce), clientNonce))
    }

    @Test
    fun rejectsWrongLengthsAndBadBase64() {
        assertNull(AuthProof.decode(null))
        assertNull(AuthProof.decode(""))
        assertNull(AuthProof.decode("not base64!"))
        assertNull(AuthProof.decode(AuthProof.encode(ByteArray(31))))
        assertNull(AuthProof.decode(AuthProof.encode(ByteArray(33))))
        assertArrayEquals(clientNonce, AuthProof.decode(AuthProof.encode(clientNonce)))
        assertFalse(AuthProof.isValidServerProof(b64(serverProof).copyOf(16), key, clientNonce, b64(serverNonce)))
        assertNull(SocketAuth(key, clientNonce).onChallenge("", serverProof))
        assertNull(SocketAuth(key, clientNonce).onChallenge(serverNonce, null))
    }

    @Test
    fun acceptsOnlyOneChallenge() {
        val auth = SocketAuth(key, clientNonce)
        assertNotNull(auth.onChallenge(serverNonce, serverProof))
        assertNull(auth.onChallenge(serverNonce, serverProof))

        val failed = SocketAuth(key, clientNonce)
        assertNull(failed.onChallenge(serverNonce, clientProof))
        assertNull(failed.onChallenge(serverNonce, serverProof))
        assertFalse(failed.serverVerified)
    }

    @Test
    fun rejectsV2MacInfoWithoutProof() {
        val auth = SocketAuth(key, clientNonce)
        assertFalse(auth.acceptsMacInfo(2))
        assertFalse(auth.acceptsMacInfo(3))
    }

    @Test
    fun acceptsOldMacInfo() {
        val auth = SocketAuth(key, clientNonce)
        assertTrue(auth.acceptsMacInfo(null))
        assertTrue(auth.acceptsMacInfo(1))
    }

    @Test
    fun noncesAreRandom() {
        assertEquals(32, AuthProof.nonce().size)
        assertFalse(AuthProof.nonce().contentEquals(AuthProof.nonce()))
        assertFalse(SocketAuth(key).clientNonce.contentEquals(SocketAuth(key).clientNonce))
    }

    @Test
    fun recognisesAuthMessages() {
        assertTrue(SocketAuth.isAuthMessage("authChallenge"))
        assertTrue(SocketAuth.isAuthMessage("authHello"))
        assertTrue(SocketAuth.isAuthMessage("authResponse"))
        assertFalse(SocketAuth.isAuthMessage("macInfo"))
        assertFalse(SocketAuth.isAuthMessage("author"))
    }
}
