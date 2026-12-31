package com.sameerasw.airsync

import com.google.gson.JsonParser
import com.sameerasw.airsync.utils.AuthProof
import com.sameerasw.airsync.utils.MessageEnvelope
import com.sameerasw.airsync.utils.SocketAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.Collections
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

class SequenceTest {

    private fun b64(s: String) = Base64.getDecoder().decode(s)

    private val key = SecretKeySpec(b64("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="), "AES")
    private val clientNonce = b64("ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8=")
    private val serverNonce = "QEFCQ0RFRkdISUpLTE1OT1BRUlNUVVZXWFlaW1xdXl8="
    private val serverProof = "qTZKBW43ijgBnzoLpL1F1kxmekra2P21+19Rz2/7njE="
    private val clientSid = "nW2HuhvDPNGll+cPbbTRrA=="
    private val serverSid = "fjDU5AOhJ91ePIgAB5a+AA=="
    private val sample =
        """{"sid":"nW2HuhvDPNGll+cPbbTRrA==","seq":7,"v":2,"id":"3f2b8c1e-9a4d-4e7b-8c21-5d6f0a1b2c3d","ts":1767000000000,"type":"ping","data":{}}"""

    private fun sequenced(): SocketAuth {
        val auth = SocketAuth(key, clientNonce)
        val response = auth.onChallenge(serverNonce, serverProof)!!
        assertTrue(auth.respondAndSequence(response) { true })
        return auth
    }

    private fun fromMac(seq: Long, sid: String = serverSid) =
        MessageEnvelope.sequence("""{"v":2,"id":"a","ts":1,"type":"ping","data":{}}""", sid, seq)

    @Test
    fun matchesVector() {
        assertEquals(clientSid, AuthProof.sessionId(AuthProof.Direction.CLIENT, key, clientNonce, b64(serverNonce)))
        assertEquals(serverSid, AuthProof.sessionId(AuthProof.Direction.SERVER, key, clientNonce, b64(serverNonce)))
        val auth = sequenced()
        assertEquals(clientSid, auth.clientSid)
        assertEquals(serverSid, auth.serverSid)
    }

    @Test
    fun directionalIdsDiffer() {
        val auth = sequenced()
        assertNotEquals(auth.clientSid, auth.serverSid)
    }

    @Test
    fun rejectsReplayFromAnotherConnection() {
        val other = SocketAuth(key, AuthProof.nonce())
        val nonce = AuthProof.nonce()
        val proof = AuthProof.encode(AuthProof.serverProof(key, other.clientNonce, nonce))
        assertTrue(other.respondAndSequence(other.onChallenge(AuthProof.encode(nonce), proof)!!) { true })
        assertEquals("wrong sid", other.accept(fromMac(1)))
    }

    @Test
    fun rejectsDuplicateAndLowerSeq() {
        val auth = sequenced()
        assertNull(auth.accept(fromMac(5)))
        assertEquals("stale seq", auth.accept(fromMac(5)))
        assertEquals("stale seq", auth.accept(fromMac(4)))
    }

    @Test
    fun acceptsGap() {
        val auth = sequenced()
        assertNull(auth.accept(fromMac(1)))
        assertNull(auth.accept(fromMac(10)))
    }

    @Test
    fun rejectsReflectedMessage() {
        assertEquals("wrong sid", sequenced().accept(fromMac(1, sid = clientSid)))
    }

    @Test
    fun rejectsMissingSidOrSeq() {
        val auth = sequenced()
        assertEquals("missing sid or seq", auth.accept("""{"v":2,"id":"a","ts":1,"type":"ping","data":{}}"""))
        assertEquals("missing sid or seq", auth.accept("""{"sid":"$serverSid","type":"ping","data":{}}"""))
        assertEquals("missing sid or seq", auth.accept("""{"type":"ping","sid":"$serverSid","seq":1,"data":{}}"""))
    }

    @Test
    fun rejectsZeroNegativeBadTypesAndOverflow() {
        val auth = sequenced()
        assertEquals("stale seq", auth.accept(fromMac(0)))
        assertEquals("stale seq", auth.accept(fromMac(-3)))
        listOf(
            """{"sid":"$serverSid","seq":"5","type":"ping","data":{}}""",
            """{"sid":"$serverSid","seq":1.5,"type":"ping","data":{}}""",
            """{"sid":"$serverSid","seq":99999999999999999999,"type":"ping","data":{}}""",
            """{"sid":5,"seq":1,"type":"ping","data":{}}"""
        ).forEach { assertEquals(it, "missing sid or seq", auth.accept(it)) }
    }

    @Test
    fun droppedMessageDoesNotAdvanceState() {
        val auth = sequenced()
        assertNull(auth.accept(fromMac(3)))
        assertEquals("wrong sid", auth.accept(fromMac(100, sid = "forged")))
        assertNull(auth.accept(fromMac(4)))
    }

