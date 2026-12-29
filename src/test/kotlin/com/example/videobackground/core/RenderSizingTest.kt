package com.example.videobackground.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class RenderSizingTest {
    @Test
    fun `large windows are rendered at a bounded internal resolution`() {
        assertEquals(PixelSize(960, 540), RenderSizing.internalSize(1920, 1080, 1.0))
        assertEquals(PixelSize(960, 540), RenderSizing.internalSize(2560, 1440, 1.0))
        assertEquals(PixelSize(960, 540), RenderSizing.internalSize(3840, 2160, 1.0))
        assertEquals(PixelSize(960, 540), RenderSizing.internalSize(1280, 720, 1.0))
    }

    @Test
    fun `small windows are never upscaled`() {
        assertEquals(PixelSize(800, 600), RenderSizing.internalSize(800, 600, 1.0))
        assertEquals(PixelSize(640, 360), RenderSizing.internalSize(640, 360, 1.0))
        assertEquals(PixelSize(320, 200), RenderSizing.internalSize(320, 200, 1.0))
    }

    @Test
    fun `quality scale shrinks the internal image while preserving aspect ratio`() {
        val full = RenderSizing.internalSize(1920, 1080, 1.0)
        val half = RenderSizing.internalSize(1920, 1080, 0.5)
        assertEquals(PixelSize(480, 270), half)
        assertTrue(half.width * half.height < full.width * full.height)

        val ultrawide = RenderSizing.internalSize(3440, 1440, 1.0)
        assertTrue(ultrawide.width * ultrawide.height <= RenderSizing.MAX_INTERNAL_PIXELS + 4000)
        val expectedAspect = 3440.0 / 1440.0
        val actualAspect = ultrawide.width.toDouble() / ultrawide.height.toDouble()
        assertTrue(abs(expectedAspect - actualAspect) < 0.02)
    }

    @Test
    fun `blur radius scales with internal resolution and keeps a minimum of one`() {
        assertEquals(0, RenderSizing.effectiveBlurRadius(0, 0.5))
        assertEquals(2, RenderSizing.effectiveBlurRadius(2, 1.0))
        assertEquals(1, RenderSizing.effectiveBlurRadius(2, 0.5))
        assertEquals(1, RenderSizing.effectiveBlurRadius(2, 0.25))
        assertEquals(10, RenderSizing.effectiveBlurRadius(20, 0.5))
        assertEquals(0.5, RenderSizing.internalScale(960, 1920), 0.0001)
        assertEquals(1.0, RenderSizing.internalScale(0, 1920), 0.0001)
    }
}
