package com.example.videobackground.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CpuBudgetControllerTest {
    private val window = 1_000_000_000L

    @Test
    fun `high cpu lowers quality first and throttles only at minimum quality`() {
        val controller = CpuBudgetController(processors = 4, recoverSamples = 2)
        val highCpu = 720_000_000L // 0.18 of 4 cores for one second

        assertTrue(controller.onSample(highCpu, window))
        assertEquals(CpuBudgetController.QUALITY_SCALES[1], controller.settings.qualityScale)
        assertEquals(1.0, controller.settings.throttleFactor)

        for (index in 2 until CpuBudgetController.QUALITY_SCALES.size) {
            assertTrue(controller.onSample(highCpu, window))
            assertEquals(CpuBudgetController.QUALITY_SCALES[index], controller.settings.qualityScale)
            assertEquals(1.0, controller.settings.throttleFactor)
        }

        assertTrue(controller.onSample(highCpu, window))
        assertEquals(CpuBudgetController.QUALITY_SCALES.last(), controller.settings.qualityScale)
        assertEquals(CpuBudgetController.THROTTLE_FACTORS[1], controller.settings.throttleFactor)

        while (controller.settings.throttleFactor < CpuBudgetController.THROTTLE_FACTORS.last()) {
            assertTrue(controller.onSample(highCpu, window))
        }
        assertEquals(CpuBudgetController.THROTTLE_FACTORS.last(), controller.settings.throttleFactor)
        assertFalse(controller.onSample(highCpu, window))
    }

    @Test
    fun `low cpu recovers slowly after several samples`() {
        val controller = CpuBudgetController(processors = 4, recoverSamples = 3)
        val highCpu = 800_000_000L // 20%
        val lowCpu = 100_000_000L // 2.5%

        assertTrue(controller.onSample(highCpu, window))
        val degradedQuality = controller.settings.qualityScale
        assertTrue(degradedQuality < 1.0)

        assertFalse(controller.onSample(lowCpu, window))
        assertFalse(controller.onSample(lowCpu, window))
        assertEquals(degradedQuality, controller.settings.qualityScale)

        assertTrue(controller.onSample(lowCpu, window))
        assertEquals(1.0, controller.settings.qualityScale)
        assertEquals(1.0, controller.settings.throttleFactor)
    }

    @Test
    fun `cpu percentage is relative to logical processor count`() {
        val singleCore = CpuBudgetController(processors = 1)
        assertFalse(singleCore.onSample(150_000_000L, window)) // 15% on one core
        assertEquals(1.0, singleCore.settings.qualityScale)

        val fourCores = CpuBudgetController(processors = 4)
        assertFalse(fourCores.onSample(150_000_000L, window)) // 3.75% of four cores
        assertEquals(1.0, fourCores.settings.qualityScale)

        assertTrue(fourCores.onSample(800_000_000L, window)) // 20% of four cores exceeds budget
        assertEquals(0.20, fourCores.lastCpuFraction, 0.0001)
        assertTrue(fourCores.settings.qualityScale < 1.0)
    }

    @Test
    fun `recovery restores frame rate before visual quality`() {
        val controller = CpuBudgetController(processors = 4, recoverSamples = 1)
        val highCpu = 800_000_000L
        val lowCpu = 100_000_000L
        repeat(CpuBudgetController.QUALITY_SCALES.size) {
            controller.onSample(highCpu, window)
        }
        assertEquals(CpuBudgetController.QUALITY_SCALES.last(), controller.settings.qualityScale)
        assertEquals(CpuBudgetController.THROTTLE_FACTORS[1], controller.settings.throttleFactor)

        assertTrue(controller.onSample(lowCpu, window))
        assertEquals(CpuBudgetController.QUALITY_SCALES.last(), controller.settings.qualityScale)
        assertEquals(CpuBudgetController.THROTTLE_FACTORS[0], controller.settings.throttleFactor)

        assertTrue(controller.onSample(lowCpu, window))
        assertEquals(CpuBudgetController.QUALITY_SCALES[3], controller.settings.qualityScale)
        assertEquals(CpuBudgetController.THROTTLE_FACTORS[0], controller.settings.throttleFactor)
    }

    @Test
    fun `middle band neither degrades nor recovers and reset restores maximum`() {
        val controller = CpuBudgetController(processors = 4, recoverSamples = 2)
        val highCpu = 800_000_000L
        val middleCpu = 480_000_000L // 12%
        val lowCpu = 80_000_000L // 2%

        assertTrue(controller.onSample(highCpu, window))
        val degraded = controller.settings
        assertFalse(controller.onSample(middleCpu, window))
        assertEquals(degraded, controller.settings)
        assertFalse(controller.onSample(lowCpu, window))
        assertFalse(controller.onSample(middleCpu, window))
        assertFalse(controller.onSample(lowCpu, window))
        assertEquals(degraded, controller.settings)

        controller.reset()
        assertEquals(1.0, controller.settings.qualityScale)
        assertEquals(1.0, controller.settings.throttleFactor)
        assertEquals(0.0, controller.lastCpuFraction)
    }
}
