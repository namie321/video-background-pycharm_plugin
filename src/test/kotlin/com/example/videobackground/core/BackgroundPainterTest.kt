package com.example.videobackground.core

import com.intellij.openapi.ui.Painter
import java.awt.image.BufferedImage
import javax.swing.JComponent
import javax.swing.JPanel
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackgroundPainterTest {
    private fun frame(sequence: Long): RenderedFrame = RenderedFrame(
        image = BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB),
        prepareNanos = 1_000_000L,
        frameIntervalNanos = 41_666_666L,
        sequence = sequence,
    )

    @Test
    fun `needsRepaint is false until a frame is published and after clear`() {
        val painter = BackgroundPainter(JPanel()) { _, _ -> }
        assertFalse(painter.needsRepaint())

        painter.publish(frame(1))
        assertTrue(painter.needsRepaint())

        painter.clear()
        assertFalse(painter.needsRepaint())
    }

    @Test
    fun `needsRepaint stays true after a paint so later opaque fills are covered`() {
        // Regression test: AbstractPainter.paint() clears its own needsRepaint flag.
        // IntelliJ calls the background painter after every opaque fill; if the painter
        // reported false after the first fill, subsequent fills of the same paint pass
        // would cover the video. The painter must therefore keep reporting true while
        // a rendered frame is available.
        var paints = 0
        val painter = BackgroundPainter(JPanel()) { _, _ -> paints++ }
        painter.publish(frame(1))

        val canvas = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        val g = canvas.createGraphics()
        try {
            painter.paint(JPanel(), g)
            assertTrue(painter.needsRepaint())
            painter.paint(JPanel(), g)
            assertTrue(painter.needsRepaint())
        } finally {
            g.dispose()
        }

        assertTrue(paints >= 2)
    }

    @Test
    fun `publish and clear request a full host repaint instead of a shifted sub-rectangle`() {
        // Regression test: PainterHelper.onNeedsRepaint treats component.getBounds() as a
        // local rectangle. Passing a host such as EditorsSplitters (x=456 in its parent)
        // made IntelliJ repaint only the right part of the editor, freezing the left half.
        // Publishing with a null component forces PainterHelper to repaint the full host.
        val repaintComponents = ArrayList<JComponent?>()
        val painter = BackgroundPainter(JPanel()) { _, _ -> }
        painter.addListener(object : Painter.Listener {
            override fun onNeedsRepaint(painter: Painter, component: JComponent?) {
                repaintComponents.add(component)
            }
        })

        painter.publish(frame(1))
        painter.clear()

        assertTrue(repaintComponents.isNotEmpty())
        assertTrue(repaintComponents.all { it == null })
        assertNull(repaintComponents.last())
    }
}