    @Test
    fun oldPeerIsUnchecked() {
        val auth = SocketAuth(key, clientNonce)
        assertNull(auth.accept("""{"type":"macInfo","data":{}}"""))
        assertTrue(auth.fallBackToLegacy())
        assertNull(auth.accept("""{"type":"macInfo","data":{}}"""))
        val sent = mutableListOf<String>()
        assertTrue(auth.write("""{"type":"status","data":{}}""") { sent.add(it) })
        assertEquals(listOf("""{"type":"status","data":{}}"""), sent)
    }

    @Test
    fun waitingBlocksWritesUntilChallenge() {
        val auth = SocketAuth(key, clientNonce)
        val sent = mutableListOf<String>()
        assertFalse(auth.write("""{"type":"status","data":{}}""") { sent.add(it) })
        assertTrue(auth.writeUnsequenced(auth.helloJson()) { sent.add(it) })
        assertEquals(1, sent.size)
        assertEquals(SocketAuth.State.WAITING, auth.state)
    }

    @Test
    fun fallbackOnlyFiresWhileWaiting() {
        val auth = sequenced()
        assertFalse(auth.fallBackToLegacy())
        assertEquals(SocketAuth.State.SEQUENCED, auth.state)
    }

    @Test
    fun lateChallengeAfterFallbackSwitchesToSequenced() {
        val auth = SocketAuth(key, clientNonce)
        assertTrue(auth.fallBackToLegacy())
        val response = auth.onChallenge(serverNonce, serverProof)!!
        assertTrue(auth.respondAndSequence(response) { true })
        assertEquals(SocketAuth.State.SEQUENCED, auth.state)
        val sent = mutableListOf<String>()
        auth.write("""{"type":"status","data":{}}""") { sent.add(it) }
        assertTrue(sent.single().startsWith("""{"sid":"$clientSid","seq":1,"""))
    }

    @Test
    fun failedResponseSendStaysUnsequenced() {
        val auth = SocketAuth(key, clientNonce)
        val response = auth.onChallenge(serverNonce, serverProof)!!
        assertFalse(auth.respondAndSequence(response) { false })
        assertFalse(auth.serverVerified)
    }

    @Test
    fun sendingSeqStartsAtOneAndIncrements() {
        val auth = sequenced()
        val sent = mutableListOf<String>()
        repeat(3) { auth.write("""{"type":"pong","data":{}}""") { sent.add(it) } }
        assertEquals(listOf(1L, 2L, 3L), sent.map { JsonParser.parseString(it).asJsonObject.get("seq").asLong })
        assertTrue(sent.all { JsonParser.parseString(it).asJsonObject.get("sid").asString == clientSid })
    }

    @Test
    fun resendKeepsIdAndTimestampWithFreshSequence() {
        val auth = sequenced()
        val stamped = MessageEnvelope.stamp("""{"type":"clipboardUpdate","data":{"text":"x"}}""", id = "a", ts = 42)
        val sent = mutableListOf<String>()
        auth.write(MessageEnvelope.stamp(stamped)) { sent.add(it) }
        auth.write("""{"type":"pong","data":{}}""") { sent.add(it) }
        auth.write(MessageEnvelope.stamp(stamped)) { sent.add(it) }
        val first = JsonParser.parseString(sent[0]).asJsonObject
        val again = JsonParser.parseString(sent[2]).asJsonObject
        assertEquals(first.get("id"), again.get("id"))
        assertEquals(42L, again.get("ts").asLong)
        assertEquals(1L, first.get("seq").asLong)
        assertEquals(3L, again.get("seq").asLong)
    }

    @Test
    fun concurrentSendersGetStrictlyIncreasingWireOrder() {
        val auth = sequenced()
        val wire = Collections.synchronizedList(mutableListOf<Long>())
        val threads = (1..8).map {
            thread {
                repeat(250) {
                    auth.write("""{"type":"pong","data":{}}""") { framed ->
                        wire.add(JsonParser.parseString(framed).asJsonObject.get("seq").asLong)
                    }
                }
            }
        }
        threads.forEach { it.join() }
        assertEquals((1L..2000L).toList(), wire.toList())
    }

    @Test
    fun sequenceHandlesEmptyAndNonObjects() {
        assertEquals("""{"sid":"s","seq":1}""", MessageEnvelope.sequence("{}", "s", 1))
        assertEquals("[1]", MessageEnvelope.sequence("[1]", "s", 1))
    }

    @Test
    fun sharedSampleMatches() {
        val built = MessageEnvelope.sequence(
            """{"v":2,"id":"3f2b8c1e-9a4d-4e7b-8c21-5d6f0a1b2c3d","ts":1767000000000,"type":"ping","data":{}}""",
            clientSid, 7
        )
        assertEquals(sample, built)
        val json = JsonParser.parseString(sample).asJsonObject
        assertEquals(clientSid, json.get("sid").asString)
        assertEquals(7L, json.get("seq").asLong)
    }
}
