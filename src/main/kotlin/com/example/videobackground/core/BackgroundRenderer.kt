package com.example.videobackground.core

import com.example.videobackground.settings.FillMode
import com.intellij.openapi.diagnostic.Logger
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JComponent
import kotlin.math.roundToInt

data class RendererConfig(
    val fpsLimit: Int = FpsLimiter.DEFAULT_FPS_LIMIT,
    val opacity: Int = 20,
    val blurRadius: Int = 2,
    val darken: Int = 0,
    val fillMode: FillMode = FillMode.COVER,
)

internal data class RenderSignature(
    val config: RendererConfig,
    val width: Int,
    val height: Int,
)

class RenderTarget internal constructor(
    val host: JComponent,
    val painter: BackgroundPainter,
) {
    internal var lastRaw: BufferedImage? = null
    internal var lastSignature: RenderSignature? = null
    internal var sequence: Long = 0L
}

/**
 * Single-threaded renderer. It wakes up at `1000 / fpsLimit` milliseconds, takes the
 * newest frame from [FrameBuffer], prepares a window-sized frame (fill mode, blur,
 * darkening, opacity) and publishes it to each registered [BackgroundPainter].
 *
 * Only one renderer thread is ever created. All heavy image work happens here,
 * never on the EDT.
 */
class BackgroundRenderer(
    private val buffer: FrameBuffer<BufferedImage>,
    private val onDegradeRequested: () -> Unit = {},
    private val logger: Logger = Logger.getInstance(BackgroundRenderer::class.java),
) {
    private val scheduler = ScheduledThreadPoolExecutor(
        1,
        ThreadFactory { runnable ->
            Thread(runnable, "videobg-renderer").apply { isDaemon = true }
        },
    ).apply {
        removeOnCancelPolicy = true
        executeExistingDelayedTasksAfterShutdownPolicy = false
    }

    private val limiter = FpsLimiter(DEFAULT_CONFIG.fpsLimit)

    // Written by control tasks on the renderer thread, read by tick and config methods.
    @Volatile
    private var config: RendererConfig = DEFAULT_CONFIG

    private val targets = ArrayList<RenderTarget>()
    private var lastRaw: BufferedImage? = null
    private var scheduled: ScheduledFuture<*>? = null
    private var running = false
    @Volatile
    private var closed = false

    private val perfLock = Any()
    private val slowDetector = SlowFrameDetector()
    private val degradePending = AtomicBoolean(false)
    private var lastRecordedFrame: RenderedFrame? = null

    private val transparentImage = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)

    fun createTarget(host: JComponent): RenderTarget {
        val painter = BackgroundPainter(host) { frame, paintNanos ->
            onPaintCompleted(frame, paintNanos)
        }
        return RenderTarget(host, painter)
    }

    fun addTarget(target: RenderTarget) {
        submit {
            if (targets.none { it === target }) {
                targets.add(target)
            }
        }
    }

    fun removeTarget(target: RenderTarget) {
        submit {
            targets.remove(target)
            target.lastRaw = null
            target.lastSignature = null
            target.painter.clear()
        }
    }

    fun clearFrames() {
        submit { clearFramesInternal() }
    }

    fun updateConfig(newConfig: RendererConfig) {
        submit { applyConfig(newConfig) }
    }

    fun setRunning(shouldRun: Boolean) {
        submit {
            if (running == shouldRun) return@submit
            running = shouldRun
            if (shouldRun) limiter.reset()
            reschedule()
        }
    }

    /**
     * Resets slow-frame statistics and allows future degradation requests.
     */
    fun resetPerformance() {
        synchronized(perfLock) {
            slowDetector.reset()
            lastRecordedFrame = null
        }
        degradePending.set(false)
    }

    fun shutdown() {
        closed = true
        scheduled?.cancel(false)
        scheduled = null
        scheduler.shutdownNow()
        synchronized(perfLock) { slowDetector.reset() }
    }

    private fun submit(task: () -> Unit) {
        try {
            scheduler.execute {
                if (!closed) task()
            }
        } catch (_: RejectedExecutionException) {
            // Renderer is already shut down during disposal.
        }
    }

    private fun applyConfig(newConfig: RendererConfig) {
        val normalized = newConfig.copy(
            fpsLimit = newConfig.fpsLimit.coerceIn(FpsLimiter.MIN_FPS, FpsLimiter.MAX_FPS),
            opacity = newConfig.opacity.coerceIn(0, 100),
            blurRadius = newConfig.blurRadius.coerceIn(0, 20),
            darken = newConfig.darken.coerceIn(0, 100),
        )
        if (normalized == config) return
        val fpsChanged = normalized.fpsLimit != config.fpsLimit
        config = normalized
        if (fpsChanged) {
            limiter.updateFpsLimit(normalized.fpsLimit)
            synchronized(perfLock) { slowDetector.reset() }
            if (running) reschedule()
        }
    }

    private fun reschedule() {
        scheduled?.cancel(false)
        scheduled = null
        if (!closed && running) {
            scheduled = scheduler.scheduleAtFixedRate(
                { tick() },
                0L,
                limiter.intervalNanos,
                TimeUnit.NANOSECONDS,
            )
        }
    }

    private fun clearFramesInternal() {
        lastRaw = null
        buffer.clear()
        for (target in targets) {
            target.lastRaw = null
            target.lastSignature = null
            target.sequence++
            target.painter.clear()
        }
    }

    private fun tick() {
        if (closed || !running) return
        if (targets.isEmpty()) return

        val cfg = config
        val now = System.nanoTime()
        if (!limiter.shouldDraw(now)) return

        val freshRaw = buffer.pollLatest()
        if (freshRaw != null) {
            lastRaw = freshRaw
        }
        val raw = lastRaw ?: return

        val intervalNanos = limiter.intervalNanos
        for (target in targets) {
            if (!target.host.isDisplayable) continue
            val width = target.host.width
            val height = target.host.height
            if (width <= 0 || height <= 0) continue

            val signature = RenderSignature(cfg, width, height)
            val rawChanged = raw !== target.lastRaw
            if (!rawChanged && signature == target.lastSignature) continue

            val start = System.nanoTime()
            val image = renderFrame(raw, width, height, cfg)
            val prepareNanos = System.nanoTime() - start

            target.lastRaw = raw
            target.lastSignature = signature
            target.sequence++
            val frame = RenderedFrame(
                image = image,
                prepareNanos = prepareNanos,
                frameIntervalNanos = intervalNanos,
                sequence = target.sequence,
            )
            target.painter.publish(frame)
        }
    }

    private fun renderFrame(
        raw: BufferedImage,
        targetWidth: Int,
        targetHeight: Int,
        cfg: RendererConfig,
    ): BufferedImage {
        if (cfg.opacity <= 0) return transparentImage

        val canvas = BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_ARGB)
        val g = canvas.createGraphics()
        try {
            g.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR,
            )
            g.setRenderingHint(
                RenderingHints.KEY_RENDERING,
                RenderingHints.VALUE_RENDER_SPEED,
            )
            g.setRenderingHint(
                RenderingHints.KEY_ALPHA_INTERPOLATION,
                RenderingHints.VALUE_ALPHA_INTERPOLATION_SPEED,
            )
            val geometry = FillGeometry.compute(
                sourceWidth = raw.width,
                sourceHeight = raw.height,
                targetWidth = targetWidth,
                targetHeight = targetHeight,
                fillMode = cfg.fillMode,
            )
            g.drawImage(
                raw,
                geometry.offsetX.roundToInt(),
                geometry.offsetY.roundToInt(),
                geometry.drawWidth.roundToInt().coerceAtLeast(1),
                geometry.drawHeight.roundToInt().coerceAtLeast(1),
                null,
            )
        } finally {
            g.dispose()
        }

        var result = canvas
        if (cfg.blurRadius > 0) {
            result = BoxBlur.blur(result, cfg.blurRadius)
        }
        if (cfg.darken > 0 || cfg.opacity < 100) {
            result = PixelEffects.applyDarkenAndOpacity(result, cfg.darken, cfg.opacity)
        }
        return result
    }

    private fun onPaintCompleted(frame: RenderedFrame, paintNanos: Long) {
        if (closed) return
        var triggerDegrade = false
        synchronized(perfLock) {
            // IntelliJ invokes a background painter after every opaque fill of the frame.
            // Only the first paint of a given rendered frame counts as one frame sample so
            // that a single slow/redrawn frame cannot exhaust the consecutive-slow streak.
            if (!closed && frame !== lastRecordedFrame) {
                lastRecordedFrame = frame
                val totalDrawNanos = frame.prepareNanos + paintNanos
                triggerDegrade = slowDetector.record(totalDrawNanos, frame.frameIntervalNanos)
            }
        }
        if (triggerDegrade && degradePending.compareAndSet(false, true)) {
            try {
                onDegradeRequested()
            } catch (t: Throwable) {
                degradePending.set(false)
                logger.warn("Failed to request video background degradation", t)
            }
        }
    }

    companion object {
        private val DEFAULT_CONFIG = RendererConfig()
    }
}
