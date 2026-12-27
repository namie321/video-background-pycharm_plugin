package com.example.videobackground.core

import java.awt.image.BufferedImage

/**
 * Fast separable box blur operating on ARGB pixels. Runs on the renderer thread,
 * never on the EDT.
 */
object BoxBlur {
    fun blur(source: BufferedImage, radius: Int): BufferedImage {
        if (radius <= 0) return source
        val r = radius.coerceIn(1, 64)
        val width = source.width
        val height = source.height
        if (width <= 0 || height <= 0) return source

        val pixels = IntArray(width * height)
        source.getRGB(0, 0, width, height, pixels, 0, width)

        val horizontal = IntArray(width * height)
        blurHorizontal(pixels, horizontal, width, height, r)

        val vertical = IntArray(width * height)
        blurVertical(horizontal, vertical, width, height, r)

        val result = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        result.setRGB(0, 0, width, height, vertical, 0, width)
        return result
    }

    private fun blurHorizontal(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int) {
        val kernel = 2 * radius + 1
        for (y in 0 until height) {
            val row = y * width
            var sumA = 0
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (i in -radius..radius) {
                val x = when {
                    i < 0 -> 0
                    i >= width -> width - 1
                    else -> i
                }
                val p = src[row + x]
                sumA += (p ushr 24) and 0xFF
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (x in 0 until width) {
                dst[row + x] = ((sumA / kernel) shl 24) or
                    ((sumR / kernel) shl 16) or
                    ((sumG / kernel) shl 8) or
                    (sumB / kernel)

                val addX = (x + radius + 1).coerceAtMost(width - 1)
                val removeX = (x - radius).coerceAtLeast(0)
                val add = src[row + addX]
                val remove = src[row + removeX]
                sumA += ((add ushr 24) and 0xFF) - ((remove ushr 24) and 0xFF)
                sumR += ((add ushr 16) and 0xFF) - ((remove ushr 16) and 0xFF)
                sumG += ((add ushr 8) and 0xFF) - ((remove ushr 8) and 0xFF)
                sumB += (add and 0xFF) - (remove and 0xFF)
            }
        }
    }

    private fun blurVertical(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int) {
        val kernel = 2 * radius + 1
        for (x in 0 until width) {
            var sumA = 0
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (i in -radius..radius) {
                val y = when {
                    i < 0 -> 0
                    i >= height -> height - 1
                    else -> i
                }
                val p = src[y * width + x]
                sumA += (p ushr 24) and 0xFF
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (y in 0 until height) {
                dst[y * width + x] = ((sumA / kernel) shl 24) or
                    ((sumR / kernel) shl 16) or
                    ((sumG / kernel) shl 8) or
                    (sumB / kernel)

                val addY = (y + radius + 1).coerceAtMost(height - 1)
                val removeY = (y - radius).coerceAtLeast(0)
                val add = src[addY * width + x]
                val remove = src[removeY * width + x]
                sumA += ((add ushr 24) and 0xFF) - ((remove ushr 24) and 0xFF)
                sumR += ((add ushr 16) and 0xFF) - ((remove ushr 16) and 0xFF)
                sumG += ((add ushr 8) and 0xFF) - ((remove ushr 8) and 0xFF)
                sumB += (add and 0xFF) - (remove and 0xFF)
            }
        }
    }
}

/**
 * Applies darkening (multiplies RGB by `1 - darken / 100`) and opacity
 * (multiplies alpha by `opacity / 100`) to an image. Runs off-EDT.
 */
object PixelEffects {
    fun applyDarkenAndOpacity(source: BufferedImage, darkenPercent: Int, opacityPercent: Int): BufferedImage {
        val darken = darkenPercent.coerceIn(0, 100)
        val opacity = opacityPercent.coerceIn(0, 100)
        if (darken == 0 && opacity == 100) return source

        val width = source.width
        val height = source.height
        if (width <= 0 || height <= 0) return source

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
}
