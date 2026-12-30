package com.example.videobackground.core

import com.example.videobackground.settings.FillMode
import com.intellij.openapi.diagnostic.Logger
import java.awt.image.BufferedImage
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.swing.JComponent
import javax.swing.UIManager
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
    val backgroundColor: Int,
)

internal class TargetImagePool {
    private val entries = ArrayList<PooledImage>(MAX_ENTRIES)

    /**
     * Must be called while holding the target's painter frame lock, which serializes
     * reuse checks with EDT pinning and publication.
     */
    fun acquire(width: Int, height: Int): PooledImage {
        entries.removeAll { it.width != width || it.height != height }
        val reusable = entries.firstOrNull { !it.published && !it.isPinned() }
        if (reusable != null) return reusable
        val created = PooledImage(width, height)
        if (entries.size < MAX_ENTRIES) entries.add(created)
        return created
    }

    fun clear() {
        entries.clear()
    }

    companion object {
        private const val MAX_ENTRIES = 4
    }
}

class RenderTarget internal constructor(
    val host: JComponent,
    val painter: BackgroundPainter,
    initialBackgroundColor: Int,
) {
    @Volatile
    internal var backgroundColor: Int = initialBackgroundColor

    internal var lastRaw: BufferedImage? = null
    internal var lastSignature: RenderSignature? = null
    internal var sequence: Long = 0L
    internal val imagePool = TargetImagePool()

}

private class PreparedImage(
    val image: BufferedImage,
    val pooled: PooledImage?,
)

/**
 * Single-threaded renderer. It self-schedules ticks at `1000 / fpsLimit` milliseconds,
 * takes the newest frame from [FrameBuffer], composes fill mode, scaling, blur, darkening
 * and opacity at the exact full host resolution, and publishes the result to each
 * registered [BackgroundPainter], which paints it 1:1 as an opaque image.
 *
 * Only one renderer thread is ever created. All heavy image work happens here,
 * never on the EDT.
 *
 * An adaptive CPU controller measures the CPU time of the plugin's threads (including
 * native decode threads and paint time). If usage exceeds the configured budget
 * (20% of total machine capacity), the output and decode frame rate is throttled.
 * Visual resolution is never reduced.
 */
