package com.example.videobackground.core

import com.example.videobackground.settings.FillMode
import java.awt.image.BufferedImage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FrameComposerTest {
    private fun rgbImage(width: Int, height: Int, vararg pixels: Int): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        image.setRGB(0, 0, width, height, pixels, 0, width)
        return image
    }

    private fun argbImage(width: Int, height: Int, vararg pixels: Int): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, width, height, pixels, 0, width)
        return image
    }

    private fun expectedBlend(channel: Int, darken: Int, opacity: Int, backgroundChannel: Int): Int {
        val darkened = (channel * (100 - darken) + 50) / 100
        val alpha = (255 * opacity + 50) / 100
        return (darkened * alpha + backgroundChannel * (255 - alpha) + 127) / 255
    }

    @Test
    fun `one to one compose fuses darken opacity and background into opaque rgb`() {
        val source = rgbImage(2, 1, 0x402010, 0xFFFFFF)
        val destination = BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB)
        val workspace = FrameComposerWorkspace()

        workspace.compose(
            source = source,
            destination = destination,
            fillMode = FillMode.STRETCH,
            darkenPercent = 20,
            opacityPercent = 50,
            backgroundColor = 0x102030,
        )

        assertEquals(BufferedImage.TYPE_INT_RGB, destination.type)
        val first = destination.getRGB(0, 0)
        assertEquals(expectedBlend(0x40, 20, 50, 0x10), (first ushr 16) and 0xFF)
        assertEquals(expectedBlend(0x20, 20, 50, 0x20), (first ushr 8) and 0xFF)
        assertEquals(expectedBlend(0x10, 20, 50, 0x30), first and 0xFF)
        val second = destination.getRGB(1, 0)
        assertEquals(expectedBlend(0xFF, 20, 50, 0x10), (second ushr 16) and 0xFF)
        assertEquals(expectedBlend(0xFF, 20, 50, 0x20), (second ushr 8) and 0xFF)
        assertEquals(expectedBlend(0xFF, 20, 50, 0x30), second and 0xFF)
    }

    @Test
    fun `scaling produces smooth intermediate values instead of nearest neighbor blocks`() {
        val source = rgbImage(2, 1, 0x000000, 0xFFFFFF)
        val destination = BufferedImage(4, 1, BufferedImage.TYPE_INT_RGB)
        val workspace = FrameComposerWorkspace()

        workspace.compose(
            source = source,
            destination = destination,
            fillMode = FillMode.STRETCH,
            darkenPercent = 0,
            opacityPercent = 100,
            backgroundColor = 0x000000,
        )

        val values = (0 until 4).map { destination.getRGB(it, 0) and 0xFF }
        assertEquals(0, values[0])
        assertEquals(255, values[3])
        assertTrue(values[1] in 40..90, "expected smooth intermediate value, got ${values[1]}")
        assertTrue(values[2] in 170..220, "expected smooth intermediate value, got ${values[2]}")
    }

    @Test
    fun `contain letterboxes unfilled target pixels with the background color`() {
        val source = rgbImage(2, 1, 0xFF0000, 0xFF0000)
        val destination = BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB)
        val workspace = FrameComposerWorkspace()

        workspace.compose(
            source = source,
            destination = destination,
            fillMode = FillMode.CONTAIN,
            darkenPercent = 0,
            opacityPercent = 100,
            backgroundColor = 0x112233,
        )

        for (x in 0 until 4) {
            assertEquals(0x112233, destination.getRGB(x, 0) and 0xFFFFFF)
            assertEquals(0xFF0000, destination.getRGB(x, 1) and 0xFFFFFF)
            assertEquals(0xFF0000, destination.getRGB(x, 2) and 0xFFFFFF)
            assertEquals(0x112233, destination.getRGB(x, 3) and 0xFFFFFF)
        }
    }

    @Test
    fun `cover fills the whole target without background margins`() {
        val source = rgbImage(2, 1, 0xFF0000, 0x0000FF)
        val destination = BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB)
        val workspace = FrameComposerWorkspace()

        workspace.compose(
            source = source,
            destination = destination,
            fillMode = FillMode.COVER,
            darkenPercent = 0,
            opacityPercent = 100,
            backgroundColor = 0x00FF00,
        )

        for (y in 0 until 4) {
            for (x in 0 until 4) {
                val pixel = destination.getRGB(x, y) and 0xFFFFFF
                assertTrue(pixel != 0x00FF00, "cover must not leave background at $x,$y")
            }
        }
    }

    @Test
    fun `alpha source is blended over the background color`() {
        val source = argbImage(
            2, 2,
            0x00000000, 0x80FF0000.toInt(),
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(),
        )
        val destination = BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB)
        val workspace = FrameComposerWorkspace()

        workspace.compose(
            source = source,
            destination = destination,
            fillMode = FillMode.STRETCH,
            darkenPercent = 0,
            opacityPercent = 100,
            backgroundColor = 0x0000FF,
        )

        assertEquals(0x0000FF, destination.getRGB(0, 0) and 0xFFFFFF)
        val semi = destination.getRGB(1, 0)
        val expectedAlpha = (128 * 100 + 50) / 100
        assertEquals((0xFF * expectedAlpha + 0 * (255 - expectedAlpha) + 127) / 255, (semi ushr 16) and 0xFF)
        assertEquals((0x00 * expectedAlpha + 0 * (255 - expectedAlpha) + 127) / 255, (semi ushr 8) and 0xFF)
        assertEquals((0x00 * expectedAlpha + 0xFF * (255 - expectedAlpha) + 127) / 255, semi and 0xFF)
        assertEquals(0xFFFFFF, destination.getRGB(0, 1) and 0xFFFFFF)
        assertEquals(0x000000, destination.getRGB(1, 1) and 0xFFFFFF)
    }

    @Test
    fun `blur softens the full resolution composed image`() {
        val source = rgbImage(3, 1, 0x000000, 0xFFFFFF, 0x000000)
        val destination = BufferedImage(3, 1, BufferedImage.TYPE_INT_RGB)
        val workspace = FrameComposerWorkspace()

        workspace.compose(
            source = source,
            destination = destination,
            fillMode = FillMode.STRETCH,
            darkenPercent = 0,
            opacityPercent = 100,
            backgroundColor = 0x000000,
            blurRadius = 1,
        )

        for (x in 0 until 3) {
            assertEquals(0x555555, destination.getRGB(x, 0) and 0xFFFFFF)
        }
    }
}
