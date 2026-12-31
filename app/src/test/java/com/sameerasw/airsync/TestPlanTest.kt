package com.sameerasw.airsync

import com.sameerasw.airsync.utils.TestPlan
import com.sameerasw.airsync.utils.TimingRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TestPlanTest {

    @Test
    fun defaultsAreValid() {
        val plan = TestPlan(TestPlan.Kind.NOTIFICATION)
        assertTrue(plan.valid)
        assertEquals(100, plan.count)
        assertEquals(2_000L, plan.intervalMs)
    }

    @Test
    fun rejectsOutOfRangeValues() {
        val base = TestPlan(TestPlan.Kind.NOTIFICATION)
        assertFalse(base.copy(count = 0).valid)
        assertFalse(base.copy(count = TestPlan.MAX_COUNT + 1).valid)
        assertFalse(base.copy(intervalMs = 100).valid)
        assertFalse(base.copy(jitterMs = 1_500).valid)
        assertFalse(base.copy(sizeBytes = 100).valid)
        assertFalse(base.copy(startDelayMs = -1).valid)
    }

    @Test
    fun delaysStartWithTheStartDelay() {
        val delays = TestPlan(TestPlan.Kind.CLIPBOARD, count = 4, intervalMs = 1_000, startDelayMs = 3_000).delays()
        assertEquals(listOf(3_000L, 1_000L, 1_000L, 1_000L), delays)
    }

    @Test
    fun jitterStaysWithinBounds() {
        val plan = TestPlan(TestPlan.Kind.NOTIFICATION, count = 500, intervalMs = 2_000, jitterMs = 200)
        val delays = plan.delays(Random(7)).drop(1)
        assertTrue(delays.all { it in 1_800L..2_200L })
        assertTrue(delays.toSet().size > 1)
    }

    @Test
    fun textHasTheRequestedSizeAndSequence() {
        TestPlan.SIZES.forEach { size ->
            val text = TestPlan.text(42, size)
            assertEquals(size, text.toByteArray(Charsets.UTF_8).size)
            assertTrue(text.startsWith("AirSync timing test 0042 "))
        }
    }

    @Test
    fun labelNamesTheCondition() {
        val label = TestPlan(TestPlan.Kind.CLIPBOARD, intervalMs = 3_000, sizeBytes = 256).label
        assertEquals("test-clipboard-256b-3000ms", label)
        assertEquals(label, TimingRecorder.sanitizeLabel(label))
    }

    @Test
    fun recordsSequenceNumbers() {
        val recorder = TimingRecorder("phone", 10, wallClock = { 1_000L }, monoClock = { 50L }).apply { start("r") }
        recorder.record("gen", "notification", "phone_to_mac", "", size = 64, seq = 7)
        recorder.record("t0", "notification", "phone_to_mac", "", size = 64, seq = -1)
        assertEquals(listOf("r,phone,gen,,,notification,phone_to_mac,,64,0,7,1000,50,,", "r,phone,t0,,,notification,phone_to_mac,,64,0,,1000,50,,"), recorder.drain())
    }
}
