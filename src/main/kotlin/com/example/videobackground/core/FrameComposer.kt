package com.example.videobackground.core

import com.example.videobackground.settings.FillMode
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.round

/**
 * Full-resolution frame composer used by the renderer thread.
 *
 * The source frame is resampled with a two-pass bilinear filter directly into an opaque
 * RGB target of the exact host size. Darkening, opacity and the host background color are
 * fused into lookup tables applied during the vertical pass, so painting the result on the
 * EDT is a cheap opaque 1:1 `drawImage` instead of a full-size alpha composite.
 *
 * All buffers, coordinate maps and lookup tables are reused between frames; nothing is
 * allocated per frame in steady state.
 */
internal class FrameComposerWorkspace {
    private var mapSourceWidth = -1
    private var mapSourceHeight = -1
    private var mapTargetWidth = -1
    private var mapTargetHeight = -1
    private var mapScaleX = Double.NaN
    private var mapScaleY = Double.NaN
    private var mapOffsetX = Double.NaN
    private var mapOffsetY = Double.NaN

    private var x0 = IntArray(0)
    private var x1 = IntArray(0)
    private var fx = IntArray(0)
    private var y0 = IntArray(0)
    private var y1 = IntArray(0)
    private var fy = IntArray(0)
    private var rowA = IntArray(0)
    private var rowB = IntArray(0)

    private val blendR = IntArray(256)
    private val blendG = IntArray(256)
    private val blendB = IntArray(256)
    private var blendDarken = -1
    private var blendOpacity = -1
    private var blendBackground = -1

    private val darkenLut = IntArray(256)
    private val alphaLut = IntArray(256)
    private val alphaBlendR = IntArray(256 * 256)
    private val alphaBlendG = IntArray(256 * 256)
    private val alphaBlendB = IntArray(256 * 256)
    private var alphaDarken = -1
    private var alphaOpacity = -1
    private var alphaBackground = -1

    private var convertedSource = IntArray(0)
    private val blurWorkspace = ImageWorkspace()

    /**
     * Composes [source] into [destination], which must be an opaque `TYPE_INT_RGB` image
     * of the target size. Every output pixel (including letterbox margins) is written.
     */
    fun compose(
        source: BufferedImage,
        destination: BufferedImage,
        fillMode: FillMode,
        darkenPercent: Int,
        opacityPercent: Int,
        backgroundColor: Int,
        blurRadius: Int = 0,
    ) {
        val targetWidth = destination.width
        val targetHeight = destination.height
        if (targetWidth <= 0 || targetHeight <= 0) return

        val sourcePixels = sourcePixelsOf(source)
        val sourceHasAlpha = source.colorModel.hasAlpha() &&
            source.type != BufferedImage.TYPE_INT_RGB
        val geometry = FillGeometry.compute(
            sourceWidth = source.width,
            sourceHeight = source.height,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            fillMode = fillMode,
        )
        ensureMap(source.width, source.height, targetWidth, targetHeight, geometry)

        val darken = darkenPercent.coerceIn(0, 100)
        val opacity = opacityPercent.coerceIn(0, 100)
        val background = backgroundColor and 0xFFFFFF
        val destinationPixels = intPixelsOf(destination)
            ?: throw IllegalArgumentException("Destination must be TYPE_INT_RGB backed by DataBufferInt")

        if (sourceHasAlpha) {
            ensureAlphaLuts(darken, opacity, background)
            composeAlpha(
                sourcePixels = sourcePixels,
                sourceWidth = source.width,
                targetWidth = targetWidth,
                targetHeight = targetHeight,
                background = background,
                destination = destinationPixels,
            )
        } else {
            ensureBlendLuts(darken, opacity, background)
            composeOpaque(
                sourcePixels = sourcePixels,
                sourceWidth = source.width,
                targetWidth = targetWidth,
                targetHeight = targetHeight,
                background = background,
                destination = destinationPixels,
            )
        }

        if (blurRadius > 0) {
            blurWorkspace.applyPixels(
                source = destinationPixels,
                destination = destinationPixels,
                width = targetWidth,
                height = targetHeight,
                blurRadius = blurRadius.coerceIn(1, MAX_BLUR_RADIUS),
                darkenPercent = 0,
                opacityPercent = 100,
            )
        }
    }

