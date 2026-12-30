package com.example.videobackground.core

/**
 * Output sizing policy for rendered frames.
 *
 * Frames are always composed at the exact host size so the EDT can paint an opaque
 * 1:1 image without upscaling or resolution loss. CPU usage is controlled by adaptively
 * throttling the frame rate, never by lowering the render resolution.
 */
internal object RenderSizing {
    fun outputSize(targetWidth: Int, targetHeight: Int): PixelSize {
        require(targetWidth > 0 && targetHeight > 0) { "Target size must be positive" }
        return PixelSize(targetWidth, targetHeight)
    }
}
