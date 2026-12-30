package com.example.videobackground.core

import com.intellij.openapi.ui.Painter
import java.awt.Color
import java.awt.image.BufferedImage
import javax.swing.JComponent
import javax.swing.JPanel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackgroundPainterTest {
    private fun frame(sequence: Long): RenderedFrame = RenderedFrame(
        image = BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB),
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

    @Test
    fun `paint scales a frame only when its dimensions differ from the target`() {
        val image = BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB)
        val imageGraphics = image.createGraphics()
        try {
            imageGraphics.color = Color.RED
            imageGraphics.fillRect(0, 0, 2, 2)
        } finally {
            imageGraphics.dispose()
        }
        val painter = BackgroundPainter(JPanel()) { _, _ -> }
        painter.publish(
            RenderedFrame(
                image = image,
                prepareNanos = 1_000_000L,
                frameIntervalNanos = 41_666_666L,
                sequence = 1,
                targetWidth = 8,
                targetHeight = 6,
            ),
        )

        val canvas = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        val g = canvas.createGraphics()
        try {
            painter.paint(JPanel(), g)
        } finally {
            g.dispose()
        }
        assertEquals(0xFFFF0000.toInt(), canvas.getRGB(0, 0))
        assertEquals(0xFFFF0000.toInt(), canvas.getRGB(7, 5))
        assertEquals(0, canvas.getRGB(7, 6) ushr 24)
    }

    @Test
    fun `opaque prepared frame is painted one to one over the host background`() {
        val image = BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB)
        val imageGraphics = image.createGraphics()
        try {
            imageGraphics.color = Color(0x11, 0x22, 0x33)
            imageGraphics.fillRect(0, 0, 4, 4)
        } finally {
            imageGraphics.dispose()
        }
        val painter = BackgroundPainter(JPanel()) { _, _ -> }
        painter.publish(
            RenderedFrame(
                image = image,
                prepareNanos = 1_000_000L,
                frameIntervalNanos = 41_666_666L,
                sequence = 1,
            ),
        )

        val canvas = BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB)
        val g = canvas.createGraphics()
        try {
            g.color = Color.BLUE
            g.fillRect(0, 0, 4, 4)
            painter.paint(JPanel(), g)
        } finally {
            g.dispose()
        }
        assertEquals(0xFF112233.toInt(), canvas.getRGB(0, 0))
        assertEquals(0xFF112233.toInt(), canvas.getRGB(3, 3))
    }

    @Test
    fun `pooled frames are opaque rgb images`() {
        val pooled = PooledImage(4, 4)
        assertEquals(BufferedImage.TYPE_INT_RGB, pooled.image.type)
    }

    @Test
    fun `image pool never reuses a published or pinned image`() {
        val pool = TargetImagePool()
        val first = pool.acquire(4, 4)
        first.published = true
        val second = pool.acquire(4, 4)
        assertNotSame(first, second)

        second.published = true
        first.published = false
        first.pin()
        val third = pool.acquire(4, 4)
        assertNotSame(first, third)
        assertNotSame(second, third)

        first.unpin()
        second.published = false
        val reused = pool.acquire(4, 4)
        assertSame(first, reused)

        val resized = pool.acquire(8, 4)
        assertEquals(8, resized.image.width)
        assertEquals(4, resized.image.height)
    }
}
