package com.example.videobackground.core

internal data class AdaptiveRenderSettings(
    val qualityScale: Double,
    val throttleFactor: Double,
)

/**
 * Adaptive quality/frame-rate controller driven by the measured CPU time of the plugin's
 * own threads (including the EDT paint time).
 *
 * CPU usage is expressed as a fraction of total machine capacity, the same way Task Manager
 * reports it: `cpuNanos / (elapsedNanos * logicalProcessors)`. When a sample exceeds the
 * budget, quality is reduced one step at a time (smaller internal render resolution), and
 * only after reaching the lowest quality is the output frame rate throttled. Recovery to a
 * higher quality happens slowly and only while usage stays well below the budget, which
 * prevents visible oscillation.
 */
internal class CpuBudgetController(
    private val processors: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
    private val highThreshold: Double = HIGH_CPU_FRACTION,
    private val lowThreshold: Double = LOW_CPU_FRACTION,
    private val recoverSamples: Int = RECOVER_SAMPLES,
) {
    private var qualityIndex = 0
    private var throttleIndex = 0
    private var lowStreak = 0

    var lastCpuFraction: Double = 0.0
        private set

    val settings: AdaptiveRenderSettings
        get() = AdaptiveRenderSettings(
            qualityScale = QUALITY_SCALES[qualityIndex],
            throttleFactor = THROTTLE_FACTORS[throttleIndex],
        )

    fun reset() {
        qualityIndex = 0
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

        val previousQuality = qualityIndex
        val previousThrottle = throttleIndex

        if (fraction > highThreshold) {
            lowStreak = 0
            if (qualityIndex < QUALITY_SCALES.lastIndex) {
                qualityIndex++
            } else if (throttleIndex < THROTTLE_FACTORS.lastIndex) {
                throttleIndex++
            }
        } else if (fraction < lowThreshold) {
            lowStreak++
            if (lowStreak >= recoverSamples) {
                lowStreak = 0
                // Undo degradation in reverse order: restore the output frame rate first
                // (smoothness is the priority) and raise visual quality afterwards.
                if (throttleIndex > 0) {
                    throttleIndex--
                } else if (qualityIndex > 0) {
                    qualityIndex--
                }
            }
        } else {
            lowStreak = 0
        }

        return qualityIndex != previousQuality || throttleIndex != previousThrottle
    }

    companion object {
        const val MAX_CPU_FRACTION: Double = 0.20
        const val HIGH_CPU_FRACTION: Double = 0.17
        const val LOW_CPU_FRACTION: Double = 0.08
        const val RECOVER_SAMPLES: Int = 6

        val QUALITY_SCALES: DoubleArray = doubleArrayOf(1.0, 0.80, 0.62, 0.48, 0.36)
        val THROTTLE_FACTORS: DoubleArray = doubleArrayOf(1.0, 1.5, 2.0, 3.0)
    }
}
