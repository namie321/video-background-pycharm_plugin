package com.example.videobackground.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FpsLimiterTest {
    @Test
    fun `draws are gated by frame interval`() {
        val limiter = FpsLimiter(fpsLimit = 10) // 100 ms interval
        val interval = limiter.intervalNanos
        assertEquals(100_000_000L, interval)

        assertTrue(limiter.shouldDraw(0L))
        assertFalse(limiter.shouldDraw(interval - 1))
        assertFalse(limiter.shouldDraw(interval / 2))
        assertTrue(limiter.shouldDraw(interval))
        assertFalse(limiter.shouldDraw(interval + interval - 1))
        assertTrue(limiter.shouldDraw(interval * 2))
    }

    @Test
    fun `default 24 fps interval and limits`() {
        val limiter = FpsLimiter()
        assertEquals(24, FpsLimiter.DEFAULT_FPS_LIMIT)
        assertEquals(41_666_666L, limiter.intervalNanos)

        val oneFps = FpsLimiter(fpsLimit = 1)
        assertEquals(1_000_000_000L, oneFps.intervalNanos)
        assertTrue(oneFps.shouldDraw(0L))
        assertFalse(oneFps.shouldDraw(999_999_999L))
        assertTrue(oneFps.shouldDraw(1_000_000_000L))

        val maxFps = FpsLimiter(fpsLimit = 120)
        assertEquals(8_333_333L, maxFps.intervalNanos)
        assertEquals(8_333_333L, FpsLimiter(fpsLimit = 1000).intervalNanos)
        assertEquals(1_000_000_000L, FpsLimiter(fpsLimit = -5).intervalNanos)
    }

    @Test
    fun `reset and update allow immediate next draw`() {
        val limiter = FpsLimiter(fpsLimit = 24)
        assertTrue(limiter.shouldDraw(1_000L))
        assertFalse(limiter.shouldDraw(1_000L + 10_000L))
        limiter.reset()
        assertTrue(limiter.shouldDraw(1_000L + 10_000L))

        limiter.updateFpsLimit(1)
        assertEquals(1_000_000_000L, limiter.intervalNanos)
        assertTrue(limiter.shouldDraw(2_000_000_000L))
        assertFalse(limiter.shouldDraw(2_100_000_000L))
        assertTrue(limiter.shouldDraw(3_000_000_000L))
    }

    @Test
    fun `backwards clock resets the gate`() {
        val limiter = FpsLimiter(fpsLimit = 24)
        assertTrue(limiter.shouldDraw(1_000_000_000L))
        assertTrue(limiter.shouldDraw(500_000L))
        assertFalse(limiter.shouldDraw(1_000_000L))
    }
}
