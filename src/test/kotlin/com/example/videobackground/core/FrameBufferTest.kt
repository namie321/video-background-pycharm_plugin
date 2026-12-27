package com.example.videobackground.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FrameBufferTest {
    @Test
    fun `capacity is bounded to four frames`() {
        assertThrows(IllegalArgumentException::class.java) { FrameBuffer<Int>(0) }
        assertThrows(IllegalArgumentException::class.java) { FrameBuffer<Int>(5) }
        assertEquals(4, FrameBuffer<Int>().capacity)
    }

    @Test
    fun `offer overwrites oldest and never blocks`() {
        val buffer = FrameBuffer<Int>(4)
        for (i in 1..6) {
            buffer.offer(i)
            assertTrue(buffer.size <= 4)
        }
        assertEquals(4, buffer.size)
        assertEquals(listOf(3, 4, 5, 6), buffer.snapshot())
        assertEquals(6, buffer.peekLatest())
        assertEquals(4, buffer.size)
    }

    @Test
    fun `pollLatest returns newest and discards older frames`() {
        val buffer = FrameBuffer<Int>(3)
        buffer.offer(1)
        buffer.offer(2)
        buffer.offer(3)
        buffer.offer(4)

        assertEquals(listOf(2, 3, 4), buffer.snapshot())
        assertEquals(4, buffer.pollLatest())
        assertNull(buffer.pollLatest())
        assertTrue(buffer.isEmpty())
    }

    @Test
    fun `clear removes all frames`() {
        val buffer = FrameBuffer<String>(2)
        buffer.offer("a")
        buffer.offer("b")
        buffer.clear()
        assertTrue(buffer.isEmpty())
        assertNull(buffer.peekLatest())
    }
}
