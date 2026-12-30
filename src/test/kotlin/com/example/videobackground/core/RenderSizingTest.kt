package com.example.videobackground.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RenderSizingTest {
    @Test
    fun `frames are rendered at the exact full target size`() {
        assertEquals(PixelSize(1920, 1080), RenderSizing.outputSize(1920, 1080))
        assertEquals(PixelSize(2560, 1400), RenderSizing.outputSize(2560, 1400))
        assertEquals(PixelSize(2560, 1440), RenderSizing.outputSize(2560, 1440))
        assertEquals(PixelSize(3840, 2160), RenderSizing.outputSize(3840, 2160))
        assertEquals(PixelSize(800, 600), RenderSizing.outputSize(800, 600))
    }

    @Test
    fun `output size never drops below the requested resolution`() {
        for ((width, height) in listOf(1280 to 720, 1920 to 1080, 2560 to 1440, 3440 to 1440)) {
            val size = RenderSizing.outputSize(width, height)
            assertEquals(width, size.width)
            assertEquals(height, size.height)
        }
    }
}
