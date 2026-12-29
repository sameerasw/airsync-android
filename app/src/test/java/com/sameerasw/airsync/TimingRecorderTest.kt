package com.sameerasw.airsync

import com.sameerasw.airsync.data.ble.BleConstants
import com.sameerasw.airsync.data.ble.BleNotificationPayload
import com.sameerasw.airsync.utils.TimingRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimingRecorderTest {

    private val envelope = "3f2b8c1e-9a4d-4e7b-8c21-5d6f0a1b2c3d"

    private fun recorder(max: Int = 100) = TimingRecorder("phone", max, wallClock = { 1_000L }, monoClock = { 50L })

    @Test
    fun offRecordsNothing() {
        val recorder = recorder()
        recorder.record("t0", "notification", "phone_to_mac", "wifi", envelopeId = envelope)
        assertTrue(recorder.drain().isEmpty())
    }

    @Test
    fun writesOneRowPerEvent() {
        val recorder = recorder().apply { start("bench 1") }
        recorder.record("t1", "notification", "phone_to_mac", "wifi", envelopeId = envelope, size = 120, resend = 1)
        assertEquals(
            listOf("bench_1,phone,t1,$envelope,,notification,phone_to_mac,wifi,120,1,,1000,50,,"),
            recorder.drain()
        )
        assertEquals(15, TimingRecorder.HEADER.split(",").size)
    }

    @Test
    fun recordsClockSamplesAndBleKeys() {
        val recorder = recorder().apply { start("r") }
        recorder.record("clock", "ping", "mac_to_phone", "wifi", offsetMs = -12.5, rttMs = 3.25)
        recorder.record("t2", "clipboard", "mac_to_phone", "ble", bleKey = "0a1b2c3d:42")
        val rows = recorder.drain()
        assertTrue(rows[0].endsWith(",-12.500,3.250"))
        assertTrue(rows[1].contains(",0a1b2c3d:42,"))
    }

    @Test
    fun neverWritesFreeText() {
        val marker = "SECRET-MARKER ආයුබෝවන් 🎉 Mom +94771234567 com.whatsapp 192.168.1.5"
        val recorder = recorder().apply { start("run-1") }
        recorder.record(marker, marker, marker, marker, envelopeId = marker, bleKey = marker)
        recorder.record("t0", "notification", "phone_to_mac", "wifi", envelopeId = "a\"b,c")
        val output = recorder.drain().joinToString("\n")
        listOf("SECRET", "MARKER", "ආයුබෝවන්", "🎉", "Mom", "+94771234567", "whatsapp", "192.168.1.5", "\"").forEach {
            assertFalse(it, output.contains(it))
        }
    }

    @Test
    fun escapesCsvFields() {
        assertEquals("plain", TimingRecorder.escape("plain"))
        assertEquals("\"a,b\"", TimingRecorder.escape("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", TimingRecorder.escape("say \"hi\""))
        assertEquals("\"line\nbreak\"", TimingRecorder.escape("line\nbreak"))
    }

    @Test
    fun labelsAreSanitised() {
        assertEquals("run_1_x", TimingRecorder.sanitizeLabel("run 1/x"))
        assertEquals("run", TimingRecorder.sanitizeLabel(""))
        assertEquals(64, TimingRecorder.sanitizeLabel("a".repeat(100)).length)
    }

    @Test
    fun boundedRowCount() {
        val recorder = recorder(max = 3).apply { start("r") }
        repeat(5) { recorder.record("t1", "notification", "phone_to_mac", "wifi", envelopeId = envelope) }
        assertEquals(3, recorder.drain().size)
        assertEquals(2, recorder.dropped)
        recorder.record("t1", "notification", "phone_to_mac", "wifi", envelopeId = envelope)
        assertTrue(recorder.drain().isEmpty())
    }

    @Test
    fun stopEndsRecording() {
        val recorder = recorder().apply { start("r") }
        recorder.stop()
        recorder.record("t1", "notification", "phone_to_mac", "wifi")
        assertTrue(recorder.drain().isEmpty())
        assertFalse(recorder.enabled)
    }

    @Test
    fun sealedNotificationKeepsIdAndShortensText() {
        val id = "com.example|123|456"
        val payload = BleNotificationPayload.sealed("com.example", "Example", "Title", "ආ".repeat(400), id)
        val parts = payload.split(BleConstants.DELIMITER)
        assertEquals(5, parts.size)
        assertEquals(id, parts[4])
        assertTrue(payload.toByteArray().size <= BleNotificationPayload.MAX_SEALED_BYTES)
    }

    @Test
    fun sealedNotificationStripsDelimiters() {
        val d = BleConstants.DELIMITER
        val payload = BleNotificationPayload.sealed("p${d}x", "a", "t${d}t", "b${d}b", "i${d}d")
        assertEquals(listOf("p x", "a", "t t", "b b", "i d"), payload.split(d))
    }

    @Test
    fun plainNotificationUnchanged() {
        val d = BleConstants.DELIMITER
        assertEquals("p${d}a${d}t${d}b", BleNotificationPayload.plain("p", "a", "t", "b"))
    }

    @Test
    fun longTitleIsCutBeforeId() {
        val payload = BleNotificationPayload.sealed("p", "a", "T".repeat(1000), "body", "id-1")
        val parts = payload.split(BleConstants.DELIMITER)
        assertEquals("id-1", parts[4])
        assertEquals("", parts[3])
        assertTrue(payload.toByteArray().size <= BleNotificationPayload.MAX_SEALED_BYTES)
    }
}
