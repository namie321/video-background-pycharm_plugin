package com.example.videobackground.core

import java.awt.image.BufferedImage
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ImageEffectsTest {
    private fun randomImage(width: Int, height: Int, seed: Int): BufferedImage {
        val random = Random(seed)
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val pixels = IntArray(width * height) { random.nextInt() }
        image.setRGB(0, 0, width, height, pixels, 0, width)
        return image
    }

    private fun assertSamePixels(expected: BufferedImage, actual: BufferedImage) {
        assertEquals(expected.width, actual.width)
        assertEquals(expected.height, actual.height)
        val w = expected.width
        val h = expected.height
        val a = IntArray(w * h)
        val b = IntArray(w * h)
        expected.getRGB(0, 0, w, h, a, 0, w)
        actual.getRGB(0, 0, w, h, b, 0, w)
        for (i in a.indices) {
            assertEquals(a[i], b[i], "pixel $i")
        }
    }

    // Reference implementations matching the original straightforward code.
    private fun referenceBlur(source: BufferedImage, radius: Int): BufferedImage {
        if (radius <= 0) return source
        val r = radius.coerceIn(1, 64)
        val width = source.width
        val height = source.height
        val pixels = IntArray(width * height)
        source.getRGB(0, 0, width, height, pixels, 0, width)
        val horizontal = IntArray(width * height)
        val kernel = 2 * r + 1
        for (y in 0 until height) {
            val row = y * width
            var sumA = 0
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (i in -r..r) {
                val x = when {
                    i < 0 -> 0
                    i >= width -> width - 1
                    else -> i
                }
                val p = pixels[row + x]
                sumA += (p ushr 24) and 0xFF
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (x in 0 until width) {
                horizontal[row + x] = ((sumA / kernel) shl 24) or
                    ((sumR / kernel) shl 16) or
                    ((sumG / kernel) shl 8) or
                    (sumB / kernel)
                val addX = (x + r + 1).coerceAtMost(width - 1)
                val removeX = (x - r).coerceAtLeast(0)
                val add = pixels[row + addX]
                val remove = pixels[row + removeX]
                sumA += ((add ushr 24) and 0xFF) - ((remove ushr 24) and 0xFF)
                sumR += ((add ushr 16) and 0xFF) - ((remove ushr 16) and 0xFF)
                sumG += ((add ushr 8) and 0xFF) - ((remove ushr 8) and 0xFF)
                sumB += (add and 0xFF) - (remove and 0xFF)
            }
        }
        val vertical = IntArray(width * height)
        for (x in 0 until width) {
            var sumA = 0
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (i in -r..r) {
                val y = when {
                    i < 0 -> 0
                    i >= height -> height - 1
                    else -> i
                }
                val p = horizontal[y * width + x]
                sumA += (p ushr 24) and 0xFF
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (y in 0 until height) {
                vertical[y * width + x] = ((sumA / kernel) shl 24) or
                    ((sumR / kernel) shl 16) or
                    ((sumG / kernel) shl 8) or
                    (sumB / kernel)
                val addY = (y + r + 1).coerceAtMost(height - 1)
                val removeY = (y - r).coerceAtLeast(0)
                val add = horizontal[addY * width + x]
                val remove = horizontal[removeY * width + x]
                sumA += ((add ushr 24) and 0xFF) - ((remove ushr 24) and 0xFF)
                sumR += ((add ushr 16) and 0xFF) - ((remove ushr 16) and 0xFF)
                sumG += ((add ushr 8) and 0xFF) - ((remove ushr 8) and 0xFF)
                sumB += (add and 0xFF) - (remove and 0xFF)
            }
        }
        val result = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        result.setRGB(0, 0, width, height, vertical, 0, width)
        return result
    }

    private fun referenceEffects(
        source: BufferedImage,
        darkenPercent: Int,
        opacityPercent: Int,
    ): BufferedImage {
        val darken = darkenPercent.coerceIn(0, 100)
        val opacity = opacityPercent.coerceIn(0, 100)
        if (darken == 0 && opacity == 100) return source
        val width = source.width
        val height = source.height
        val pixels = IntArray(width * height)
        source.getRGB(0, 0, width, height, pixels, 0, width)
        val darkLut = IntArray(256) { ((it * (100 - darken) + 50) / 100).coerceIn(0, 255) }
        val alphaLut = IntArray(256) { ((it * opacity + 50) / 100).coerceIn(0, 255) }
        for (i in pixels.indices) {
            val p = pixels[i]
            val a = alphaLut[(p ushr 24) and 0xFF]
            val r = darkLut[(p ushr 16) and 0xFF]
            val g = darkLut[(p ushr 8) and 0xFF]
            val b = darkLut[p and 0xFF]
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        val result = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        result.setRGB(0, 0, width, height, pixels, 0, width)
        return result
    }

    @Test
    fun `box blur matches the reference implementation`() {
        val source = randomImage(37, 23, seed = 1)
        for (radius in listOf(1, 2, 5, 20)) {
            assertSamePixels(referenceBlur(source, radius), BoxBlur.blur(source, radius))
        }
        assertSame(source, BoxBlur.blur(source, 0))
    }

    @Test
    fun `pixel effects match the reference implementation`() {
        val source = randomImage(37, 23, seed = 2)
        for ((darken, opacity) in listOf(0 to 20, 35 to 100, 100 to 50, 8 to 42)) {
            assertSamePixels(
                referenceEffects(source, darken, opacity),
                PixelEffects.applyDarkenAndOpacity(source, darken, opacity),
            )
        }
        assertSame(source, PixelEffects.applyDarkenAndOpacity(source, 0, 100))
    }

    @Test
    fun `fused workspace blur effects matches sequential reference and supports in-place`() {
        val source = randomImage(41, 29, seed = 3)
        val expected = referenceEffects(referenceBlur(source, 2), 35, 42)

        val workspace = ImageWorkspace()

        val outOfPlace = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
        workspace.apply(source, outOfPlace, blurRadius = 2, darkenPercent = 35, opacityPercent = 42)
        assertSamePixels(expected, outOfPlace)

        val inPlace = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
        source.copyData(inPlace.raster)
        workspace.apply(inPlace, inPlace, blurRadius = 2, darkenPercent = 35, opacityPercent = 42)
        assertSamePixels(expected, inPlace)

        // Reuse the same workspace with a different size and parameters.
        val smaller = randomImage(13, 9, seed = 4)
        val smallerExpected = referenceEffects(referenceBlur(smaller, 1), 12, 70)
        val smallerResult = BufferedImage(smaller.width, smaller.height, BufferedImage.TYPE_INT_ARGB)
        workspace.apply(smaller, smallerResult, blurRadius = 1, darkenPercent = 12, opacityPercent = 70)
        assertSamePixels(smallerExpected, smallerResult)
    }
}