    private fun sourcePixelsOf(source: BufferedImage): IntArray {
        val width = source.width
        val height = source.height
        if (source.type == BufferedImage.TYPE_INT_RGB || source.type == BufferedImage.TYPE_INT_ARGB) {
            val buffer = source.raster.dataBuffer as? DataBufferInt
            if (buffer != null && buffer.offset == 0 && buffer.data.size >= width * height) {
                return buffer.data
            }
        }
        val count = width * height
        if (convertedSource.size < count) convertedSource = IntArray(count)
        source.getRGB(0, 0, width, height, convertedSource, 0, width)
        return convertedSource
    }

    private fun ensureMap(
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        geometry: FillGeometry,
    ) {
        if (sourceWidth == mapSourceWidth &&
            sourceHeight == mapSourceHeight &&
            targetWidth == mapTargetWidth &&
            targetHeight == mapTargetHeight &&
            geometry.scaleX == mapScaleX &&
            geometry.scaleY == mapScaleY &&
            geometry.offsetX == mapOffsetX &&
            geometry.offsetY == mapOffsetY
        ) {
            return
        }
        mapSourceWidth = sourceWidth
        mapSourceHeight = sourceHeight
        mapTargetWidth = targetWidth
        mapTargetHeight = targetHeight
        mapScaleX = geometry.scaleX
        mapScaleY = geometry.scaleY
        mapOffsetX = geometry.offsetX
        mapOffsetY = geometry.offsetY

        if (x0.size < targetWidth) {
            x0 = IntArray(targetWidth)
            x1 = IntArray(targetWidth)
            fx = IntArray(targetWidth)
            rowA = IntArray(targetWidth)
            rowB = IntArray(targetWidth)
        }
        if (y0.size < targetHeight) {
            y0 = IntArray(targetHeight)
            y1 = IntArray(targetHeight)
            fy = IntArray(targetHeight)
        }

        val drawWidth = geometry.scaleX * sourceWidth
        val drawHeight = geometry.scaleY * sourceHeight
        for (x in 0 until targetWidth) {
            val center = x + 0.5
            if (center < geometry.offsetX || center >= geometry.offsetX + drawWidth) {
                x0[x] = -1
                x1[x] = -1
                fx[x] = 0
                continue
            }
            var sx = (center - geometry.offsetX) / geometry.scaleX - 0.5
            if (sx < 0.0) sx = 0.0
            if (sx > sourceWidth - 1.0) sx = sourceWidth - 1.0
            var i0 = floor(sx).toInt()
            var weight = round((sx - i0) * 256.0).toInt()
            if (weight >= 256) {
                weight = 0
                i0 = min(i0 + 1, sourceWidth - 1)
            }
            x0[x] = i0
            x1[x] = min(i0 + 1, sourceWidth - 1)
            fx[x] = weight
        }
        for (y in 0 until targetHeight) {
            val center = y + 0.5
            if (center < geometry.offsetY || center >= geometry.offsetY + drawHeight) {
                y0[y] = -1
                y1[y] = -1
                fy[y] = 0
                continue
            }
            var sy = (center - geometry.offsetY) / geometry.scaleY - 0.5
            if (sy < 0.0) sy = 0.0
            if (sy > sourceHeight - 1.0) sy = sourceHeight - 1.0
            var j0 = floor(sy).toInt()
            var weight = round((sy - j0) * 256.0).toInt()
            if (weight >= 256) {
                weight = 0
                j0 = min(j0 + 1, sourceHeight - 1)
            }
            y0[y] = j0
            y1[y] = min(j0 + 1, sourceHeight - 1)
            fy[y] = weight
        }
    }

    private fun ensureBlendLuts(darken: Int, opacity: Int, background: Int) {
        if (blendDarken == darken && blendOpacity == opacity && blendBackground == background) return
        blendDarken = darken
        blendOpacity = opacity
        blendBackground = background
        val bgR = (background ushr 16) and 0xFF
        val bgG = (background ushr 8) and 0xFF
        val bgB = background and 0xFF
        val alpha = (255 * opacity + 50) / 100
        val invAlpha = 255 - alpha
        for (i in 0 until 256) {
            val darkened = (i * (100 - darken) + 50) / 100
            blendR[i] = (darkened * alpha + bgR * invAlpha + 127) / 255
            blendG[i] = (darkened * alpha + bgG * invAlpha + 127) / 255
            blendB[i] = (darkened * alpha + bgB * invAlpha + 127) / 255
        }
    }

