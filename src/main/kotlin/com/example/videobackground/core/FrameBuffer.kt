package com.example.videobackground.core

/**
 * Small bounded frame buffer between the decoder and the renderer.
 *
 * [offer] never blocks: when the buffer is full, the oldest frame is dropped and
 * the newest frame is stored. The renderer always consumes the newest available
 * frame via [pollLatest], discarding older frames that were not drawn in time.
 */
class FrameBuffer<T>(capacity: Int = MAX_CAPACITY) {
    private val lock = Any()
    private val frames = ArrayDeque<T>()

    val capacity: Int = capacity

    init {
        require(capacity in 1..MAX_CAPACITY) { "Frame buffer capacity must be in 1..$MAX_CAPACITY, was $capacity" }
    }

    val size: Int
        get() = synchronized(lock) { frames.size }

    fun isEmpty(): Boolean = synchronized(lock) { frames.isEmpty() }

    /**
     * Stores a frame without blocking. If the buffer is full, the oldest frame is overwritten.
     */
    fun offer(frame: T) {
        synchronized(lock) {
            if (frames.size >= capacity) {
                frames.removeFirst()
            }
            frames.addLast(frame)
        }
    }

    /**
     * Returns and removes the newest frame, discarding any older queued frames.
     */
    fun pollLatest(): T? = synchronized(lock) {
        if (frames.isEmpty()) {
            null
        } else {
            val latest = frames.last()
            frames.clear()
            latest
        }
    }

    /**
     * Returns the newest frame without removing it.
     */
    fun peekLatest(): T? = synchronized(lock) { frames.lastOrNull() }

    fun snapshot(): List<T> = synchronized(lock) { frames.toList() }

    fun clear() {
        synchronized(lock) { frames.clear() }
    }

    companion object {
        const val MAX_CAPACITY = 4
    }
}
