package com.example.videobackground.core

import java.awt.AlphaComposite
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_ABGR
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Frame
import org.bytedeco.javacv.Java2DFrameConverter

internal class AnimatedWebPFrame(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val durationMs: Int,
    val disposeToBackground: Boolean,
    val noBlend: Boolean,
    val standaloneImage: ByteArray,
)

internal class AnimatedWebPAnimation(
    val width: Int,
    val height: Int,
    val backgroundColor: Int,
    val frames: List<AnimatedWebPFrame>,
) {
    val averageFrameRate: Double
        get() {
            val totalDurationMs = frames.sumOf { it.durationMs.coerceAtLeast(1) }
            return if (totalDurationMs > 0) frames.size * 1000.0 / totalDurationMs else DEFAULT_FRAME_RATE
        }

    companion object {
        private const val DEFAULT_FRAME_RATE = 24.0
    }
}

/**
 * Parses animated WebP files into individual, standalone WebP frames.
 *
 * FFmpeg's native WebP decoder only decodes still images and skips the ANIM/ANMF
 * animation chunks. Each ANMF frame already contains a regular VP8/VP8L bitstream,
 * so wrapping it into a minimal still WebP lets the bundled FFmpeg decoder handle
 * the actual pixel decoding while this class implements frame composition.
 */
internal object AnimatedWebPParser {
    fun parse(bytes: ByteArray): AnimatedWebPAnimation? {
        if (bytes.size < 12 || fourCC(bytes, 0) != "RIFF" || fourCC(bytes, 8) != "WEBP") return null

        var canvasWidth = 0
        var canvasHeight = 0
        var backgroundColor = 0
        val frames = ArrayList<AnimatedWebPFrame>()

        var position = 12
        while (position + 8 <= bytes.size) {
            val chunkId = fourCC(bytes, position)
            val chunkSize = u32(bytes, position + 4)
            val dataStart = position + 8
            if (chunkSize < 0 || chunkSize > bytes.size - dataStart) return null
            val dataEnd = dataStart + chunkSize

            when (chunkId) {
                "VP8X" -> if (chunkSize >= 10) {
                    canvasWidth = u24(bytes, dataStart + 4) + 1
                    canvasHeight = u24(bytes, dataStart + 7) + 1
                }

                "ANIM" -> if (chunkSize >= 6) {
                    backgroundColor = argbFromBGRA(bytes, dataStart)
                }

                "ANMF" -> {
                    val frame = parseFrame(bytes, dataStart, dataEnd) ?: return null
                    frames.add(frame)
                }
            }

            position = dataEnd + (chunkSize and 1)
        }

        if (frames.isEmpty()) return null

        if (canvasWidth <= 0 || canvasHeight <= 0) {
            canvasWidth = frames.maxOf { it.x + it.width }
            canvasHeight = frames.maxOf { it.y + it.height }
        }
        if (frames.any { it.x < 0 || it.y < 0 || it.x + it.width > canvasWidth || it.y + it.height > canvasHeight }) {
            return null
        }

        return AnimatedWebPAnimation(canvasWidth, canvasHeight, backgroundColor, frames)
    }

    private fun parseFrame(bytes: ByteArray, dataStart: Int, dataEnd: Int): AnimatedWebPFrame? {
        if (dataEnd - dataStart < 16) return null

        val x = u24(bytes, dataStart) * 2
        val y = u24(bytes, dataStart + 3) * 2
        val width = u24(bytes, dataStart + 6) + 1
        val height = u24(bytes, dataStart + 9) + 1
        val durationMs = u24(bytes, dataStart + 12)
        val flags = bytes[dataStart + 15].toInt() and 0xFF
        val disposeToBackground = (flags and 0x01) != 0
        val noBlend = (flags and 0x02) != 0

        var alphaData: ByteArray? = null
        var imageFourCC: String? = null
        var imageData: ByteArray? = null

        var position = dataStart + 16
        while (position + 8 <= dataEnd) {
            val chunkId = fourCC(bytes, position)
            val chunkSize = u32(bytes, position + 4)
            val chunkDataStart = position + 8
            if (chunkSize < 0 || chunkSize > dataEnd - chunkDataStart) return null
            when (chunkId) {
                "ALPH" -> alphaData = bytes.copyOfRange(chunkDataStart, chunkDataStart + chunkSize)
                "VP8 ", "VP8L" -> {
                    imageFourCC = chunkId
                    imageData = bytes.copyOfRange(chunkDataStart, chunkDataStart + chunkSize)
                }
            }
            position = chunkDataStart + chunkSize + (chunkSize and 1)
        }

        val fourCC = imageFourCC ?: return null
        val pixels = imageData ?: return null

        return AnimatedWebPFrame(
            x = x,
            y = y,
            width = width,
            height = height,
            durationMs = durationMs,
            disposeToBackground = disposeToBackground,
            noBlend = noBlend,
            standaloneImage = buildStandaloneWebP(width, height, fourCC, pixels, alphaData),
        )
    }

    private fun buildStandaloneWebP(
        width: Int,
        height: Int,
        imageFourCC: String,
        imageData: ByteArray,
        alphaData: ByteArray?,
    ): ByteArray {
        val chunks = ByteArrayOutputStream()
        if (alphaData != null) {
            val vp8x = ByteArray(10)
            vp8x[0] = 0x10 // Alpha flag.
            putU24(vp8x, 4, width - 1)
            putU24(vp8x, 7, height - 1)
            writeChunk(chunks, "VP8X", vp8x)
            writeChunk(chunks, "ALPH", alphaData)
        }
        writeChunk(chunks, imageFourCC, imageData)

        val chunkBytes = chunks.toByteArray()
        val output = ByteArray(12 + chunkBytes.size)
        writeFourCC(output, 0, "RIFF")
        putU32(output, 4, 4 + chunkBytes.size)
        writeFourCC(output, 8, "WEBP")
        System.arraycopy(chunkBytes, 0, output, 12, chunkBytes.size)
        return output
    }

