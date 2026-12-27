package com.example.videobackground.core

import com.example.videobackground.settings.FillMode
import kotlin.math.min
import kotlin.math.roundToInt

data class PixelSize(val width: Int, val height: Int)

/**
 * Result of placing a source frame of `sourceWidth x sourceHeight` into a target rectangle.
 *
 * [offsetX]/[offsetY] may be negative for [FillMode.COVER] (overflow is cropped).
 * [drawWidth]/[drawHeight] describe the scaled video rectangle.
 */
data class FillGeometry(
    val scaleX: Double,
    val scaleY: Double,
    val offsetX: Double,
    val offsetY: Double,
    val drawWidth: Double,
    val drawHeight: Double,
) {
    companion object {
        /**
         * Computes scale and offset for the given fill mode.
         */
        fun compute(
            sourceWidth: Int,
            sourceHeight: Int,
            targetWidth: Int,
            targetHeight: Int,
            fillMode: FillMode,
        ): FillGeometry {
            require(sourceWidth > 0 && sourceHeight > 0) { "Source size must be positive" }
            require(targetWidth > 0 && targetHeight > 0) { "Target size must be positive" }

            val sw = sourceWidth.toDouble()
            val sh = sourceHeight.toDouble()
            val tw = targetWidth.toDouble()
            val th = targetHeight.toDouble()

            return when (fillMode) {
                FillMode.COVER -> {
                    val scale = maxOf(tw / sw, th / sh)
                    val drawWidth = sw * scale
                    val drawHeight = sh * scale
                    FillGeometry(
                        scaleX = scale,
                        scaleY = scale,
                        offsetX = (tw - drawWidth) / 2.0,
                        offsetY = (th - drawHeight) / 2.0,
                        drawWidth = drawWidth,
                        drawHeight = drawHeight,
                    )
                }

                FillMode.CONTAIN -> {
                    val scale = min(tw / sw, th / sh)
                    val drawWidth = sw * scale
                    val drawHeight = sh * scale
                    FillGeometry(
                        scaleX = scale,
                        scaleY = scale,
                        offsetX = (tw - drawWidth) / 2.0,
                        offsetY = (th - drawHeight) / 2.0,
                        drawWidth = drawWidth,
                        drawHeight = drawHeight,
                    )
                }

                FillMode.STRETCH -> {
                    FillGeometry(
                        scaleX = tw / sw,
                        scaleY = th / sh,
                        offsetX = 0.0,
                        offsetY = 0.0,
                        drawWidth = tw,
                        drawHeight = th,
                    )
                }
            }
        }

        /**
         * Fits a source size into an optional bounding box without upscaling.
         * Used to limit the decoded frame resolution.
         */
        fun fitWithin(sourceWidth: Int, sourceHeight: Int, maxWidth: Int?, maxHeight: Int?): PixelSize {
            require(sourceWidth > 0 && sourceHeight > 0) { "Source size must be positive" }
            var scale = 1.0
            if (maxWidth != null && maxWidth > 0) {
                scale = min(scale, maxWidth.toDouble() / sourceWidth.toDouble())
            }
            if (maxHeight != null && maxHeight > 0) {
                scale = min(scale, maxHeight.toDouble() / sourceHeight.toDouble())
            }
            val width = (sourceWidth * scale).roundToInt().coerceAtLeast(1)
            val height = (sourceHeight * scale).roundToInt().coerceAtLeast(1)
            return PixelSize(width, height)
        }
    }
}
