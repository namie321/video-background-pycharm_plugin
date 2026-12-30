package com.example.videobackground.core

import com.intellij.openapi.ui.AbstractPainter
import java.awt.Component
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JComponent

/**
 * A reusable opaque RGB output image shared between the renderer thread and the EDT.
 * [pins] counts in-progress EDT paints; [published] marks the image currently exposed
 * through a [BackgroundPainter], which must never be overwritten until it is replaced.
 */
internal class PooledImage(val width: Int, val height: Int) {
    val image: BufferedImage = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    private val pins = AtomicInteger(0)

    @Volatile
    var published: Boolean = false

    fun pin() {
        pins.incrementAndGet()
    }

    fun unpin() {
        pins.decrementAndGet()
    }

    fun isPinned(): Boolean = pins.get() > 0
}

/**
 * A fully prepared frame: composed at the exact host size with scaling, darkening, opacity
 * and the host background color fused into an opaque RGB image. Painting it on the EDT is
 * a single opaque 1:1 `drawImage` call.
 */
data class RenderedFrame(
    val image: BufferedImage,
    val prepareNanos: Long,
    val frameIntervalNanos: Long,
    val sequence: Long,
    val targetWidth: Int = image.width,
    val targetHeight: Int = image.height,
) {
    internal var pooled: PooledImage? = null

    internal fun pin() {
        pooled?.pin()
    }

    internal fun unpin() {
        pooled?.unpin()
    }

    internal fun markPublished(value: Boolean) {
        pooled?.published = value
    }
}

/**
 * Lightweight IntelliJ [AbstractPainter] installed via
 * `IdeBackgroundUtil.createTemporaryBackgroundTransform`.
 *
 * The EDT only draws the latest prepared opaque image; all heavy work happens on the
 * renderer/decoder threads.
 *
 * IntelliJ invokes background painters after every opaque `fillRect` while the
 * corresponding transform is active, and `g.color` there is just the color of the
 * most recent fill (which varies per component), so it must never be used to infer
 * the host background. [needsRepaint] must stay `true`
 * whenever a frame is available (like IntelliJ's own wallpaper painter which
 * always returns `true`); otherwise the painter would run only for the first
 * fill and later opaque fills in the same paint pass would cover the image.
 */
class BackgroundPainter(
    @Suppress("UNUSED_PARAMETER") host: JComponent,
    private val onPainted: (RenderedFrame, Long) -> Unit,
) : AbstractPainter() {
    private val frameLock = Any()
    private val frameRef = AtomicReference<RenderedFrame?>(null)

    fun publish(frame: RenderedFrame) {
        synchronized(frameLock) {
            val previous = frameRef.getAndSet(frame)
            if (previous !== frame) {
                previous?.markPublished(false)
            }
            frame.markPublished(true)
        }
        requestRepaint()
    }

    fun clear() {
        synchronized(frameLock) {
            frameRef.getAndSet(null)?.markPublished(false)
        }
        requestRepaint()
    }

    internal fun <T> withFrameLock(block: () -> T): T = synchronized(frameLock, block)

    /**
     * Asks IntelliJ's [PainterHelper] to repaint the whole host.
     *
     * Passing the host component here is not safe: `PainterHelper.onNeedsRepaint`
     * uses `component.getBounds()` directly as a local rectangle. For a host with
     * non-zero bounds inside its parent (e.g. `EditorsSplitters` at x=456 in the
     * three-components splitter), that repaints only the area from x=456 to the
     * right edge, leaving the left part of the editor with a stale frame. Passing
     * `null` makes `PainterHelper` fall back to `rootComponent.repaint()`, which
     * invalidates the full host regardless of its position.
     */
    private fun requestRepaint() {
        setNeedsRepaint(true, null)
    }

    override fun needsRepaint(): Boolean = frameRef.get() != null

    override fun executePaint(component: Component, g: Graphics2D) {
        val frame = withFrameLock {
            frameRef.get()?.also { it.pin() }
        } ?: return
        val start = System.nanoTime()
        try {
            val copy = g.create() as Graphics2D
            try {
                if (frame.image.width == frame.targetWidth && frame.image.height == frame.targetHeight) {
                    copy.drawImage(frame.image, 0, 0, null)
                } else {
                    copy.setRenderingHint(
                        RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BILINEAR,
                    )
                    copy.setRenderingHint(
                        RenderingHints.KEY_RENDERING,
                        RenderingHints.VALUE_RENDER_SPEED,
                    )
                    copy.setRenderingHint(
                        RenderingHints.KEY_ALPHA_INTERPOLATION,
                        RenderingHints.VALUE_ALPHA_INTERPOLATION_SPEED,
                    )
                    copy.drawImage(frame.image, 0, 0, frame.targetWidth, frame.targetHeight, null)
                }
            } finally {
                copy.dispose()
            }
        } finally {
            frame.unpin()
        }
        val paintNanos = System.nanoTime() - start
        onPainted(frame, paintNanos)
    }
}