class BackgroundRenderer(
    private val buffer: FrameBuffer<BufferedImage>,
    private val onDegradeRequested: () -> Unit = {},
    private val logger: Logger = Logger.getInstance(BackgroundRenderer::class.java),
    private val threadFactory: (Runnable) -> Thread = { runnable ->
        Thread(runnable, "videobg-renderer").apply { isDaemon = true }
    },
    private val cpuTimeNanos: () -> Long = { -1L },
    private val sourceIntervalNanos: () -> Long = { 0L },
    private val onThrottleFactorChanged: (Double) -> Unit = {},
) {
    private val scheduler = ScheduledThreadPoolExecutor(
        1,
        ThreadFactory { runnable -> threadFactory(runnable) },
    ).apply {
        removeOnCancelPolicy = true
        executeExistingDelayedTasksAfterShutdownPolicy = false
    }

    private val limiter = FpsLimiter(DEFAULT_CONFIG.fpsLimit)
    private val composer = FrameComposerWorkspace()
    private val cpuController = CpuBudgetController()
    private val paintNanosAccumulator = AtomicLong(0L)

    // Written by control tasks on the renderer thread, read by tick and config methods.
    @Volatile
    private var config: RendererConfig = DEFAULT_CONFIG

    private val targets = ArrayList<RenderTarget>()
    private var lastRaw: BufferedImage? = null
    @Volatile
    private var scheduled: ScheduledFuture<*>? = null
    private var running = false
    @Volatile
    private var closed = false

    private var nextFrameDeadlineNanos = 0L
    private var samplingInitialized = false
    private var sampleBaselineWallNanos = 0L
    private var sampleBaselineCpuNanos = -1L
    private var sampleBaselineSelfWorkNanos = 0L
    private var selfWorkNanos = 0L
    @Volatile
    private var adaptiveResetPending = false

    private val perfLock = Any()
    private val slowDetector = SlowFrameDetector()
    private val degradePending = AtomicBoolean(false)
    private var lastRecordedFrame: RenderedFrame? = null

    private val transparentImage = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)

    fun createTarget(host: JComponent): RenderTarget {
        val painter = BackgroundPainter(
            host = host,
            onPainted = { frame, paintNanos -> onPaintCompleted(frame, paintNanos) },
        )
        return RenderTarget(host, painter, backgroundColorOf(host))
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
            target.painter.withFrameLock { target.imagePool.clear() }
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
            if (shouldRun) {
                limiter.reset()
                resetAdaptiveState()
            }
            reschedule()
        }
    }

    /**
     * Resets slow-frame statistics and allows future degradation requests.
     * Adaptive CPU settings are reset on the renderer thread before the next sample.
     */
    fun resetPerformance() {
        synchronized(perfLock) {
            slowDetector.reset()
            lastRecordedFrame = null
        }
        degradePending.set(false)
        adaptiveResetPending = true
        paintNanosAccumulator.set(0L)
    }

    /**
     * Raises the frame-rate throttle by one step when sustained slow frames are detected.
     * Resolution stays unchanged.
     */
    fun forceFrameRateDegrade() {
        submit {
            degradePending.set(false)
            synchronized(perfLock) { slowDetector.reset() }
            if (cpuController.forceThrottleStep()) {
                val current = cpuController.settings
                logger.info(
                    "Video background sustained slow frames: lowering frame rate, " +
                        "throttle=${current.throttleFactor}",
                )
                notifyAdaptiveSettings(current)
            }
        }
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
        resetAdaptiveState()
        if (fpsChanged) {
            limiter.updateFpsLimit(normalized.fpsLimit)
            synchronized(perfLock) { slowDetector.reset() }
            if (running) reschedule()
        }
    }

    private fun resetAdaptiveState() {
        cpuController.reset()
        samplingInitialized = false
        sampleBaselineCpuNanos = -1L
        adaptiveResetPending = false
        paintNanosAccumulator.set(0L)
        notifyAdaptiveSettings(cpuController.settings)
    }

    private fun notifyAdaptiveSettings(settings: AdaptiveRenderSettings) {
        try {
            onThrottleFactorChanged(settings.throttleFactor)
        } catch (t: Throwable) {
            logger.warn("Failed to notify adaptive render settings", t)
        }
    }

    private fun reschedule() {
        scheduled?.cancel(false)
        scheduled = null
        nextFrameDeadlineNanos = System.nanoTime()
        if (!closed && running) {
            scheduleNext(0L)
        }
    }

    private fun scheduleNext(delayNanos: Long) {
        if (closed || !running) return
        try {
            scheduled = scheduler.schedule(
                { tick() },
                delayNanos.coerceAtLeast(0L),
                TimeUnit.NANOSECONDS,
            )
        } catch (_: RejectedExecutionException) {
            scheduled = null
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
        val tickStart = System.nanoTime()
        try {
            maybeSampleCpu(tickStart)

            if (targets.isNotEmpty()) {
                val freshRaw = buffer.pollLatest()
                if (freshRaw != null) {
                    lastRaw = freshRaw
                }
                val raw = lastRaw
                if (raw != null) {
                    val cfg = config
                    val adaptive = cpuController.settings
                    val frameIntervalNanos = frameBudgetNanos(adaptive)
                    for (target in targets) {
                        if (!target.host.isDisplayable) continue
                        val width = target.host.width
                        val height = target.host.height
                        if (width <= 0 || height <= 0) continue

                        val size = RenderSizing.outputSize(width, height)
                        val backgroundColor = target.backgroundColor and 0xFFFFFF
                        val signature = RenderSignature(
                            config = cfg,
                            width = size.width,
                            height = size.height,
                            backgroundColor = backgroundColor,
                        )
                        val rawChanged = raw !== target.lastRaw
                        if (!rawChanged && signature == target.lastSignature) continue

                        val start = System.nanoTime()
                        val prepared = renderFrame(raw, size, cfg, backgroundColor, target)
                        val prepareNanos = System.nanoTime() - start
                        selfWorkNanos += prepareNanos

                        target.lastRaw = raw
                        target.lastSignature = signature
                        target.sequence++
                        val transparent = prepared.image === transparentImage
                        val frame = RenderedFrame(
                            image = prepared.image,
                            prepareNanos = prepareNanos,
                            frameIntervalNanos = frameIntervalNanos,
                            sequence = target.sequence,
                            targetWidth = if (transparent) 1 else size.width,
                            targetHeight = if (transparent) 1 else size.height,
                        )
                        frame.pooled = prepared.pooled
                        target.painter.publish(frame)
                    }
                }
            }
        } catch (t: Throwable) {
            logger.warn("Video background render tick failed", t)
        } finally {
            if (!closed && running) {
                val after = System.nanoTime()
                val interval = effectiveIntervalNanos(cpuController.settings)
                val nextDeadline = nextFrameDeadlineNanos + interval
                // When rendering or a long pause overran one or more frame slots, skip
                // the missed slots instead of firing catch-up ticks back to back.
                nextFrameDeadlineNanos = if (nextDeadline <= after) after + interval else nextDeadline
                scheduleNext(nextFrameDeadlineNanos - after)
            }
        }
    }

    private fun effectiveIntervalNanos(adaptive: AdaptiveRenderSettings): Long {
        val base = limiter.intervalNanos.toDouble()
        return (base * adaptive.throttleFactor.coerceAtLeast(1.0))
            .toLong()
            .coerceAtLeast(1_000_000L)
    }

    /**
     * Minimum time a frame is expected to take before it counts as slow: the longer of
     * the configured tick interval and the source frame interval, both scaled by the
     * current throttle. This prevents a high fps limit from treating an ordinary 30 fps
     * source frame as perpetually late.
     */
    private fun frameBudgetNanos(adaptive: AdaptiveRenderSettings): Long {
        val throttle = adaptive.throttleFactor.coerceAtLeast(1.0)
        val tickBase = limiter.intervalNanos.toDouble()
        val sourceBase = sourceIntervalNanos().coerceAtLeast(0L).toDouble()
        return (maxOf(tickBase, sourceBase) * throttle)
            .toLong()
            .coerceAtLeast(1_000_000L)
    }

    private fun maybeSampleCpu(nowNanos: Long) {
        if (adaptiveResetPending) {
            adaptiveResetPending = false
            resetAdaptiveState()
        }

        val cpuNow = cpuTimeNanos()
        if (!samplingInitialized) {
            sampleBaselineWallNanos = nowNanos
            sampleBaselineCpuNanos = cpuNow
            sampleBaselineSelfWorkNanos = selfWorkNanos
            samplingInitialized = true
            paintNanosAccumulator.set(0L)
            return
        }

        val elapsed = nowNanos - sampleBaselineWallNanos
        if (elapsed < CPU_SAMPLE_WINDOW_NANOS) return

        val paintNanos = paintNanosAccumulator.getAndSet(0L)
        val workerCpuDelta = if (cpuNow >= 0 && sampleBaselineCpuNanos >= 0) {
            (cpuNow - sampleBaselineCpuNanos).coerceAtLeast(0L)
        } else {
            (selfWorkNanos - sampleBaselineSelfWorkNanos).coerceAtLeast(0L)
        }
        sampleBaselineWallNanos = nowNanos
        sampleBaselineCpuNanos = cpuNow
        sampleBaselineSelfWorkNanos = selfWorkNanos

        val previous = cpuController.settings
        val changed = cpuController.onSample(workerCpuDelta + paintNanos, elapsed)
        if (changed) {
            val current = cpuController.settings
            val percent = (cpuController.lastCpuFraction * 1000.0).roundToInt() / 10.0
            logger.info(
                "Video background adaptive render settings: throttle=${current.throttleFactor}, " +
                    "measured CPU=$percent% (previous throttle=${previous.throttleFactor})",
            )
            notifyAdaptiveSettings(current)
        }
    }

    private fun renderFrame(
        raw: BufferedImage,
        size: PixelSize,
        cfg: RendererConfig,
        backgroundColor: Int,
        target: RenderTarget,
    ): PreparedImage {
        if (cfg.opacity <= 0) return PreparedImage(transparentImage, null)

        val pooled = target.painter.withFrameLock {
            target.imagePool.acquire(size.width, size.height)
        }
        composer.compose(
            source = raw,
            destination = pooled.image,
            fillMode = cfg.fillMode,
            darkenPercent = cfg.darken,
            opacityPercent = cfg.opacity,
            backgroundColor = backgroundColor,
            blurRadius = cfg.blurRadius,
        )
        return PreparedImage(pooled.image, pooled)
    }

    private fun onPaintCompleted(frame: RenderedFrame, paintNanos: Long) {
        if (closed) return
        paintNanosAccumulator.addAndGet(paintNanos.coerceAtLeast(0L))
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
        private const val CPU_SAMPLE_WINDOW_NANOS = 500_000_000L

        private fun backgroundColorOf(host: JComponent): Int {
            val hostBackground = runCatching { host.background }.getOrNull()
            if (hostBackground != null && hostBackground.alpha == 255) {
                return hostBackground.rgb and 0xFFFFFF
            }
            val panelBackground = UIManager.getColor("Panel.background")
                ?: UIManager.getColor("control")
            if (panelBackground != null && panelBackground.alpha == 255) {
                return panelBackground.rgb and 0xFFFFFF
            }
            return 0x2B2D30
        }
    }
}
