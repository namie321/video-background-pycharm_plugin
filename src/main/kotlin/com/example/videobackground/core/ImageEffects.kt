package com.example.videobackground.core

import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt

internal fun argbPixelsOf(image: BufferedImage): IntArray? {
    if (image.type != BufferedImage.TYPE_INT_ARGB) return null
    val buffer = image.raster.dataBuffer as? DataBufferInt ?: return null
    return buffer.data
}

private fun toArgbImage(source: BufferedImage): BufferedImage {
    if (source.type == BufferedImage.TYPE_INT_ARGB && source.raster.dataBuffer is DataBufferInt) return source
    val copy = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
    val g = copy.createGraphics()
    try {
        g.drawImage(source, 0, 0, null)
    } finally {
        g.dispose()
    }
    return copy
}

/**
 * Reusable working buffers for separable box blur plus darken/opacity.
 * Instances are confined to a single thread (the renderer thread in production).
 */
internal class ImageWorkspace {
    private var horizontal = IntArray(0)
    private var sumA = IntArray(0)
    private var sumR = IntArray(0)
    private var sumG = IntArray(0)
    private var sumB = IntArray(0)

    private val darkenLut = IntArray(256)
    private val alphaLut = IntArray(256)
    private var cachedDarken = -1
    private var cachedOpacity = -1

    fun apply(
        source: BufferedImage,
        destination: BufferedImage,
        blurRadius: Int,
        darkenPercent: Int,
        opacityPercent: Int,
    ) {
        require(source.width == destination.width && source.height == destination.height) {
            "Source and destination dimensions must match"
        }
        val src = argbPixelsOf(source)
            ?: throw IllegalArgumentException("Source image must be TYPE_INT_ARGB backed by DataBufferInt")
        val dst = if (source === destination) {
            src
        } else {
            argbPixelsOf(destination)
                ?: throw IllegalArgumentException("Destination image must be TYPE_INT_ARGB backed by DataBufferInt")
        }
        applyPixels(
            source = src,
            destination = dst,
            width = source.width,
            height = source.height,
            blurRadius = blurRadius,
            darkenPercent = darkenPercent,
            opacityPercent = opacityPercent,
        )
    }

    /**
     * Applies optional box blur, darkening and opacity. [source] and [destination] may be the
     * same array; the intermediate blur row is kept in a reusable scratch buffer.
     */
    fun applyPixels(
        source: IntArray,
        destination: IntArray,
        width: Int,
        height: Int,
        blurRadius: Int,
        darkenPercent: Int,
        opacityPercent: Int,
    ) {
        if (width <= 0 || height <= 0) return
        val pixelCount = width * height
        val radius = blurRadius.coerceIn(0, 64)
        val darken = darkenPercent.coerceIn(0, 100)
        val opacity = opacityPercent.coerceIn(0, 100)
        ensureLuts(darken, opacity)

        if (radius == 0) {
            if (destination !== source) {
                System.arraycopy(source, 0, destination, 0, pixelCount)
            }
            if (darken == 0 && opacity == 100) return
            applyLutsInPlace(destination, pixelCount)
            return
        }

        ensureScratch(pixelCount, width)
        val kernel = 2 * radius + 1
        // Exact floor(sum / kernel) for the small sum range (<= 255 * 129).
        val magic = ((1L shl 32) + kernel - 1) / kernel

        blurHorizontal(source, horizontal, width, height, radius, magic)
        blurVerticalAndApplyLuts(horizontal, destination, width, height, radius, magic)
    }

    private fun ensureScratch(pixelCount: Int, width: Int) {
        if (horizontal.size < pixelCount) horizontal = IntArray(pixelCount)
        if (sumA.size < width) {
            sumA = IntArray(width)
            sumR = IntArray(width)
            sumG = IntArray(width)
            sumB = IntArray(width)
        }
    }

    private fun ensureLuts(darken: Int, opacity: Int) {
        if (cachedDarken == darken && cachedOpacity == opacity) return
        cachedDarken = darken
        cachedOpacity = opacity
        val darkFactor = 100 - darken
        for (i in 0 until 256) {
            darkenLut[i] = ((i * darkFactor + 50) / 100).coerceIn(0, 255)
            alphaLut[i] = ((i * opacity + 50) / 100).coerceIn(0, 255)
        }
    }

