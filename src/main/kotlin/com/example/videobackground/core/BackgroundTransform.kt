package com.example.videobackground.core

import com.intellij.openapi.Disposable
import com.intellij.openapi.ui.Painter
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.impl.IdeBackgroundUtil
import com.intellij.ui.ClientProperty
import com.intellij.ui.Graphics2DDelegate
import com.intellij.util.ui.JBSwingUtilities
import java.awt.Color
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Image
import java.awt.Polygon
import java.awt.Rectangle
import java.awt.Shape
import java.awt.Transparency
import java.awt.geom.AffineTransform
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.awt.image.BufferedImageOp
import java.awt.image.ImageObserver
import java.awt.image.VolatileImage
import javax.swing.JComponent
import javax.swing.SwingUtilities

/**
 * Installs a [BackgroundPainter] behind the components of [host] through IntelliJ's public
 * global component graphics transform hook.
 *
 * This mirrors the platform's temporary background transform: every opaque fill or image
 * draw of a descendant component is followed by a painter pass clipped to the painted area
 * and expressed in host coordinates. All heavy work stays in the painter's prepared frame.
 */
internal object BackgroundTransform {
    fun install(host: JComponent, painter: BackgroundPainter, disposable: Disposable) {
        // Ensure the platform's own global transform is registered before ours so that
        // we wrap last and can replace its MyGraphics wrapper the same way the platform's
        // temporary background transform does.
        IdeBackgroundUtil.NO_BACKGROUND
        val transform = Transform(host, painter)
        val repaintListener = object : Painter.Listener {
            override fun onNeedsRepaint(painter: Painter, component: JComponent?) {
                host.repaint()
            }
        }
        painter.addListener(repaintListener)
        val transformRegistration = JBSwingUtilities.addGlobalCGTransform { component, graphics ->
            transform.apply(component, graphics)
        }
        Disposer.register(
            disposable,
            Disposable {
                runCatching { painter.removeListener(repaintListener) }
                transformRegistration.dispose()
            },
        )
    }

    private class Transform(
        private val host: JComponent,
        private val painter: BackgroundPainter,
    ) {
        fun apply(component: JComponent, graphics: Graphics2D): Graphics2D {
            if (!SwingUtilities.isDescendingFrom(component, host)) {
                return graphics
            }
            if (ClientProperty.get(component, IdeBackgroundUtil.NO_BACKGROUND) == true) {
                return unwrap(graphics)
            }
            val base = unwrap(graphics)
            val offsets = computeOffsets(graphics, component)
            return BackgroundGraphics(base, painter, host, offsets)
        }

        /**
         * Mirrors `IdeBackgroundUtil.MyGraphics`: strip our wrapper and the platform's
         * built-in background wrapper so only one painter wrapper stays active.
         */
        private fun unwrap(graphics: Graphics2D): Graphics2D {
            var current: Graphics2D = graphics
            while (true) {
                val next = when {
                    current is BackgroundGraphics -> current.delegate
                    current is Graphics2DDelegate && isPlatformMyGraphics(current) -> current.delegate
                    else -> return current
                }
                current = next
            }
        }

        private fun isPlatformMyGraphics(graphics: Graphics2DDelegate): Boolean =
            graphics.javaClass.name == "com.intellij.openapi.wm.impl.IdeBackgroundUtil\$MyGraphics"

        private fun computeOffsets(graphics: Graphics2D, component: JComponent): Offsets {
            val parent = host.parent
            val rect = if (parent != null) {
                SwingUtilities.convertRectangle(parent, host.bounds, component)
            } else {
                val point = SwingUtilities.convertPoint(host, 0, 0, component)
                Rectangle(point.x, point.y, host.width, host.height)
            }
            return Offsets(AffineTransform(graphics.transform), rect.x, rect.y)
        }
    }

    private data class Offsets(
        val transform: AffineTransform,
        val x: Int,
        val y: Int,
    )

