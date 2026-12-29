package com.example.videobackground.core

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnimatedWebPTest {
    @Test
    fun `parser extracts canvas, frame metadata and standalone frame images`() {
        val bytes = buildWebPAnimation(
            width = 4,
            height = 4,
            frames = listOf(
                TestFrame(
                    x = 0,
                    y = 0,
                    width = 2,
                    height = 2,
                    durationMs = 100,
                    disposeToBackground = true,
                    noBlend = false,
                    chunks = listOf("ALPH" to byteArrayOf(9, 9), "VP8 " to byteArrayOf(1, 2, 3)),
                ),
                TestFrame(
                    x = 2,
                    y = 2,
                    width = 2,
                    height = 2,
                    durationMs = 300,
                    disposeToBackground = false,
                    noBlend = true,
                    chunks = listOf("VP8L" to byteArrayOf(4, 5, 6, 7)),
                ),
            ),
        )

        val animation = AnimatedWebPParser.parse(bytes)
        assertNotNull(animation)
        animation!!
        assertEquals(4, animation.width)
        assertEquals(4, animation.height)
        assertEquals(5.0, animation.averageFrameRate, 0.0001)
        assertEquals(2, animation.frames.size)

        val first = animation.frames[0]
        assertEquals(0, first.x)
        assertEquals(0, first.y)
        assertEquals(2, first.width)
        assertEquals(2, first.height)
        assertEquals(100, first.durationMs)
        assertTrue(first.disposeToBackground)
        assertFalse(first.noBlend)
        val firstImage = first.standaloneImage
        assertEquals("RIFF", String(firstImage, 0, 4, Charsets.US_ASCII))
        assertTrue(String(firstImage, Charsets.ISO_8859_1).contains("VP8X"))
        assertTrue(String(firstImage, Charsets.ISO_8859_1).contains("ALPH"))
        assertTrue(String(firstImage, Charsets.ISO_8859_1).contains("VP8 "))

        val second = animation.frames[1]
        assertEquals(2, second.x)
        assertEquals(2, second.y)
        assertEquals(2, second.width)
        assertEquals(2, second.height)
        assertEquals(300, second.durationMs)
        assertFalse(second.disposeToBackground)
        assertTrue(second.noBlend)
        val secondImage = second.standaloneImage
        assertTrue(String(secondImage, Charsets.ISO_8859_1).contains("VP8L"))
        assertFalse(String(secondImage, Charsets.ISO_8859_1).contains("VP8X"))
    }

    @Test
    fun `parser ignores a still WebP image`() {
        val still = riffWebP(listOf("VP8 " to byteArrayOf(1, 2, 3)))
        assertNull(AnimatedWebPParser.parse(still))
    }

    @Test
    fun `compositor applies frames and disposes to background`() {
        val animation = AnimatedWebPAnimation(
            width = 4,
            height = 4,
            backgroundColor = 0x00000000,
            frames = listOf(
                AnimatedWebPFrame(
                    x = 0,
                    y = 0,
                    width = 2,
                    height = 2,
                    durationMs = 100,
                    disposeToBackground = true,
                    noBlend = true,
                    standaloneImage = byteArrayOf(0),
                ),
                AnimatedWebPFrame(
                    x = 2,
                    y = 2,
                    width = 2,
                    height = 2,
                    durationMs = 100,
                    disposeToBackground = false,
                    noBlend = true,
                    standaloneImage = byteArrayOf(1),
                ),
            ),
        )
        val decoded = listOf(solid(2, 2, 0xFFFF0000.toInt()), solid(2, 2, 0xFF0000FF.toInt()))
        var decodedIndex = 0
        val source = AnimatedWebPSource(animation) { decoded[decodedIndex++] }

        val first = source.grabImage()
        assertNotNull(first)
        assertEquals(0xFFFF0000.toInt(), first!!.getRGB(0, 0))
        assertEquals(0, first.getRGB(2, 2) ushr 24)

        val second = source.grabImage()
        assertNotNull(second)
        assertEquals(0, second!!.getRGB(0, 0) ushr 24)
        assertEquals(0xFF0000FF.toInt(), second.getRGB(2, 2))
        assertNull(source.grabImage())
    }

    @Test
    fun `alpha blending keeps previous pixels visible through semi transparent frame`() {
        val animation = AnimatedWebPAnimation(
            width = 2,
            height = 2,
            backgroundColor = 0x00000000,
            frames = listOf(
                AnimatedWebPFrame(
                    x = 0,
                    y = 0,
                    width = 2,
                    height = 2,
                    durationMs = 100,
                    disposeToBackground = false,
                    noBlend = true,
                    standaloneImage = byteArrayOf(0),
                ),
                AnimatedWebPFrame(
                    x = 0,
                    y = 0,
                    width = 1,
                    height = 1,
                    durationMs = 100,
                    disposeToBackground = false,
                    noBlend = false,
                    standaloneImage = byteArrayOf(1),
                ),
            ),
        )
        val decoded = listOf(solid(2, 2, 0xFF0000FF.toInt()), solid(1, 1, 0x80FF0000.toInt()))
        var decodedIndex = 0
        val source = AnimatedWebPSource(animation) { decoded[decodedIndex++] }

        source.grabImage()
        val blended = source.grabImage()!!
        val pixel = blended.getRGB(0, 0)
        assertEquals(255, pixel ushr 24)
        assertTrue(((pixel ushr 16) and 0xFF) > 0)
        assertTrue((pixel and 0xFF) > 0)
        assertEquals(0xFF0000FF.toInt(), blended.getRGB(1, 1))
    }

    @Test
    fun `noBlend replaces destination pixels including alpha`() {
        val animation = AnimatedWebPAnimation(
            width = 2,
            height = 2,
            backgroundColor = 0x00000000,
            frames = listOf(
                AnimatedWebPFrame(
                    x = 0,
                    y = 0,
                    width = 2,
                    height = 2,
                    durationMs = 100,
                    disposeToBackground = false,
                    noBlend = true,
                    standaloneImage = byteArrayOf(0),
                ),
                AnimatedWebPFrame(
                    x = 0,
                    y = 0,
                    width = 1,
                    height = 1,
                    durationMs = 100,
                    disposeToBackground = false,
                    noBlend = true,
                    standaloneImage = byteArrayOf(1),
                ),
            ),
        )
        val decoded = listOf(solid(2, 2, 0xFF0000FF.toInt()), solid(1, 1, 0x80FF0000.toInt()))
        var decodedIndex = 0
        val source = AnimatedWebPSource(animation) { decoded[decodedIndex++] }

        source.grabImage()
        val replaced = source.grabImage()!!
        val pixel = replaced.getRGB(0, 0)
        assertEquals(128, pixel ushr 24)
        assertEquals(0xFF, (pixel ushr 16) and 0xFF)
        assertEquals(0, pixel and 0xFF)
        assertEquals(0xFF0000FF.toInt(), replaced.getRGB(1, 1))
    }

    @Test
    fun `updateMaxSize scales snapshots down and never upscales them`() {
        val animation = AnimatedWebPAnimation(
            width = 4,
            height = 4,
            backgroundColor = 0x00000000,
            frames = listOf(
                AnimatedWebPFrame(
                    x = 0,
                    y = 0,
                    width = 4,
                    height = 4,
                    durationMs = 100,
                    disposeToBackground = false,
                    noBlend = true,
                    standaloneImage = byteArrayOf(0),
                ),
            ),
        )
        val source = AnimatedWebPSource(animation) { solid(4, 4, 0xFFFF0000.toInt()) }

        source.updateMaxSize(2, 4)
        val scaled = source.grabImage()!!
        assertEquals(2, scaled.width)
        assertEquals(2, scaled.height)
        assertEquals(0xFFFF0000.toInt(), scaled.getRGB(0, 0))
        assertEquals(0xFFFF0000.toInt(), scaled.getRGB(1, 1))

        val upscaleRequest = AnimatedWebPSource(animation) { solid(4, 4, 0xFF00FF00.toInt()) }
        upscaleRequest.updateMaxSize(64, 64)
        val notUpscaled = upscaleRequest.grabImage()!!
        assertEquals(4, notUpscaled.width)
        assertEquals(4, notUpscaled.height)
    }

    private data class TestFrame(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val durationMs: Int,
        val disposeToBackground: Boolean,
        val noBlend: Boolean,
        val chunks: List<Pair<String, ByteArray>>,
    )

    private fun buildWebPAnimation(width: Int, height: Int, frames: List<TestFrame>): ByteArray {
        val vp8x = ByteArray(10)
        vp8x[0] = 0x02 // Animation flag.
        putU24(vp8x, 4, width - 1)
        putU24(vp8x, 7, height - 1)
        val anim = byteArrayOf(0, 0, 0, 0, 0, 0)
        val chunks = ArrayList<Pair<String, ByteArray>>()
        chunks.add("VP8X" to vp8x)
        chunks.add("ANIM" to anim)
        for (frame in frames) {
            val payload = ByteArrayOutputStream()
            writeU24(payload, frame.x / 2)
            writeU24(payload, frame.y / 2)
            writeU24(payload, frame.width - 1)
            writeU24(payload, frame.height - 1)
            writeU24(payload, frame.durationMs)
            val flags = (if (frame.disposeToBackground) 0x01 else 0) or (if (frame.noBlend) 0x02 else 0)
            payload.write(flags)
            for ((id, data) in frame.chunks) {
                payload.write(id.toByteArray(Charsets.US_ASCII))
                payload.write(u32le(data.size))
                payload.write(data)
                if (data.size % 2 != 0) payload.write(0)
            }
            chunks.add("ANMF" to payload.toByteArray())
        }
        return riffWebP(chunks)
    }

    private fun riffWebP(chunks: List<Pair<String, ByteArray>>): ByteArray {
        val body = ByteArrayOutputStream()
        for ((id, data) in chunks) {
            body.write(id.toByteArray(Charsets.US_ASCII))
            body.write(u32le(data.size))
            body.write(data)
            if (data.size % 2 != 0) body.write(0)
        }
        val payload = body.toByteArray()
        val result = ByteArray(12 + payload.size)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(result, 0)
        u32le(4 + payload.size).copyInto(result, 4)
        "WEBP".toByteArray(Charsets.US_ASCII).copyInto(result, 8)
        payload.copyInto(result, 12)
        return result
    }

    private fun u32le(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte(),
    )

    private fun putU24(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value ushr 16) and 0xFF).toByte()
    }

    private fun writeU24(output: ByteArrayOutputStream, value: Int) {
        output.write(value and 0xFF)
        output.write((value ushr 8) and 0xFF)
        output.write((value ushr 16) and 0xFF)
    }

    private fun solid(width: Int, height: Int, argb: Int): BufferedImage =
        BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).also { image ->
            for (y in 0 until height) {
                for (x in 0 until width) image.setRGB(x, y, argb)
            }
        }
}