    private fun applyLutsInPlace(pixels: IntArray, pixelCount: Int) {
        var i = 0
        while (i < pixelCount) {
            val p = pixels[i]
            val a = alphaLut[(p ushr 24) and 0xFF]
            val r = darkenLut[(p ushr 16) and 0xFF]
            val g = darkenLut[(p ushr 8) and 0xFF]
            val b = darkenLut[p and 0xFF]
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            i++
        }
    }

    private fun blurHorizontal(
        src: IntArray,
        dst: IntArray,
        width: Int,
        height: Int,
        radius: Int,
        magic: Long,
    ) {
        var y = 0
        while (y < height) {
            val row = y * width
            var sa = 0
            var sr = 0
            var sg = 0
            var sb = 0
            var i = -radius
            while (i <= radius) {
                val x = when {
                    i < 0 -> 0
                    i >= width -> width - 1
                    else -> i
                }
                val p = src[row + x]
                sa += (p ushr 24) and 0xFF
                sr += (p ushr 16) and 0xFF
                sg += (p ushr 8) and 0xFF
                sb += p and 0xFF
                i++
            }
            var x = 0
            while (x < width) {
                val a = ((sa.toLong() * magic) ushr 32).toInt()
                val r = ((sr.toLong() * magic) ushr 32).toInt()
                val g = ((sg.toLong() * magic) ushr 32).toInt()
                val b = ((sb.toLong() * magic) ushr 32).toInt()
                dst[row + x] = (a shl 24) or (r shl 16) or (g shl 8) or b

                val addX = if (x + radius + 1 >= width) width - 1 else x + radius + 1
                val removeX = if (x - radius < 0) 0 else x - radius
                val add = src[row + addX]
                val remove = src[row + removeX]
                sa += ((add ushr 24) and 0xFF) - ((remove ushr 24) and 0xFF)
                sr += ((add ushr 16) and 0xFF) - ((remove ushr 16) and 0xFF)
                sg += ((add ushr 8) and 0xFF) - ((remove ushr 8) and 0xFF)
                sb += (add and 0xFF) - (remove and 0xFF)
                x++
            }
            y++
        }
    }

    private fun blurVerticalAndApplyLuts(
        src: IntArray,
        dst: IntArray,
        width: Int,
        height: Int,
        radius: Int,
        magic: Long,
    ) {
        var x = 0
        while (x < width) {
            sumA[x] = 0
            sumR[x] = 0
            sumG[x] = 0
            sumB[x] = 0
            x++
        }

        var i = -radius
        while (i <= radius) {
            val y = when {
                i < 0 -> 0
                i >= height -> height - 1
                else -> i
            }
            val row = y * width
            x = 0
            while (x < width) {
                val p = src[row + x]
                sumA[x] += (p ushr 24) and 0xFF
                sumR[x] += (p ushr 16) and 0xFF
                sumG[x] += (p ushr 8) and 0xFF
                sumB[x] += p and 0xFF
                x++
            }
            i++
        }

        var y = 0
        while (y < height) {
            val outRow = y * width
            x = 0
            while (x < width) {
                val a = alphaLut[((sumA[x].toLong() * magic) ushr 32).toInt()]
                val r = darkenLut[((sumR[x].toLong() * magic) ushr 32).toInt()]
                val g = darkenLut[((sumG[x].toLong() * magic) ushr 32).toInt()]
                val b = darkenLut[((sumB[x].toLong() * magic) ushr 32).toInt()]
                dst[outRow + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                x++
            }

            val addY = if (y + radius + 1 >= height) height - 1 else y + radius + 1
            val removeY = if (y - radius < 0) 0 else y - radius
            val addRow = addY * width
            val removeRow = removeY * width
            x = 0
            while (x < width) {
                val add = src[addRow + x]
                val remove = src[removeRow + x]
                sumA[x] += ((add ushr 24) and 0xFF) - ((remove ushr 24) and 0xFF)
                sumR[x] += ((add ushr 16) and 0xFF) - ((remove ushr 16) and 0xFF)
                sumG[x] += ((add ushr 8) and 0xFF) - ((remove ushr 8) and 0xFF)
                sumB[x] += (add and 0xFF) - (remove and 0xFF)
                x++
            }
            y++
        }
    }
}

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

        val argbSource = toArgbImage(source)
        val result = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        ImageWorkspace().apply(argbSource, result, r, 0, 100)
        return result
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

        val argbSource = toArgbImage(source)
        val result = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        ImageWorkspace().apply(argbSource, result, 0, darken, opacity)
        return result
    }
}