    private fun ensureAlphaLuts(darken: Int, opacity: Int, background: Int) {
        if (alphaDarken == darken && alphaOpacity == opacity && alphaBackground == background) return
        alphaDarken = darken
        alphaOpacity = opacity
        alphaBackground = background
        val bgR = (background ushr 16) and 0xFF
        val bgG = (background ushr 8) and 0xFF
        val bgB = background and 0xFF
        for (i in 0 until 256) {
            darkenLut[i] = (i * (100 - darken) + 50) / 100
            alphaLut[i] = (i * opacity + 50) / 100
        }
        for (sourceAlpha in 0 until 256) {
            val effectiveAlpha = alphaLut[sourceAlpha]
            val invAlpha = 255 - effectiveAlpha
            val bgPartR = bgR * invAlpha
            val bgPartG = bgG * invAlpha
            val bgPartB = bgB * invAlpha
            val base = sourceAlpha shl 8
            for (channel in 0 until 256) {
                val darkened = darkenLut[channel]
                alphaBlendR[base or channel] = (darkened * effectiveAlpha + bgPartR + 127) / 255
                alphaBlendG[base or channel] = (darkened * effectiveAlpha + bgPartG + 127) / 255
                alphaBlendB[base or channel] = (darkened * effectiveAlpha + bgPartB + 127) / 255
            }
        }
    }

    private fun composeOpaque(
        sourcePixels: IntArray,
        sourceWidth: Int,
        targetWidth: Int,
        targetHeight: Int,
        background: Int,
        destination: IntArray,
    ) {
        var cachedA = -1
        var cachedB = -1
        var top = rowA
        var bottom = rowB
        var hasHorizontalMargins = false
        for (x in 0 until targetWidth) {
            if (x0[x] < 0) {
                hasHorizontalMargins = true
                break
            }
        }
        for (y in 0 until targetHeight) {
            val ro = y * targetWidth
            val j0 = y0[y]
            if (j0 < 0) {
                destination.fill(background, ro, ro + targetWidth)
                continue
            }
            val j1 = y1[y]
            if (cachedA != j0) {
                if (cachedB == j0) {
                    val swap = top
                    top = bottom
                    bottom = swap
                    cachedA = j0
                    cachedB = -1
                } else {
                    resampleOpaqueRow(sourcePixels, sourceWidth, j0, targetWidth, top)
                    cachedA = j0
                }
            }
            if (cachedB != j1) {
                resampleOpaqueRow(sourcePixels, sourceWidth, j1, targetWidth, bottom)
                cachedB = j1
            }
            val f = fy[y]
            val w0 = 256 - f
            if (hasHorizontalMargins) {
                for (x in 0 until targetWidth) {
                    if (x0[x] < 0) {
                        destination[ro + x] = background
                        continue
                    }
                    val p0 = top[x]
                    val p1 = bottom[x]
                    val r = ((((p0 ushr 16) and 0xFF) * w0 + ((p1 ushr 16) and 0xFF) * f + 128) ushr 8)
                    val g = ((((p0 ushr 8) and 0xFF) * w0 + ((p1 ushr 8) and 0xFF) * f + 128) ushr 8)
                    val b = (((p0 and 0xFF) * w0 + (p1 and 0xFF) * f + 128) ushr 8)
                    destination[ro + x] = (blendR[r] shl 16) or (blendG[g] shl 8) or blendB[b]
                }
            } else {
                for (x in 0 until targetWidth) {
                    val p0 = top[x]
                    val p1 = bottom[x]
                    val r = ((((p0 ushr 16) and 0xFF) * w0 + ((p1 ushr 16) and 0xFF) * f + 128) ushr 8)
                    val g = ((((p0 ushr 8) and 0xFF) * w0 + ((p1 ushr 8) and 0xFF) * f + 128) ushr 8)
                    val b = (((p0 and 0xFF) * w0 + (p1 and 0xFF) * f + 128) ushr 8)
                    destination[ro + x] = (blendR[r] shl 16) or (blendG[g] shl 8) or blendB[b]
                }
            }
        }
        rowA = top
        rowB = bottom
    }

