package com.example.videobackground.core

import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure sizing policy for intermediate render targets.
 *
 * Video frames are scaled, blurred and dimmed at a bounded internal resolution and then
 * upscaled to the window by Swing when painted. This keeps per-frame CPU work independent
 * of window size (a 4K window costs the same as a 1080p window) without adding threads.
 */
internal object RenderSizing {
    /** Roughly 960x540 pixels at full render quality. */
    const val MAX_INTERNAL_PIXELS: Int = 960 * 540

    fun internalSize(targetWidth: Int, targetHeight: Int, qualityScale: Double): PixelSize {
        require(targetWidth > 0 && targetHeight > 0) { "Target size must be positive" }
        val area = targetWidth.toDouble() * targetHeight.toDouble()
        val baseScale = minOf(1.0, sqrt(MAX_INTERNAL_PIXELS.toDouble() / area))
        val scale = (baseScale * qualityScale.coerceIn(0.05, 1.0)).coerceIn(0.01, 1.0)
        val width = (targetWidth * scale).roundToInt().coerceIn(1, targetWidth)
        val height = (targetHeight * scale).roundToInt().coerceIn(1, targetHeight)
        return PixelSize(width, height)
    }

    fun effectiveBlurRadius(blurRadius: Int, internalScale: Double): Int {
        if (blurRadius <= 0) return 0
        val clamped = blurRadius.coerceIn(1, 64)
        if (internalScale >= 1.0) return clamped
        return (clamped * internalScale.coerceAtLeast(0.0)).roundToInt().coerceAtLeast(1)
    }

    fun internalScale(internalWidth: Int, targetWidth: Int): Double {
        if (internalWidth <= 0 || targetWidth <= 0) return 1.0
        return (internalWidth.toDouble() / targetWidth.toDouble()).coerceIn(0.0, 1.0)
    }
}
