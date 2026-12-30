package com.example.videobackground.core

internal data class AdaptiveRenderSettings(
    val throttleFactor: Double,
)

/**
 * Adaptive frame-rate controller driven by the measured CPU time of the plugin's own
 * threads (including the EDT paint time and native decode threads).
 *
 * CPU usage is expressed as a fraction of total machine capacity, the same way Task Manager
 * reports it: `cpuNanos / (elapsedNanos * logicalProcessors)`. When a sample exceeds the
 * budget, the output and decode frame rate is throttled step by step. Visual resolution is
 * never reduced. Recovery to a higher frame rate happens slowly and only while usage stays
 * well below the budget, which prevents visible oscillation.
 */
internal class CpuBudgetController(
    private val processors: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
    private val highThreshold: Double = HIGH_CPU_FRACTION,
    private val lowThreshold: Double = LOW_CPU_FRACTION,
    private val recoverSamples: Int = RECOVER_SAMPLES,
) {
    private var throttleIndex = 0
    private var lowStreak = 0

    var lastCpuFraction: Double = 0.0
        private set

    val settings: AdaptiveRenderSettings
        get() = AdaptiveRenderSettings(
            throttleFactor = THROTTLE_FACTORS[throttleIndex],
        )

    fun reset() {
        throttleIndex = 0
        lowStreak = 0
        lastCpuFraction = 0.0
    }

    /**
     * Records one measurement window. Returns `true` when the effective settings changed.
     */
    fun onSample(cpuNanos: Long, elapsedNanos: Long): Boolean {
        if (elapsedNanos <= 0) return false
        val fraction = cpuNanos.coerceAtLeast(0L).toDouble() /
            (elapsedNanos.toDouble() * processors.coerceAtLeast(1))
        lastCpuFraction = fraction

        val previousThrottle = throttleIndex

        if (fraction > highThreshold) {
            lowStreak = 0
            if (throttleIndex < THROTTLE_FACTORS.lastIndex) {
                throttleIndex++
            }
        } else if (fraction < lowThreshold) {
            lowStreak++
            if (lowStreak >= recoverSamples) {
                lowStreak = 0
                if (throttleIndex > 0) {
                    throttleIndex--
                }
            }
        } else {
            lowStreak = 0
        }

        return throttleIndex != previousThrottle
    }

    /**
     * Raises the frame-rate throttle by one step, used when sustained slow frames are
     * detected. Returns `true` when the throttle factor changed.
     */
    fun forceThrottleStep(): Boolean {
        lowStreak = 0
        if (throttleIndex >= THROTTLE_FACTORS.lastIndex) return false
        throttleIndex++
        return true
    }

    companion object {
        const val MAX_CPU_FRACTION: Double = 0.20
        const val HIGH_CPU_FRACTION: Double = 0.17
        const val LOW_CPU_FRACTION: Double = 0.08
        const val RECOVER_SAMPLES: Int = 6

        val THROTTLE_FACTORS: DoubleArray = doubleArrayOf(1.0, 1.5, 2.0, 3.0)
    }
}
