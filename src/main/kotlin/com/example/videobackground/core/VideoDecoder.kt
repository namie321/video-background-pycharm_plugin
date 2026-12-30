package com.example.videobackground.core

import com.intellij.openapi.diagnostic.Logger
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_ABGR
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Java2DFrameConverter
import java.awt.AlphaComposite
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.ComponentSampleModel
import java.awt.image.DataBufferByte
import java.awt.image.DataBufferInt
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal interface FrameSource : AutoCloseable {
    val width: Int
    val height: Int
    val frameRate: Double

    /**
     * Requests that decoded frames fit inside the given bounds (never upscaled).
     * Implementations may perform the scaling natively.
     */
    fun updateMaxSize(maxWidth: Int?, maxHeight: Int?) {}

    /**
     * Decodes the next frame and returns a snapshot owned by the caller. Implementations
     * must not return a buffer that is reused by the next [grabImage] call.
     */
    fun grabImage(): BufferedImage?
    override fun close()
}

private class FFmpegFrameSource(
    private val grabber: FFmpegFrameGrabber,
    private val converter: Java2DFrameConverter = Java2DFrameConverter(),
) : FrameSource {
    override val width: Int = grabber.imageWidth
    override val height: Int = grabber.imageHeight
    override val frameRate: Double get() = grabber.frameRate

    private var outputWidth = width
    private var outputHeight = height

    override fun updateMaxSize(maxWidth: Int?, maxHeight: Int?) {
        val fitted = FillGeometry.fitWithin(width, height, maxWidth, maxHeight)
        if (fitted.width == outputWidth && fitted.height == outputHeight) return
        outputWidth = fitted.width
        outputHeight = fitted.height
        // FFmpegFrameGrabber copies the decoded frame into its RGB frame through swscale
        // using imageWidth/imageHeight; setting them after start() avoids the input
        // "video_size" option and makes the native scaler produce the target size.
        grabber.setImageWidth(fitted.width)
        grabber.setImageHeight(fitted.height)
    }

    override fun grabImage(): BufferedImage? {
        while (true) {
            val frame = grabber.grabImage() ?: return null
            val image = try {
                converter.getBufferedImage(frame)
            } finally {
                try {
                    frame.close()
                } catch (_: Throwable) {
                    // Ignore native frame cleanup errors.
                }
            }
            if (image != null) return snapshot(image)
        }
    }

    override fun close() = releaseGrabber(grabber)

    /**
     * [Java2DFrameConverter] reuses its internal image, so decoded frames must be copied
     * before they are handed to another thread. Opaque frames are normalized to
     * `TYPE_INT_RGB` and frames with alpha to `TYPE_INT_ARGB` so the renderer can read
     * their pixels directly without another conversion.
     */
    private fun snapshot(image: BufferedImage): BufferedImage {
        val width = image.width
        val height = image.height
        return when (image.type) {
            BufferedImage.TYPE_INT_RGB -> copyIntImage(image, width, height, BufferedImage.TYPE_INT_RGB)
            BufferedImage.TYPE_INT_ARGB -> copyIntImage(image, width, height, BufferedImage.TYPE_INT_ARGB)
            BufferedImage.TYPE_3BYTE_BGR -> convertByteImage(
                image = image,
                width = width,
                height = height,
                destinationType = BufferedImage.TYPE_INT_RGB,
                expectedPixelStride = 3,
                hasAlpha = false,
            )
            BufferedImage.TYPE_4BYTE_ABGR -> convertByteImage(
                image = image,
                width = width,
                height = height,
                destinationType = BufferedImage.TYPE_INT_ARGB,
                expectedPixelStride = 4,
                hasAlpha = true,
            )
            else -> convertViaRgb(
                image = image,
                width = width,
                height = height,
                destinationType = if (image.colorModel.hasAlpha()) {
                    BufferedImage.TYPE_INT_ARGB
                } else {
                    BufferedImage.TYPE_INT_RGB
                },
            )
        }
    }

    private fun copyIntImage(
        image: BufferedImage,
        width: Int,
        height: Int,
        destinationType: Int,
    ): BufferedImage {
        val copy = BufferedImage(width, height, destinationType)
        val source = image.raster.dataBuffer as? DataBufferInt
        val destination = copy.raster.dataBuffer as DataBufferInt
        val count = width * height
        if (source != null && source.offset == 0 && destination.offset == 0 && source.data.size >= count) {
            System.arraycopy(source.data, 0, destination.data, 0, count)
            return copy
        }
        return convertViaRgb(image, width, height, destinationType)
    }

    private fun convertByteImage(
        image: BufferedImage,
        width: Int,
        height: Int,
        destinationType: Int,
        expectedPixelStride: Int,
        hasAlpha: Boolean,
    ): BufferedImage {
        val raster = image.raster
        val buffer = raster.dataBuffer as? DataBufferByte
        val sampleModel = raster.sampleModel as? ComponentSampleModel
        if (buffer == null || sampleModel == null ||
            sampleModel.pixelStride != expectedPixelStride ||
            sampleModel.scanlineStride < width * expectedPixelStride
        ) {
            return convertViaRgb(image, width, height, destinationType)
        }
        val copy = BufferedImage(width, height, destinationType)
        val destination = (copy.raster.dataBuffer as DataBufferInt).data
        val source = buffer.data
        val base = buffer.offset
        val stride = sampleModel.scanlineStride
        val pixelStride = sampleModel.pixelStride
        for (y in 0 until height) {
            var si = base + y * stride
            var di = y * width
            val end = di + width
            if (hasAlpha) {
                while (di < end) {
                    val a = source[si].toInt() and 0xFF
                    val b = source[si + 1].toInt() and 0xFF
                    val g = source[si + 2].toInt() and 0xFF
                    val r = source[si + 3].toInt() and 0xFF
                    destination[di++] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    si += pixelStride
                }
            } else {
                while (di < end) {
                    val b = source[si].toInt() and 0xFF
                    val g = source[si + 1].toInt() and 0xFF
                    val r = source[si + 2].toInt() and 0xFF
                    destination[di++] = (r shl 16) or (g shl 8) or b
                    si += pixelStride
                }
            }
        }
        return copy
    }

    private fun convertViaRgb(
        image: BufferedImage,
        width: Int,
        height: Int,
        destinationType: Int,
    ): BufferedImage {
        val copy = BufferedImage(width, height, destinationType)
        val pixels = IntArray(width * height)
        image.getRGB(0, 0, width, height, pixels, 0, width)
        copy.setRGB(0, 0, width, height, pixels, 0, width)
        return copy
    }
}

