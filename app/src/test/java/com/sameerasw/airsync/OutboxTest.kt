package com.sameerasw.airsync

import com.google.gson.JsonParser
import com.sameerasw.airsync.utils.MessageEnvelope
import com.sameerasw.airsync.utils.Outbox
import com.sameerasw.airsync.utils.Outbox.Kind
import com.sameerasw.airsync.utils.RecentIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxTest {

    private val ackSample = """{"type":"ack","data":{"id":"3f2b8c1e-9a4d-4e7b-8c21-5d6f0a1b2c3d"}}"""

    private fun bound() = Outbox().also { it.bind("key-a") }

    private fun item(
        id: String,
        kind: Kind = Kind.NOTIFICATION,
        at: Long = 0,
        key: String? = id,
        payload: String = "{}",
        written: Boolean = false,
        transient: Boolean = false,
        sensitive: Boolean = false
    ) = Outbox.Item(id, kind, payload, at, key, transient, sensitive, written)

    private fun ids(outbox: Outbox, now: Long = 0) = outbox.pending(now).map { it.id }

    @Test
    fun ackRemovesItem() {
        val outbox = bound()
        outbox.add(item("a"), 0)
        outbox.add(item("b"), 0)
        assertTrue(outbox.ack("a"))
        assertEquals(listOf("b"), ids(outbox))
    }

    @Test
    fun ackOfUnknownIdIsHarmless() {
        val outbox = bound()
        outbox.add(item("a"), 0)
        assertFalse(outbox.ack("zzz"))
        assertEquals(listOf("a"), ids(outbox))
    }

    @Test
    fun resendKeepsIdTimestampAndOrder() {
        val outbox = bound()
        val first = MessageEnvelope.stamp("""{"type":"notification","data":{"id":"n1"}}""", id = "a", ts = 10)
        val second = MessageEnvelope.stamp("""{"type":"clipboardUpdate","data":{"text":"x"}}""", id = "b", ts = 20)
        outbox.add(item("a", payload = first, at = 10, key = "n1"), 10)
        outbox.add(item("b", kind = Kind.CLIPBOARD, payload = second, at = 20), 20)
        outbox.markWritten("a")

        val pending = outbox.pending(30)
        assertEquals(listOf("a", "b"), pending.map { it.id })
        assertEquals(first, pending[0].payload)
        assertTrue(pending[0].written)
        assertEquals(first, MessageEnvelope.stamp(pending[0].payload))
    }

    @Test
    fun envelopeIsNotStampedTwice() {
        val once = MessageEnvelope.stamp("""{"type":"ping","data":{}}""", id = "a", ts = 1)
        assertEquals(once, MessageEnvelope.stamp(once, id = "b", ts = 2))
        assertEquals(once, MessageEnvelope.stamp(" $once", id = "b", ts = 2).trim())
    }

    @Test
    fun duplicateIdIsSeenOnce() {
        val recent = RecentIds(capacity = 3)
        assertTrue(recent.firstSighting("a"))
        assertFalse(recent.firstSighting("a"))
        recent.firstSighting("b")
        recent.firstSighting("c")
        recent.firstSighting("d")
        assertTrue(recent.firstSighting("a"))
    }

    @Test
    fun newerNotificationReplacesOlder() {
        val outbox = bound()
        outbox.add(item("a", key = "n1"), 0)
        outbox.add(item("b", key = "n2"), 0)
        outbox.add(item("c", key = "n1"), 1)
        assertEquals(listOf("b", "c"), ids(outbox))
    }

    @Test
    fun dismissalRemovesQueuedNotification() {
        val outbox = bound()
        outbox.add(item("a", key = "n1"), 0)
        assertFalse(outbox.add(item("d", kind = Kind.DISMISSAL, key = "n1"), 0))
        assertEquals(emptyList<String>(), ids(outbox))

        outbox.add(item("b", key = "n2", written = true), 0)
        assertTrue(outbox.add(item("e", kind = Kind.DISMISSAL, key = "n2"), 0))
        assertEquals(listOf("e"), ids(outbox))
    }

    @Test
    fun transientNotificationsAreNotQueued() {
        val outbox = bound()
        assertFalse(outbox.add(item("a", transient = true), 0))
        assertEquals(emptyList<String>(), ids(outbox))
    }

    @Test
    fun clipboardKeepsLatestOnly() {
        val outbox = bound()
        outbox.add(item("a", kind = Kind.CLIPBOARD), 0)
        outbox.add(item("b", kind = Kind.CLIPBOARD, at = 1), 1)
        assertEquals(listOf("b"), ids(outbox, 1))
    }

    @Test
    fun clipboardDroppedWhenNewerArrivesFromMac() {
        val outbox = bound()
        outbox.add(item("a", kind = Kind.CLIPBOARD, at = 5), 5)
        outbox.noteIncomingClipboard(10)
        assertEquals(emptyList<String>(), ids(outbox, 10))
        assertFalse(outbox.add(item("b", kind = Kind.CLIPBOARD, at = 9), 11))
        assertTrue(outbox.add(item("c", kind = Kind.CLIPBOARD, at = 12), 12))
    }

    @Test
    fun sensitiveClipboardIsNeverQueued() {
        val outbox = bound()
        assertFalse(outbox.add(item("a", kind = Kind.CLIPBOARD, sensitive = true), 0))
        assertFalse(outbox.add(item("b", kind = Kind.CLIPBOARD, sensitive = true, written = true), 0))
        assertEquals(emptyList<String>(), ids(outbox))
    }

    @Test
    fun itemsExpire() {
        val outbox = bound()
        outbox.add(item("n"), 0)
        outbox.add(item("c", kind = Kind.CLIPBOARD), 0)
        assertEquals(listOf("n"), ids(outbox, Outbox.SHORT_TTL_MS))
        assertEquals(listOf("n"), ids(outbox, Outbox.TTL_MS - 1))
        assertEquals(emptyList<String>(), ids(outbox, Outbox.TTL_MS))
    }

    @Test
    fun countLimitDropsOldest() {
        val outbox = Outbox(maxItems = 3).also { it.bind("k") }
        (1..5).forEach { outbox.add(item("$it"), 0) }
        assertEquals(listOf("3", "4", "5"), ids(outbox))
    }

    @Test
    fun sizeLimitDropsOldest() {
        val outbox = Outbox(maxBytes = 100).also { it.bind("k") }
        outbox.add(item("a", payload = "x".repeat(30)), 0)
        outbox.add(item("b", payload = "x".repeat(30)), 0)
        assertEquals(listOf("b"), ids(outbox))
        outbox.add(item("c", payload = "x".repeat(60)), 0)
        assertEquals(emptyList<String>(), ids(outbox))
    }

    @Test
    fun differentKeyClears() {
        val outbox = bound()
        outbox.add(item("a"), 0)
        outbox.bind("key-a")
        assertEquals(listOf("a"), ids(outbox))
        outbox.bind("key-b")
        assertEquals(emptyList<String>(), ids(outbox))
    }

    @Test
    fun manualDisconnectClearsAndStopsQueueing() {
        val outbox = bound()
        outbox.add(item("a"), 0)
        outbox.clear()
        assertEquals(emptyList<String>(), ids(outbox))
        assertFalse(outbox.add(item("b"), 0))
        assertNull(outbox.owner)
    }

    @Test
    fun unpairedNeverQueues() {
        assertFalse(Outbox().add(item("a"), 0))
    }

    @Test
    fun oldPeerItemIsDoneOnceWritten() {
        val outbox = bound()
        outbox.add(item("a"), 0)
        outbox.pending(0).forEach { outbox.remove(it.id) }
        assertEquals(emptyList<String>(), ids(outbox))
    }

    @Test
    fun actionsAreNotQueuedOffline() {
        val outbox = bound()
        assertFalse(outbox.add(item("a", kind = Kind.ACTION), 0))
        assertTrue(outbox.add(item("b", kind = Kind.ACTION, written = true), 0))
        assertEquals(emptyList<String>(), ids(outbox, Outbox.SHORT_TTL_MS))
    }

    @Test
    fun readsTypeAndValidatesIds() {
        assertEquals("notification", Outbox.typeOf("""{"type":"notification","data":{}}"""))
        assertEquals("clipboardUpdate", Outbox.typeOf(""" { "type" : "clipboardUpdate","data":{}}"""))
        assertNull(Outbox.typeOf("""{"data":{},"type":"notification"}"""))
        assertTrue(Outbox.isValidId("3f2b8c1e-9a4d-4e7b-8c21-5d6f0a1b2c3d"))
        assertFalse(Outbox.isValidId("a\"b"))
        assertFalse(Outbox.isValidId(""))
        assertFalse(Outbox.isValidId(null))
    }

    @Test
    fun ackJsonMatchesSharedSample() {
        assertEquals(ackSample, Outbox.ackJson("3f2b8c1e-9a4d-4e7b-8c21-5d6f0a1b2c3d"))
        val json = JsonParser.parseString(ackSample).asJsonObject
        assertEquals("ack", json.get("type").asString)
        assertEquals("3f2b8c1e-9a4d-4e7b-8c21-5d6f0a1b2c3d", json.getAsJsonObject("data").get("id").asString)
    }
}
