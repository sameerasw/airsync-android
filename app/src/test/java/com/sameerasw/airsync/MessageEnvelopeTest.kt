package com.sameerasw.airsync

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.sameerasw.airsync.utils.MessageEnvelope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class MessageEnvelopeTest {

    private val sample =
        """{"v":2,"id":"3f2b8c1e-9a4d-4e7b-8c21-5d6f0a1b2c3d","ts":1767000000000,"type":"clipboardUpdate","data":{"text":"say \"hi\" ආයුබෝවන් 🎉"},"extra":{"nested":[1,2]}}"""

    private fun parse(json: String): JsonObject = JsonParser.parseString(json).asJsonObject

    @Test
    fun addsVersionIdAndTimestamp() {
        val before = System.currentTimeMillis()
        val json = parse(MessageEnvelope.stamp("""{"type":"ping","data":{}}"""))
        val after = System.currentTimeMillis()

        assertEquals(2, json.get("v").asInt)
        assertEquals(json.get("id").asString, UUID.fromString(json.get("id").asString).toString())
        assertTrue(json.get("ts").asLong in before..after)
    }

    @Test
    fun keepsTypeAndDataUnchanged() {
        val original = """{"type":"clipboardUpdate","data":{"text":"say \"hi\" \\ ආයුබෝවන් 🎉\n"}}"""
        val stamped = MessageEnvelope.stamp(original, id = "x", ts = 1L)

        assertEquals("""{"v":2,"id":"x","ts":1,"type":"clipboardUpdate","data":{"text":"say \"hi\" \\ ආයුබෝවන් 🎉\n"}}""", stamped)
        assertEquals(parse(original).get("data"), parse(stamped).get("data"))
        assertEquals("clipboardUpdate", parse(stamped).get("type").asString)
    }

    @Test
    fun idsAreUnique() {
        val ids = (1..500).map { parse(MessageEnvelope.stamp("""{"type":"ping","data":{}}""")).get("id").asString }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun stampsEmptyObject() {
        assertEquals("""{"v":2,"id":"x","ts":1}""", MessageEnvelope.stamp("{}", id = "x", ts = 1L))
        assertEquals("""{"v":2,"id":"x","ts":1 } """, MessageEnvelope.stamp(" { } ", id = "x", ts = 1L))
    }

    @Test
    fun leavesNonObjectsAlone() {
        listOf("", "   ", "[1,2]", "\"text\"", "null", "{", "}", "{\"type\":\"ping\"").forEach {
            assertEquals(it, MessageEnvelope.stamp(it, id = "x", ts = 1L))
        }
    }

    @Test
    fun sharedSampleParses() {
        val json = parse(sample)
        assertEquals(2, json.get("v").asInt)
        assertEquals("3f2b8c1e-9a4d-4e7b-8c21-5d6f0a1b2c3d", json.get("id").asString)
        assertEquals(1767000000000L, json.get("ts").asLong)
        assertEquals("clipboardUpdate", json.get("type").asString)
        assertEquals("say \"hi\" ආයුබෝවන් 🎉", json.getAsJsonObject("data").get("text").asString)
    }
}
