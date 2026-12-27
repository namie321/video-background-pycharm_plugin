package com.example.videobackground.core

import com.example.videobackground.settings.FillMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FillGeometryTest {
    private val delta = 1e-6

    @Test
    fun `cover fills target and crops overflow`() {
        // 640x360 (16:9) into 1000x1000 (1:1)
        val geo = FillGeometry.compute(640, 360, 1000, 1000, FillMode.COVER)
        val scale = 1000.0 / 360.0
        assertEquals(scale, geo.scaleX, delta)
        assertEquals(scale, geo.scaleY, delta)
        assertEquals(640.0 * scale, geo.drawWidth, delta)
        assertEquals(1000.0, geo.drawHeight, delta)
        assertEquals((1000.0 - 640.0 * scale) / 2.0, geo.offsetX, delta)
        assertEquals(0.0, geo.offsetY, delta)
        assertTrue(geo.offsetX < 0.0)
        assertTrue(geo.drawWidth >= 1000.0)
        assertTrue(geo.drawHeight >= 1000.0)
    }

    @Test
    fun `contain fits target without cropping and centers letterbox`() {
        val geo = FillGeometry.compute(640, 360, 1000, 1000, FillMode.CONTAIN)
        val scale = 1000.0 / 640.0
        assertEquals(scale, geo.scaleX, delta)
        assertEquals(scale, geo.scaleY, delta)
        assertEquals(1000.0, geo.drawWidth, delta)
        assertEquals(360.0 * scale, geo.drawHeight, delta)
        assertEquals(0.0, geo.offsetX, delta)
        assertEquals((1000.0 - 360.0 * scale) / 2.0, geo.offsetY, delta)
        assertTrue(geo.offsetX >= 0.0 && geo.offsetY >= 0.0)
        assertTrue(geo.drawWidth <= 1000.0 && geo.drawHeight <= 1000.0)
    }

    @Test
    fun `stretch fills target independently on both axes`() {
        val geo = FillGeometry.compute(640, 360, 1000, 1000, FillMode.STRETCH)
        assertEquals(1000.0 / 640.0, geo.scaleX, delta)
        assertEquals(1000.0 / 360.0, geo.scaleY, delta)
        assertEquals(1000.0, geo.drawWidth, delta)
        assertEquals(1000.0, geo.drawHeight, delta)
        assertEquals(0.0, geo.offsetX, delta)
        assertEquals(0.0, geo.offsetY, delta)
    }

    @Test
    fun `same aspect ratio produces no offsets for cover and contain`() {
        for (mode in listOf(FillMode.COVER, FillMode.CONTAIN)) {
            val geo = FillGeometry.compute(1920, 1080, 1280, 720, mode)
            assertEquals(1280.0, geo.drawWidth, delta)
            assertEquals(720.0, geo.drawHeight, delta)
            assertEquals(0.0, geo.offsetX, delta)
            assertEquals(0.0, geo.offsetY, delta)
        }
    }

    @Test
    fun `fit within limits resolution without upscaling`() {
        assertEquals(PixelSize(1280, 720), FillGeometry.fitWithin(1920, 1080, 1280, 720))
        assertEquals(PixelSize(405, 720), FillGeometry.fitWithin(1080, 1920, 1280, 720))
        assertEquals(PixelSize(640, 360), FillGeometry.fitWithin(640, 360, 1280, 720))
        assertEquals(PixelSize(3840, 2160), FillGeometry.fitWithin(3840, 2160, null, null))
        assertEquals(PixelSize(1920, 1080), FillGeometry.fitWithin(3840, 2160, null, 1080))
    }
}