    private class BackgroundGraphics(
        delegate: Graphics2D,
        private val painter: BackgroundPainter,
        private val host: JComponent,
        private val offsets: Offsets,
    ) : Graphics2DDelegate(delegate) {
        override fun create(): Graphics =
            BackgroundGraphics(myDelegate.create() as Graphics2D, painter, host, offsets)

        override fun clearRect(x: Int, y: Int, width: Int, height: Int) {
            super.clearRect(x, y, width, height)
            runPainters(x, y, width, height, null, color)
        }

        override fun fillRect(x: Int, y: Int, width: Int, height: Int) {
            super.fillRect(x, y, width, height)
            runPainters(x, y, width, height, null, color)
        }

        override fun fillArc(
            x: Int,
            y: Int,
            width: Int,
            height: Int,
            startAngle: Int,
            arcAngle: Int,
        ) {
            super.fillArc(x, y, width, height, startAngle, arcAngle)
            val shape = Arc2D.Double(
                x.toDouble(),
                y.toDouble(),
                width.toDouble(),
                height.toDouble(),
                startAngle.toDouble(),
                arcAngle.toDouble(),
                Arc2D.PIE,
            )
            runPainters(x, y, width, height, shape, color)
        }

        override fun fillOval(x: Int, y: Int, width: Int, height: Int) {
            super.fillOval(x, y, width, height)
            val shape = Ellipse2D.Double(
                x.toDouble(),
                y.toDouble(),
                width.toDouble(),
                height.toDouble(),
            )
            runPainters(x, y, width, height, shape, color)
        }

        override fun fillPolygon(xPoints: IntArray, yPoints: IntArray, nPoints: Int) {
            super.fillPolygon(xPoints, yPoints, nPoints)
            val polygon = Polygon(xPoints, yPoints, nPoints)
            val bounds = polygon.bounds
            runPainters(bounds.x, bounds.y, bounds.width, bounds.height, polygon, color)
        }

        override fun fillPolygon(polygon: Polygon) {
            delegate.fillPolygon(polygon)
            val bounds = polygon.bounds
            runPainters(bounds.x, bounds.y, bounds.width, bounds.height, polygon, color)
        }

        override fun fillRoundRect(
            x: Int,
            y: Int,
            width: Int,
            height: Int,
            arcWidth: Int,
            arcHeight: Int,
        ) {
            super.fillRoundRect(x, y, width, height, arcWidth, arcHeight)
            val shape = RoundRectangle2D.Double(
                x.toDouble(),
                y.toDouble(),
                width.toDouble(),
                height.toDouble(),
                arcWidth.toDouble(),
                arcHeight.toDouble(),
            )
            runPainters(x, y, width, height, shape, color)
        }

        override fun fill(shape: Shape) {
            super.fill(shape)
            val bounds = shape.bounds
            runPainters(bounds.x, bounds.y, bounds.width, bounds.height, shape, color)
        }

        override fun drawImage(image: BufferedImage, op: BufferedImageOp?, x: Int, y: Int) {
            super.drawImage(image, op, x, y)
            runPainters(x, y, image.width, image.height, null, image)
        }

        override fun drawImage(
            image: Image,
            x: Int,
            y: Int,
            width: Int,
            height: Int,
            observer: ImageObserver?,
        ): Boolean {
            val result = super.drawImage(image, x, y, width, height, observer)
            runPainters(x, y, width, height, null, image)
            return result
        }

        override fun drawImage(
            image: Image,
            x: Int,
            y: Int,
            width: Int,
            height: Int,
            background: Color?,
            observer: ImageObserver?,
        ): Boolean {
            val result = super.drawImage(image, x, y, width, height, background, observer)
            runPainters(x, y, width, height, null, image)
            return result
        }

        override fun drawImage(image: Image, x: Int, y: Int, observer: ImageObserver?): Boolean {
            val result = super.drawImage(image, x, y, observer)
            runPainters(x, y, image.getWidth(null), image.getHeight(null), null, image)
            return result
        }

        override fun drawImage(
            image: Image,
            x: Int,
            y: Int,
            background: Color?,
            observer: ImageObserver?,
        ): Boolean {
            val result = super.drawImage(image, x, y, background, observer)
            runPainters(x, y, image.getWidth(null), image.getHeight(null), null, image)
            return result
        }

        override fun drawImage(
            image: Image,
            dx1: Int,
            dy1: Int,
            dx2: Int,
            dy2: Int,
            sx1: Int,
            sy1: Int,
            sx2: Int,
            sy2: Int,
            observer: ImageObserver?,
        ): Boolean {
            val result = super.drawImage(image, dx1, dy1, dx2, dy2, sx1, sy1, sx2, sy2, observer)
            runPainters(dx1, dy1, dx2 - dx1, dy2 - dy1, null, image)
            return result
        }

        override fun drawImage(
            image: Image,
            dx1: Int,
            dy1: Int,
            dx2: Int,
            dy2: Int,
            sx1: Int,
            sy1: Int,
            sx2: Int,
            sy2: Int,
            background: Color?,
            observer: ImageObserver?,
        ): Boolean {
            val result = super.drawImage(
                image,
                dx1,
                dy1,
                dx2,
                dy2,
                sx1,
                sy1,
                sx2,
                sy2,
                background,
                observer,
            )
            runPainters(dx1, dy1, dx2 - dx1, dy2 - dy1, null, image)
            return result
        }

        private fun runPainters(
            x: Int,
            y: Int,
            width: Int,
            height: Int,
            shape: Shape?,
            source: Any?,
        ) {
            if (width <= 1 || height <= 1) return
            if (!isOpaqueSource(source)) return
            if (!painter.needsRepaint()) return
            val clip = shape ?: Rectangle(x, y, width, height)
            val copy = create() as Graphics2D
            try {
                copy.clip(clip)
                copy.transform = offsets.transform
                copy.translate(offsets.x, offsets.y)
                val target = (copy as? BackgroundGraphics)?.delegate ?: copy
                painter.paint(host, target)
            } finally {
                copy.dispose()
            }
        }

        private fun isOpaqueSource(source: Any?): Boolean = when (source) {
            is Color -> source.alpha == 255
            is BufferedImage -> !source.colorModel.hasAlpha()
            is VolatileImage -> source.transparency == Transparency.OPAQUE
            else -> false
        }
    }
}