    private fun writeChunk(output: ByteArrayOutputStream, fourCC: String, data: ByteArray) {
        output.write(fourCC.toByteArray(Charsets.US_ASCII))
        output.write(byteArrayOf(
            (data.size and 0xFF).toByte(),
            ((data.size ushr 8) and 0xFF).toByte(),
            ((data.size ushr 16) and 0xFF).toByte(),
            ((data.size ushr 24) and 0xFF).toByte(),
        ))
        output.write(data)
        if ((data.size and 1) != 0) output.write(0)
    }

    private fun fourCC(bytes: ByteArray, offset: Int): String =
        String(bytes, offset, 4, Charsets.US_ASCII)

    private fun u24(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16)

    private fun u32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun putU24(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value ushr 16) and 0xFF).toByte()
    }

    private fun putU32(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeFourCC(bytes: ByteArray, offset: Int, value: String) {
        val encoded = value.toByteArray(Charsets.US_ASCII)
        System.arraycopy(encoded, 0, bytes, offset, encoded.size)
    }

    private fun argbFromBGRA(bytes: ByteArray, offset: Int): Int {
        val blue = bytes[offset].toInt() and 0xFF
        val green = bytes[offset + 1].toInt() and 0xFF
        val red = bytes[offset + 2].toInt() and 0xFF
        val alpha = bytes[offset + 3].toInt() and 0xFF
        return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
    }
}

internal class AnimatedWebPSource(
    private val animation: AnimatedWebPAnimation,
    private val frameDecoder: (ByteArray) -> BufferedImage = ::decodeWebPFrame,
) : FrameSource {
    override val width: Int = animation.width
    override val height: Int = animation.height
    override val frameRate: Double = animation.averageFrameRate

    private val canvas = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    private var outputWidth = width
    private var outputHeight = height
    private var nextFrameIndex = 0

    init {
        fill(0, 0, width, height, animation.backgroundColor)
    }

    override fun updateMaxSize(maxWidth: Int?, maxHeight: Int?) {
        val fitted = FillGeometry.fitWithin(width, height, maxWidth, maxHeight)
        outputWidth = fitted.width
        outputHeight = fitted.height
    }

    override fun grabImage(): BufferedImage? {
        if (nextFrameIndex >= animation.frames.size) return null

        val frame = animation.frames[nextFrameIndex++]
        val frameImage = frameDecoder(frame.standaloneImage)
        val graphics = canvas.createGraphics()
        try {
            graphics.clipRect(frame.x, frame.y, frame.width, frame.height)
            graphics.composite = if (frame.noBlend) AlphaComposite.Src else AlphaComposite.SrcOver
            graphics.drawImage(frameImage, frame.x, frame.y, frame.width, frame.height, null)
        } finally {
            graphics.dispose()
        }

        val snapshot = copyCanvasScaled(outputWidth, outputHeight)
        if (frame.disposeToBackground) {
            fill(frame.x, frame.y, frame.width, frame.height, animation.backgroundColor)
        }
        return snapshot
    }

    override fun close() {
        // All frames are decoded on demand; there are no native resources to release.
    }

    companion object {
        fun open(path: String): AnimatedWebPSource? {
            val animation = AnimatedWebPParser.parse(File(path).readBytes()) ?: return null
            return AnimatedWebPSource(animation)
        }

        private fun decodeWebPFrame(data: ByteArray): BufferedImage {
            val grabber = FFmpegFrameGrabber(ByteArrayInputStream(data))
            var frame: Frame? = null
            try {
                grabber.format = "webp_pipe"
                grabber.pixelFormat = AV_PIX_FMT_ABGR
                grabber.setVideoOption("threads", "1")
                grabber.start()
                frame = grabber.grabImage() ?: throw IOException("Animated WebP frame produced no image")
                return Java2DFrameConverter().getBufferedImage(frame)
                    ?: throw IOException("Animated WebP frame could not be converted")
            } finally {
                try {
                    frame?.close()
                } catch (_: Throwable) {
                    // Ignore native frame cleanup errors.
                }
                try {
                    grabber.stop()
                } catch (_: Throwable) {
                    // Ignore cleanup errors after a failed decode.
                }
                try {
                    grabber.release()
                } catch (_: Throwable) {
                    // Ignore native release errors.
                }
            }
        }
    }

    private fun copyCanvasScaled(targetWidth: Int, targetHeight: Int): BufferedImage {
        val copy = BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_ARGB)
        if (targetWidth == width && targetHeight == height) {
            canvas.copyData(copy.raster)
            return copy
        }
        val graphics = copy.createGraphics()
        try {
            graphics.composite = AlphaComposite.Src
            graphics.setRenderingHint(
                java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR,
            )
            graphics.setRenderingHint(
                java.awt.RenderingHints.KEY_RENDERING,
                java.awt.RenderingHints.VALUE_RENDER_SPEED,
            )
            graphics.drawImage(canvas, 0, 0, targetWidth, targetHeight, null)
        } finally {
            graphics.dispose()
        }
        return copy
    }

    private fun fill(x: Int, y: Int, width: Int, height: Int, argb: Int) {
        val graphics = canvas.createGraphics()
        try {
            graphics.composite = AlphaComposite.Src
            graphics.color = Color(argb, true)
            graphics.fillRect(x, y, width, height)
        } finally {
            graphics.dispose()
        }
    }
}