/**
 * Single-threaded FFmpeg/JavaCV decoder.
 *
 * Frames are decoded off the EDT, downscaled to the requested decoding resolution
 * (never upscaled) and offered to [FrameBuffer] with non-blocking overwrite-oldest
 * semantics. While paused, the decoder waits without consulting FFmpeg.
 */
class VideoDecoder(
    private val buffer: FrameBuffer<BufferedImage>,
    private val logger: Logger = Logger.getInstance(VideoDecoder::class.java),
    private val onSourceOpened: (path: String, width: Int, height: Int) -> Unit = { _, _, _ -> },
    private val threadFactory: (Runnable) -> Thread = { runnable ->
        Thread(runnable, "videobg-decoder").apply { isDaemon = true }
    },
) : AutoCloseable {
    data class DecoderConfig(
        val videoPath: String,
        val maxWidth: Int?,
        val maxHeight: Int?,
    )

    private val lock = Object()
    private var config: DecoderConfig? = null
    private var paused = false
    private var closed = false
    private var epoch = 0L

    @Volatile
    private var throttleFactor: Double = 1.0

    @Volatile
    private var estimatedDecodeCpuNanos: Long = 0L

    @Volatile
    private var sourceFrameIntervalNanos: Long = DEFAULT_FRAME_INTERVAL_NANOS

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        threadFactory(runnable)
    }

    /**
     * Estimated CPU time spent decoding so far, including FFmpeg's native decode threads.
     * The CPU budget uses this instead of the decoder Java thread's own CPU time.
     */
    fun estimatedCpuNanos(): Long = estimatedDecodeCpuNanos

    /**
     * Frame interval of the currently opened source, used to judge whether a rendered
     * frame is actually late relative to the source and configured FPS limit.
     */
    fun currentFrameIntervalNanos(): Long = sourceFrameIntervalNanos

    init {
        executor.execute { decodeLoop() }
    }

    /**
     * Starts decoding [videoPath] or updates the source/resolution of a running decoder.
     */
    fun configure(videoPath: String, maxWidth: Int?, maxHeight: Int?) {
        if (videoPath.isBlank()) {
            stop()
            return
        }
        synchronized(lock) {
            if (closed) return
            config = DecoderConfig(videoPath, maxWidth, maxHeight)
            epoch++
            lock.notifyAll()
        }
    }

    fun setPaused(value: Boolean) {
        synchronized(lock) {
            if (paused == value) return
            paused = value
            lock.notifyAll()
        }
    }

    /**
     * Slows the decoding pace when the renderer is already throttled by the adaptive CPU
     * budget, so decoding does not keep burning CPU for frames that would be dropped.
     */
    fun setThrottleFactor(factor: Double) {
        throttleFactor = factor.coerceIn(1.0, 4.0)
    }

    fun stop() {
        synchronized(lock) {
            config = null
            epoch++
            lock.notifyAll()
        }
        buffer.clear()
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            config = null
            lock.notifyAll()
        }
        executor.shutdownNow()
        buffer.clear()
    }

    private fun decodeLoop() {
        var source: FrameSource? = null
        var sourcePath: String? = null
        var framesDecoded = 0
        var frameRate = DEFAULT_FRAME_RATE
        var maxSizeApplied = false
        var appliedMaxWidth: Int? = null
        var appliedMaxHeight: Int? = null
        var paceDeadlineNanos = 0L

        fun releaseActiveSource() {
            releaseSource(source)
            source = null
            sourcePath = null
            framesDecoded = 0
            maxSizeApplied = false
            appliedMaxWidth = null
            appliedMaxHeight = null
            paceDeadlineNanos = 0L
        }

        try {
            while (true) {
                var waitedForResume = false
                val snapshot = synchronized(lock) {
                    while (!closed && (config == null || paused)) {
                        if (paused) waitedForResume = true
                        lock.wait()
                    }
                    if (closed) return
                    val cfg = config ?: return
                    cfg to epoch
                }
                val cfg = snapshot.first
                val currentEpoch = snapshot.second
                if (waitedForResume) paceDeadlineNanos = 0L

                if (source != null && sourcePath != cfg.videoPath) {
                    releaseActiveSource()
                }

                if (source == null) {
                    try {
                        val opened = openSource(cfg.videoPath)
                        source = opened
                        sourcePath = cfg.videoPath
                        framesDecoded = 0
                        frameRate = opened.frameRate
                            .takeIf { it.isFinite() && it in 1.0..MAX_SOURCE_FPS }
                            ?: DEFAULT_FRAME_RATE
                        sourceFrameIntervalNanos = (NANOS_PER_SECOND / frameRate)
                            .toLong()
                            .coerceAtLeast(1_000_000L)
                        paceDeadlineNanos = 0L
                        appliedMaxWidth = cfg.maxWidth
                        appliedMaxHeight = cfg.maxHeight
                        maxSizeApplied = true
                        opened.updateMaxSize(cfg.maxWidth, cfg.maxHeight)
                        logger.info(
                            "Video background decoder opened '${cfg.videoPath}' " +
                                "(${opened.width}x${opened.height}, fps=$frameRate)",
                        )
                        notifySourceOpened(cfg.videoPath, opened.width, opened.height)
                    } catch (t: Throwable) {
                        if (t is InterruptedException || closed) break
                        logger.warn("Cannot open video background source '${cfg.videoPath}': ${t.message}", t)
                        releaseActiveSource()
                        waitForConfigChange(currentEpoch)
                        continue
                    }
                }

                val activeSource = source ?: continue
                if (!maxSizeApplied || appliedMaxWidth != cfg.maxWidth || appliedMaxHeight != cfg.maxHeight) {
                    try {
                        activeSource.updateMaxSize(cfg.maxWidth, cfg.maxHeight)
                        appliedMaxWidth = cfg.maxWidth
                        appliedMaxHeight = cfg.maxHeight
                        maxSizeApplied = true
                    } catch (t: Throwable) {
                        if (t is InterruptedException) break
                        logger.warn(
                            "Cannot update video background decode size for '${cfg.videoPath}': ${t.message}",
                            t,
                        )
                        releaseActiveSource()
                        waitForConfigChange(currentEpoch)
                        continue
                    }
                }

                val ready = synchronized(lock) {
                    !closed && !paused && config != null && config!!.videoPath == cfg.videoPath
                }
                if (!ready) {
                    paceDeadlineNanos = 0L
                    continue
                }

                if (paceDeadlineNanos != 0L) {
                    waitUntil(paceDeadlineNanos, cfg.videoPath)
                    val stillReady = synchronized(lock) {
                        !closed && !paused && config != null && config!!.videoPath == cfg.videoPath
                    }
                    if (!stillReady) {
                        paceDeadlineNanos = 0L
                        continue
                    }
                }

                val frameStartNanos = System.nanoTime()
                if (paceDeadlineNanos == 0L) {
                    paceDeadlineNanos = frameStartNanos
                }

                val rawImage: BufferedImage? = try {
                    activeSource.grabImage()
                } catch (t: Throwable) {
                    if (t is InterruptedException) break
                    logger.warn("Video background decode error for '${cfg.videoPath}': ${t.message}", t)
                    releaseActiveSource()
                    waitForConfigChange(currentEpoch)
                    continue
                }

                if (rawImage == null) {
                    val hadFrames = framesDecoded > 0
                    val decodedCount = framesDecoded
                    releaseActiveSource()

                    if (!hadFrames) {
                        logger.warn("Video background source produced no image frames: '${cfg.videoPath}'")
                        waitForConfigChangeOrTimeout(currentEpoch, NO_FRAMES_RETRY_DELAY_MS)
                    } else if (decodedCount <= 1) {
                        // Still image: reload slowly to keep CPU usage close to zero.
                        waitForConfigChangeOrTimeout(currentEpoch, STILL_IMAGE_RELOAD_DELAY_MS)
                    }
                    continue
                }

                try {
                    framesDecoded++
                    val image = convertAndFit(rawImage, cfg.maxWidth, cfg.maxHeight)
                    if (image != null) {
                        synchronized(lock) {
                            val current = config
                            if (!closed && current != null && current.videoPath == cfg.videoPath) {
                                buffer.offer(image)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    logger.warn("Video background frame conversion failed: ${t.message}", t)
                }

                val afterWorkNanos = System.nanoTime()
                val frameWorkNanos = (afterWorkNanos - frameStartNanos).coerceAtLeast(0L)
                // FFmpeg's native worker threads can decode ahead while this thread waits
                // for the next paced frame, so the grab call duration alone underestimates
                // their CPU use. Use the larger of the measured multi-threaded work and a
                // conservative per-source-pixel estimate calibrated on 1080p H.264.
                val frameCpuNanos = if (activeSource is FFmpegFrameSource) {
                    val pixelEstimate = activeSource.width.toLong() *
                        activeSource.height.toLong() *
                        DECODE_NANOS_PER_PIXEL
                    maxOf(frameWorkNanos * FFMPEG_DECODE_THREADS, pixelEstimate)
                } else {
                    frameWorkNanos
                }
                estimatedDecodeCpuNanos += frameCpuNanos
                val baseIntervalNanos = (NANOS_PER_SECOND / frameRate.coerceIn(1.0, MAX_SOURCE_FPS))
                    .toLong()
                    .coerceAtLeast(1_000_000L)
                val intervalNanos = (baseIntervalNanos * throttleFactor).toLong()
                    .coerceAtLeast(1_000_000L)
                paceDeadlineNanos = maxOf(paceDeadlineNanos + intervalNanos, afterWorkNanos)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (t: Throwable) {
            if (!closed) {
                logger.error("Video background decoder loop failed", t)
            }
        } finally {
            releaseSource(source)
            if (source != null && sourcePath != null) {
                logger.info("Video background decoder stopped for '$sourcePath'")
            }
        }
    }

    private fun openSource(path: String): FrameSource {
        if (path.substringAfterLast('.', "").equals("webp", ignoreCase = true)) {
            try {
                AnimatedWebPSource.open(path)?.let { return it }
            } catch (t: InterruptedException) {
                throw t
            } catch (t: Throwable) {
                logger.warn("Cannot open animated WebP source '${path}': ${t.message}", t)
            }
        }
        return FFmpegFrameSource(openGrabber(path))
    }

    private fun openGrabber(path: String): FFmpegFrameGrabber {
        val first = newGrabber(path)
        try {
            first.start()
            return first
        } catch (firstError: Throwable) {
            releaseGrabber(first)
            val fallback = fallbackFormat(path) ?: throw firstError
            val second = newGrabber(path, fallback)
            try {
                second.start()
                return second
            } catch (secondError: Throwable) {
                releaseGrabber(second)
                secondError.addSuppressed(firstError)
                throw secondError
            }
        }
    }

    private fun newGrabber(path: String, format: String? = null): FFmpegFrameGrabber {
        val grabber = FFmpegFrameGrabber(path)
        if (format != null) grabber.format = format
        // Allow a small bounded number of native FFmpeg decode threads so high-bitrate
        // 1080p+ sources keep up with their frame rate. The decoder reports an estimate of
        // their CPU time to the adaptive budget via estimatedCpuNanos().
        grabber.setVideoOption("threads", FFMPEG_DECODE_THREADS.toString())
        if (preservesAlpha(path)) {
            // Image formats may contain transparency; ABGR matches Java2DFrameConverter's
            // 4-byte layout and keeps the alpha channel intact.
            grabber.pixelFormat = AV_PIX_FMT_ABGR
        }
        return grabber
    }

    private fun preservesAlpha(path: String): Boolean {
        val extension = path.substringAfterLast('.', "").lowercase()
        return extension in ALPHA_IMAGE_EXTENSIONS
    }

    private fun fallbackFormat(path: String): String? {
        val extension = path.substringAfterLast('.', "").lowercase()
        return when (extension) {
            "png" -> "png_pipe"
            "webp" -> "webp_pipe"
            "apng" -> "apng"
            "avif" -> "mov"
            else -> null
        }
    }

    private fun convertAndFit(
        raw: BufferedImage,
        maxWidth: Int?,
        maxHeight: Int?,
    ): BufferedImage? {
        val sourceWidth = raw.width
        val sourceHeight = raw.height
        if (sourceWidth <= 0 || sourceHeight <= 0) return null

        val size = FillGeometry.fitWithin(sourceWidth, sourceHeight, maxWidth, maxHeight)
        // Sources scale natively (FFmpeg swscale) or while composing (animated WebP),
        // so the common case needs no additional Java-side copy or rescale.
        if (size.width == sourceWidth && size.height == sourceHeight) {
            return raw
        }

        val result = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB)
        val g = result.createGraphics()
        try {
            g.composite = AlphaComposite.Src
            g.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR,
            )
            g.setRenderingHint(
                RenderingHints.KEY_RENDERING,
                RenderingHints.VALUE_RENDER_SPEED,
            )
            g.drawImage(raw, 0, 0, size.width, size.height, null)
        } finally {
            g.dispose()
        }
        return result
    }

    private fun waitUntil(deadlineNanos: Long, path: String) {
        synchronized(lock) {
            while (!closed && !paused && config != null && config!!.videoPath == path) {
                val remaining = deadlineNanos - System.nanoTime()
                if (remaining <= 0) break
                val millis = remaining / 1_000_000
                val nanos = (remaining % 1_000_000).toInt()
                lock.wait(millis, nanos)
            }
        }
    }

    private fun waitForConfigChange(failedEpoch: Long) {
        synchronized(lock) {
            while (!closed && config != null && epoch == failedEpoch) {
                lock.wait()
            }
        }
    }

    private fun waitForConfigChangeOrTimeout(failedEpoch: Long, delayMs: Long) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMs)
        synchronized(lock) {
            while (!closed && config != null && epoch == failedEpoch) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) break
                val millis = remaining / 1_000_000
                val nanos = (remaining % 1_000_000).toInt()
                lock.wait(millis, nanos)
            }
        }
    }

    private fun notifySourceOpened(path: String, width: Int, height: Int) {
        try {
            onSourceOpened(path, width, height)
        } catch (t: Throwable) {
            logger.warn("Video background source-open callback failed for '$path': ${t.message}", t)
        }
    }

    private fun releaseSource(source: FrameSource?) {
        if (source == null) return
        try {
            source.close()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private val ALPHA_IMAGE_EXTENSIONS = setOf("webp", "apng", "avif", "png")
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val FFMPEG_DECODE_THREADS = 2
        private const val DECODE_NANOS_PER_PIXEL = 14L
        private const val DEFAULT_FRAME_RATE = 24.0
        private const val DEFAULT_FRAME_INTERVAL_NANOS = 1_000_000_000L / 24L
        private const val MAX_SOURCE_FPS = 240.0
        private const val NO_FRAMES_RETRY_DELAY_MS = 1_000L
        private const val STILL_IMAGE_RELOAD_DELAY_MS = 750L
    }
}

private fun releaseGrabber(grabber: FFmpegFrameGrabber?) {
    if (grabber == null) return
    try {
        grabber.stop()
    } catch (_: Throwable) {
    }
    try {
        grabber.release()
    } catch (_: Throwable) {
    }
}
