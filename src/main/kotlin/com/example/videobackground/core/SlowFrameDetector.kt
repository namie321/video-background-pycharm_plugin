package com.example.videobackground.core

/**
 * Detects sustained slow frames: when [threshold] consecutive frames take more than
 * `slowMultiplier * frameIntervalNanos`, [record] returns `true` once and resets the streak.
 */
class SlowFrameDetector(
    private val threshold: Int = DEFAULT_THRESHOLD,
    private val slowMultiplier: Double = DEFAULT_SLOW_MULTIPLIER,
) {
    private var consecutiveSlow: Int = 0

    val consecutiveCount: Int
        get() = consecutiveSlow

    fun record(drawNanos: Long, frameIntervalNanos: Long): Boolean {
        val isSlow = frameIntervalNanos > 0 && drawNanos.toDouble() > frameIntervalNanos * slowMultiplier
        if (isSlow) {
            consecutiveSlow++
            if (consecutiveSlow >= threshold) {
                consecutiveSlow = 0
                return true
            }
        } else {
            consecutiveSlow = 0
        }
        return false
    }

    fun reset() {
        consecutiveSlow = 0
    }

    companion object {
        const val DEFAULT_THRESHOLD = 10
        const val DEFAULT_SLOW_MULTIPLIER = 2.0
    }
}