    private fun resampleOpaqueRow(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceY: Int,
        targetWidth: Int,
        destination: IntArray,
    ) {
        val ro = sourceY * sourceWidth
        val x0 = this.x0
        val x1 = this.x1
        val fx = this.fx
        for (x in 0 until targetWidth) {
            if (x0[x] < 0) {
                destination[x] = 0
                continue
            }
            val p0 = sourcePixels[ro + x0[x]]
            val p1 = sourcePixels[ro + x1[x]]
            val f = fx[x]
            val w0 = 256 - f
            val r = ((((p0 ushr 16) and 0xFF) * w0 + ((p1 ushr 16) and 0xFF) * f + 128) ushr 8)
            val g = ((((p0 ushr 8) and 0xFF) * w0 + ((p1 ushr 8) and 0xFF) * f + 128) ushr 8)
            val b = (((p0 and 0xFF) * w0 + (p1 and 0xFF) * f + 128) ushr 8)
            destination[x] = (r shl 16) or (g shl 8) or b
        }
    }

    private fun composeAlpha(
        sourcePixels: IntArray,
        sourceWidth: Int,
        targetWidth: Int,
        targetHeight: Int,
        background: Int,
        destination: IntArray,
    ) {
        var cachedA = -1
        var cachedB = -1
        var top = rowA
        var bottom = rowB
        var hasHorizontalMargins = false
        for (x in 0 until targetWidth) {
            if (x0[x] < 0) {
                hasHorizontalMargins = true
                break
            }
        }
        for (y in 0 until targetHeight) {
            val ro = y * targetWidth
            val j0 = y0[y]
            if (j0 < 0) {
                destination.fill(background, ro, ro + targetWidth)
                continue
            }
            val j1 = y1[y]
            if (cachedA != j0) {
                if (cachedB == j0) {
                    val swap = top
                    top = bottom
                    bottom = swap
                    cachedA = j0
                    cachedB = -1
                } else {
                    resampleAlphaRow(sourcePixels, sourceWidth, j0, targetWidth, top)
                    cachedA = j0
                }
            }
            if (cachedB != j1) {
                resampleAlphaRow(sourcePixels, sourceWidth, j1, targetWidth, bottom)
                cachedB = j1
            }
            val f = fy[y]
            val w0 = 256 - f
            for (x in 0 until targetWidth) {
                if (hasHorizontalMargins && x0[x] < 0) {
                    destination[ro + x] = background
                    continue
                }
                val p0 = top[x]
                val p1 = bottom[x]
                val a = ((((p0 ushr 24) and 0xFF) * w0 + ((p1 ushr 24) and 0xFF) * f + 128) ushr 8)
                val r = ((((p0 ushr 16) and 0xFF) * w0 + ((p1 ushr 16) and 0xFF) * f + 128) ushr 8)
                val g = ((((p0 ushr 8) and 0xFF) * w0 + ((p1 ushr 8) and 0xFF) * f + 128) ushr 8)
                val b = (((p0 and 0xFF) * w0 + (p1 and 0xFF) * f + 128) ushr 8)
                val index = (a shl 8) or r
                destination[ro + x] =
                    (alphaBlendR[index] shl 16) or
                        (alphaBlendG[(a shl 8) or g] shl 8) or
                        alphaBlendB[(a shl 8) or b]
            }
        }
        rowA = top
        rowB = bottom
    }

    private fun resampleAlphaRow(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceY: Int,
        targetWidth: Int,
        destination: IntArray,
    ) {
        val ro = sourceY * sourceWidth
        val x0 = this.x0
        val x1 = this.x1
        val fx = this.fx
        for (x in 0 until targetWidth) {
            if (x0[x] < 0) {
                destination[x] = 0
                continue
            }
            val p0 = sourcePixels[ro + x0[x]]
            val p1 = sourcePixels[ro + x1[x]]
            val f = fx[x]
            val w0 = 256 - f
            val a = ((((p0 ushr 24) and 0xFF) * w0 + ((p1 ushr 24) and 0xFF) * f + 128) ushr 8)
            val r = ((((p0 ushr 16) and 0xFF) * w0 + ((p1 ushr 16) and 0xFF) * f + 128) ushr 8)
            val g = ((((p0 ushr 8) and 0xFF) * w0 + ((p1 ushr 8) and 0xFF) * f + 128) ushr 8)
            val b = (((p0 and 0xFF) * w0 + (p1 and 0xFF) * f + 128) ushr 8)
            destination[x] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    companion object {
        private const val MAX_BLUR_RADIUS = 64
    }
}

internal fun intPixelsOf(image: BufferedImage): IntArray? {
    if (image.type != BufferedImage.TYPE_INT_RGB && image.type != BufferedImage.TYPE_INT_ARGB) return null
    val buffer = image.raster.dataBuffer as? DataBufferInt ?: return null
    if (buffer.offset != 0 || buffer.data.size < image.width * image.height) return null
    return buffer.data
}
