package com.example.videobackground.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SlowFrameDetectorTest {
    @Test
    fun `degrades after ten consecutive frames slower than twice the interval`() {
        val detector = SlowFrameDetector()
        val interval = 41_666_666L
        val slow = interval * 2 + 1

        for (i in 1..9) {
            assertFalse(detector.record(slow, interval), "frame $i must not trigger yet")
        }
        assertTrue(detector.record(slow, interval))
        assertEquals(0, detector.consecutiveCount)

        // Streak starts over after a trigger.
        for (i in 1..9) {
            assertFalse(detector.record(slow, interval))
        }
        assertTrue(detector.record(slow, interval))
    }

    @Test
    fun `fast frame resets the consecutive streak`() {
        val detector = SlowFrameDetector()
        val interval = 10_000_000L
        val slow = interval * 2 + 1

        repeat(9) { assertFalse(detector.record(slow, interval)) }
        assertFalse(detector.record(interval, interval))
        assertEquals(0, detector.consecutiveCount)

        repeat(9) { assertFalse(detector.record(slow, interval)) }
        assertFalse(detector.record(interval * 2, interval)) // exactly 2x is not slower than 2x
        assertEquals(0, detector.consecutiveCount)
    }

    @Test
    fun `reset clears the streak`() {
        val detector = SlowFrameDetector()
        val interval = 10_000_000L
        val slow = interval * 3
        repeat(9) { detector.record(slow, interval) }
        detector.reset()
        assertEquals(0, detector.consecutiveCount)
        for (i in 1..9) {
            assertFalse(detector.record(slow, interval))
        }
        assertTrue(detector.record(slow, interval))
    }
}
