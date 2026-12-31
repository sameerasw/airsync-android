package com.sameerasw.airsync

import com.sameerasw.airsync.data.ble.BleAuthPolicy
import com.sameerasw.airsync.data.ble.BleCipher
import com.sameerasw.airsync.data.ble.BleConstants
import com.sameerasw.airsync.data.ble.BleFrameReassembler
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.Collections
import java.util.UUID
import kotlin.concurrent.thread

class BleCipherTest {

    private fun b64(s: String) = Base64.getDecoder().decode(s)
    private fun enc(b: ByteArray) = Base64.getEncoder().encodeToString(b)

    private val key = ByteArray(32) { it.toByte() }
    private val macNonce = b64("ICEiIyQlJicoKSorLC0uLw==")
    private val phoneNonce = b64("QEFCQ0RFRkdISUpLTE1OTw==")
    private val battery = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    private val text = "Hello ආයුබෝවන්"
    private val vectorFrame = "AQAAAAAAAAABTecqcqzKln0K85863cDRz9BbElSmCbWLRYKxxvgVpSWvYbMpJkStr8GgUHGLGw=="

    private fun phone() = BleCipher(key, macNonce, phoneNonce, isPhone = true)
    private fun mac() = BleCipher(key, macNonce, phoneNonce, isPhone = false)

    @Test
    fun matchesVector() {
        val root = BleCipher.hmac(key, "airsync/v2/ble".toByteArray())
        assertEquals("2NChVXLmZ8XGxgugr7Q8uxFHMMCrhrINLSbQxjBPF1A=", enc(root))
        val phoneKey = BleCipher.hmac(root, "airsync/v2/ble/phone".toByteArray() + macNonce + phoneNonce)
        val macKey = BleCipher.hmac(root, "airsync/v2/ble/mac".toByteArray() + macNonce + phoneNonce)
        assertEquals("AEOIvjmJTOhe++jQqfyv6mLh32UjAeq3ebEqlRAV8MU=", enc(phoneKey))
        assertEquals("KCwh4HSfVmSB/lErQfLX6bCaNmBrQsUTM+t+3+uW8f0=", enc(macKey))
        assertEquals(vectorFrame, enc(phone().seal(text.toByteArray(), battery)))
        assertArrayEquals(text.toByteArray(), mac().open(b64(vectorFrame), battery))
    }

    @Test
    fun wrongKeyFails() {
        val other = BleCipher(ByteArray(32) { 9 }, macNonce, phoneNonce, isPhone = false)
        assertNull(other.open(b64(vectorFrame), battery))
    }

    @Test
    fun wrongCharacteristicFails() {
        assertNull(mac().open(b64(vectorFrame), BleConstants.CHAR_CLIPBOARD_DATA_NOTIFY))
    }

    @Test
    fun wrongDirectionFails() {
        assertNull(phone().open(b64(vectorFrame), battery))
    }

    @Test
    fun tamperingAnyPartFails() {
        val frame = b64(vectorFrame)
        listOf(0, 1, 8, 9, frame.size - 17, frame.size - 1).forEach { i ->
            val copy = frame.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull("byte $i", mac().open(copy, battery))
        }
    }

    @Test
    fun replayIsDropped() {
        val receiver = mac()
        assertTrue(receiver.open(b64(vectorFrame), battery) != null)
        assertNull(receiver.open(b64(vectorFrame), battery))
    }

    @Test
    fun outOfOrderAcrossCharacteristicsIsAccepted() {
        val sender = phone()
        val first = sender.seal("a".toByteArray(), BleConstants.CHAR_NOTIFICATION_DATA)
        val second = sender.seal("b".toByteArray(), BleConstants.CHAR_MEDIA_STATE)
        val receiver = mac()
        assertArrayEquals("b".toByteArray(), receiver.open(second, BleConstants.CHAR_MEDIA_STATE))
        assertArrayEquals("a".toByteArray(), receiver.open(first, BleConstants.CHAR_NOTIFICATION_DATA))
    }

    @Test
    fun orderIsEnforcedPerCharacteristic() {
        val sender = phone()
        val first = sender.seal("a".toByteArray(), battery)
        val second = sender.seal("b".toByteArray(), battery)
        val receiver = mac()
        assertArrayEquals("b".toByteArray(), receiver.open(second, battery))
        assertNull(receiver.open(first, battery))
    }

    @Test
    fun failedFrameDoesNotAdvanceState() {
        val sender = phone()
        val good = sender.seal("a".toByteArray(), battery)
        val receiver = mac()
        val forged = good.copyOf().also { it[2] = 0x7F }
        assertNull(receiver.open(forged, battery))
        assertArrayEquals("a".toByteArray(), receiver.open(good, battery))
    }

    @Test
    fun newSessionChangesKeys() {
        val next = BleCipher(key, b64("AAECAwQFBgcICQoLDA0ODw=="), phoneNonce, isPhone = true)
        assertNotEquals(vectorFrame, enc(next.seal(text.toByteArray(), battery)))
        assertNull(mac().open(next.seal(text.toByteArray(), battery), battery))
    }

    @Test
    fun counterNeverRepeatsUnderConcurrentSends() {
        val sender = phone()
        val seqs = Collections.synchronizedList(mutableListOf<Long>())
        (1..8).map {
            thread { repeat(250) { seqs.add(java.nio.ByteBuffer.wrap(sender.seal(byteArrayOf(1), battery), 1, 8).long) } }
        }.forEach { it.join() }
        assertEquals((1L..2000L).toSet(), seqs.toSet())
        assertEquals(2000, seqs.size)
    }

