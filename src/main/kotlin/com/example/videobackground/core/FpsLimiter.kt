package com.example.videobackground.core

/**
 * Timestamp-based FPS gate. A draw is allowed at most once per `1_000_000_000 / fpsLimit` nanoseconds.
 * If a draw is requested earlier, it is skipped. Pure logic, independent of real clocks and threads.
 */
class FpsLimiter(
    fpsLimit: Int = DEFAULT_FPS_LIMIT,
    private val clock: () -> Long = System::nanoTime,
) {
    @Volatile
    private var limit: Int = fpsLimit.coerceIn(MIN_FPS, MAX_FPS)

    private var lastDrawNanos: Long? = null

    val intervalNanos: Long
        get() = NANOS_PER_SECOND / limit.coerceIn(MIN_FPS, MAX_FPS)

    @Synchronized
    fun updateFpsLimit(newLimit: Int) {
        val coerced = newLimit.coerceIn(MIN_FPS, MAX_FPS)
        if (coerced != limit) {
            limit = coerced
            lastDrawNanos = null
        }
    }

    @Synchronized
    fun shouldDraw(nowNanos: Long = clock()): Boolean {
        val interval = NANOS_PER_SECOND / limit.coerceIn(MIN_FPS, MAX_FPS)
        val last = lastDrawNanos
        if (last == null || nowNanos < last || nowNanos - last >= interval) {
            lastDrawNanos = nowNanos
            return true
        }
        return false
    }

    @Synchronized
    fun reset() {
        lastDrawNanos = null
    }

    companion object {
        const val MIN_FPS = 1
        const val MAX_FPS = 120
        const val DEFAULT_FPS_LIMIT = 24
        const val NANOS_PER_SECOND = 1_000_000_000L
    }
}
