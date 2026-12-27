package com.example.videobackground.core

import com.intellij.openapi.ui.AbstractPainter
import java.awt.Component
import java.awt.Graphics2D
import java.awt.image.BufferedImage
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JComponent

/**
 * A fully prepared frame: already scaled to the target window size, blurred,
 * darkened and with opacity applied. Painting it on the EDT is a single
 * `drawImage` call.
 */
data class RenderedFrame(
    val image: BufferedImage,
    val prepareNanos: Long,
    val frameIntervalNanos: Long,
    val sequence: Long,
)

/**
 * Lightweight IntelliJ [AbstractPainter] installed via
 * `IdeBackgroundUtil.createTemporaryBackgroundTransform`.
 *
 * The EDT only copies the latest prepared image; all heavy work happens on the
 * renderer/decoder threads.
 *
 * IntelliJ invokes background painters after every opaque `fillRect` while the
 * corresponding transform is active. [needsRepaint] must therefore stay `true`
 * whenever a frame is available (like IntelliJ's own wallpaper painter which
 * always returns `true`); otherwise the painter would run only for the first
 * fill and later opaque fills in the same paint pass would cover the image.
 */
class BackgroundPainter(
    @Suppress("UNUSED_PARAMETER") host: JComponent,
    private val onPainted: (RenderedFrame, Long) -> Unit,
) : AbstractPainter() {
    private val frameRef = AtomicReference<RenderedFrame?>(null)

    fun publish(frame: RenderedFrame) {
        frameRef.set(frame)
        requestRepaint()
    }

    fun clear() {
        frameRef.set(null)
        requestRepaint()
    }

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
        val frame = frameRef.get() ?: return
        val start = System.nanoTime()
        val copy = g.create() as Graphics2D
        try {
            copy.drawImage(frame.image, 0, 0, null)
        } finally {
            copy.dispose()
        }
        val paintNanos = System.nanoTime() - start
        onPainted(frame, paintNanos)
    }
}