    @Test
    fun shortAndUnknownFramesAreDropped() {
        val receiver = mac()
        assertNull(receiver.open(ByteArray(0), battery))
        assertNull(receiver.open(ByteArray(BleCipher.OVERHEAD - 1), battery))
        assertNull(receiver.open(b64(vectorFrame).copyOf().also { it[0] = 0x02 }, battery))
    }

    @Test
    fun emptyPayloadRoundTrips() {
        val frame = phone().seal(ByteArray(0), battery)
        assertEquals(BleCipher.OVERHEAD, frame.size)
        assertArrayEquals(ByteArray(0), mac().open(frame, battery))
    }

    @Test
    fun longTextSurvivesChunkingAtSmallAndLargeMtu() {
        val long = "ආයුබෝවන් 🎉👋🏽 ".repeat(200)
        for (mtu in listOf(23 - 3, 512 - 3)) {
            val sender = phone()
            val receiver = mac()
            val chunks = BleFrameReassembler.split(sender.seal(long.toByteArray(), BleConstants.CHAR_CLIPBOARD_DATA_NOTIFY), mtu)
            assertTrue(chunks.all { it.size <= mtu })
            val reassembler = BleFrameReassembler()
            val frame = chunks.map { reassembler.add(it) }.last()!!
            assertEquals(long, String(receiver.open(frame, BleConstants.CHAR_CLIPBOARD_DATA_NOTIFY)!!))
        }
    }

    @Test
    fun lostChunkDropsOnlyThatMessage() {
        val sender = phone()
        val receiver = mac()
        val uuid = BleConstants.CHAR_NOTIFICATION_DATA
        val reassembler = BleFrameReassembler()
        val first = BleFrameReassembler.split(sender.seal("x".repeat(100).toByteArray(), uuid), 20)
        val second = BleFrameReassembler.split(sender.seal("y".repeat(100).toByteArray(), uuid), 20)
        first.filterIndexed { i, _ -> i != 2 }.forEach { assertNull(reassembler.add(it)) }
        val frame = second.map { reassembler.add(it) }.last()!!
        assertEquals("y".repeat(100), String(receiver.open(frame, uuid)!!))
    }

    @Test
    fun malformedChunksAreIgnored() {
        val reassembler = BleFrameReassembler()
        assertNull(reassembler.add(byteArrayOf(0, 0)))
        assertNull(reassembler.add(byteArrayOf(0, 0, 0, 0, 1)))
        assertNull(reassembler.add(byteArrayOf(0, 5, 0, 2, 1)))
    }

    @Test
    fun truncatesOnUtf8Boundary() {
        val cut = BleCipher.truncateUtf8("aආb", 3)
        assertEquals("a", cut)
        assertEquals("aආ", BleCipher.truncateUtf8("aආb", 4))
        assertEquals("ok", BleCipher.truncateUtf8("ok", 10))
        assertTrue(BleCipher.truncateUtf8("🎉".repeat(300), 475).toByteArray().size <= 475)
    }

    @Test
    fun encryptedPairingRefusesPlainHello() {
        val fp = BleCipher.fingerprint(key)
        assertTrue(BleAuthPolicy.acceptsHello(BleAuthPolicy.PLAIN_VERSION, null, fp))
        assertTrue(BleAuthPolicy.acceptsHello(BleAuthPolicy.ENCRYPTED_VERSION, null, fp))
        assertFalse(BleAuthPolicy.acceptsHello(BleAuthPolicy.PLAIN_VERSION, fp, fp))
        assertTrue(BleAuthPolicy.acceptsHello(BleAuthPolicy.PLAIN_VERSION, fp, BleCipher.fingerprint(ByteArray(32))))
    }

    @Test
    fun versionIsBoundIntoProofs() {
        val token = "token"
        val plain = BleAuthPolicy.proof('C', BleAuthPolicy.PLAIN_VERSION, token, macNonce, phoneNonce)
        val encrypted = BleAuthPolicy.proof('C', BleAuthPolicy.ENCRYPTED_VERSION, token, macNonce, phoneNonce)
        assertFalse(plain.contentEquals(encrypted))
        assertEquals(BleConstants.AUTH_PROOF_BYTES, encrypted.size)
        assertEquals(BleAuthPolicy.PLAIN_VERSION, BleAuthPolicy.versionFor(BleConstants.AUTH_HELLO))
        assertEquals(BleAuthPolicy.ENCRYPTED_VERSION, BleAuthPolicy.versionFor(BleConstants.AUTH_HELLO_ENCRYPTED))
        assertNull(BleAuthPolicy.versionFor(0x09))
    }

    @Test
    fun oldPeerProofIsUnchanged() {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec("token".toByteArray(), "HmacSHA256"))
        mac.update('C'.code.toByte())
        mac.update(macNonce)
        mac.update(phoneNonce)
        val legacy = mac.doFinal().copyOf(16)
        assertArrayEquals(legacy, BleAuthPolicy.proof('C', BleAuthPolicy.PLAIN_VERSION, "token", macNonce, phoneNonce))
    }

    @Test
    fun sharedProofSample() {
        assertEquals(
            "HbN43ooiAxamdhgpUinnuQ==",
            enc(BleAuthPolicy.proof('C', BleAuthPolicy.ENCRYPTED_VERSION, "token", macNonce, phoneNonce))
        )
    }
}
