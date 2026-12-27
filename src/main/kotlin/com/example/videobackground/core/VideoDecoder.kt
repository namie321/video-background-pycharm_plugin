package com.example.videobackground.core

import com.intellij.openapi.diagnostic.Logger
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Frame
import org.bytedeco.javacv.Java2DFrameConverter
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "videobg-decoder").apply { isDaemon = true }
    }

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

    /**
     * Changes only the decoding resolution cap without restarting the file.
     */
    fun updateResolution(maxWidth: Int?, maxHeight: Int?) {
        synchronized(lock) {
            val current = config ?: return
            if (current.maxWidth == maxWidth && current.maxHeight == maxHeight) return
            config = current.copy(maxWidth = maxWidth, maxHeight = maxHeight)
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
        val converter = Java2DFrameConverter()
        var grabber: FFmpegFrameGrabber? = null
        var grabberPath: String? = null
        var framesDecoded = 0
        var frameRate = DEFAULT_FRAME_RATE

        try {
            while (true) {
                val snapshot = synchronized(lock) {
                    while (!closed && (config == null || paused)) {
                        lock.wait()
                    }
                    if (closed) return
                    val cfg = config ?: return
                    cfg to epoch
                }
                val cfg = snapshot.first
                val currentEpoch = snapshot.second

                if (grabber != null && grabberPath != cfg.videoPath) {
                    releaseGrabber(grabber)
                    grabber = null
                    grabberPath = null
                    framesDecoded = 0
                }

                if (grabber == null) {
                    try {
                        val opened = openGrabber(cfg.videoPath)
                        grabber = opened
                        grabberPath = cfg.videoPath
                        framesDecoded = 0
                        frameRate = opened.frameRate
                            .takeIf { it.isFinite() && it in 1.0..MAX_SOURCE_FPS }
                            ?: DEFAULT_FRAME_RATE
                        logger.info(
                            "Video background decoder opened '${cfg.videoPath}' " +
                                "(${opened.imageWidth}x${opened.imageHeight}, fps=$frameRate)",
                        )
                    } catch (t: Throwable) {
                        if (t is InterruptedException || closed) break
                        logger.warn("Cannot open video background source '${cfg.videoPath}': ${t.message}", t)
                        grabber = null
                        grabberPath = null
                        waitForConfigChange(currentEpoch)
                        continue
                    }
                }

                val activeGrabber = grabber ?: continue
                val ready = synchronized(lock) {
                    !closed && !paused && config != null && config!!.videoPath == cfg.videoPath
                }
                if (!ready) continue

                val frame: Frame? = try {
                    activeGrabber.grabImage()
                } catch (t: Throwable) {
                    if (t is InterruptedException) break
                    logger.warn("Video background decode error for '${cfg.videoPath}': ${t.message}", t)
                    releaseGrabber(grabber)
                    grabber = null
                    grabberPath = null
                    framesDecoded = 0
                    waitForConfigChange(currentEpoch)
                    continue
                }

                if (frame == null) {
                    val hadFrames = framesDecoded > 0
                    val decodedCount = framesDecoded
                    releaseGrabber(grabber)
                    grabber = null
                    grabberPath = null
                    framesDecoded = 0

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
                    val image = convertAndFit(converter, frame, cfg.maxWidth, cfg.maxHeight)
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
                } finally {
                    try {
                        frame.close()
                    } catch (_: Throwable) {
                        // Ignore native frame cleanup errors.
                    }
                }

                pace(frameRate, cfg.videoPath)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (t: Throwable) {
            if (!closed) {
                logger.error("Video background decoder loop failed", t)
            }
        } finally {
            releaseGrabber(grabber)
            if (grabber != null && grabberPath != null) {
                logger.info("Video background decoder stopped for '$grabberPath'")
            }
        }
    }

    private fun openGrabber(path: String): FFmpegFrameGrabber {
        val first = FFmpegFrameGrabber(path)
        try {
            first.start()
            return first
        } catch (firstError: Throwable) {
            releaseGrabber(first)
            val fallback = fallbackFormat(path) ?: throw firstError
            val second = FFmpegFrameGrabber(path)
            try {
                second.format = fallback
                second.start()
                return second
            } catch (secondError: Throwable) {
                releaseGrabber(second)
                secondError.addSuppressed(firstError)
                throw secondError
            }
        }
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
        converter: Java2DFrameConverter,
        frame: Frame,
        maxWidth: Int?,
        maxHeight: Int?,
    ): BufferedImage? {
        val raw = converter.getBufferedImage(frame) ?: return null
        val sourceWidth = raw.width
        val sourceHeight = raw.height
        if (sourceWidth <= 0 || sourceHeight <= 0) return null

        val size = FillGeometry.fitWithin(sourceWidth, sourceHeight, maxWidth, maxHeight)
        val result = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB)
        val g = result.createGraphics()
        try {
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

    private fun pace(frameRate: Double, path: String) {
        val intervalNanos = (NANOS_PER_SECOND / frameRate.coerceIn(1.0, MAX_SOURCE_FPS))
            .toLong()
            .coerceAtLeast(1_000_000L)
        val deadline = System.nanoTime() + intervalNanos
        synchronized(lock) {
            while (!closed && !paused && config != null && config!!.videoPath == path) {
                val remaining = deadline - System.nanoTime()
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

    companion object {
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val DEFAULT_FRAME_RATE = 24.0
        private const val MAX_SOURCE_FPS = 240.0
        private const val NO_FRAMES_RETRY_DELAY_MS = 1_000L
        private const val STILL_IMAGE_RELOAD_DELAY_MS = 750L
    }
}
