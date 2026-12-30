package com.example.videobackground.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CpuBudgetControllerTest {
    private val window = 1_000_000_000L

    @Test
    fun `high cpu throttles frame rate and never changes resolution`() {
        val controller = CpuBudgetController(processors = 4, recoverSamples = 2)
        val highCpu = 720_000_000L // 0.18 of 4 cores for one second

        assertTrue(controller.onSample(highCpu, window))
        assertEquals(CpuBudgetController.THROTTLE_FACTORS[1], controller.settings.throttleFactor)

        for (index in 2 until CpuBudgetController.THROTTLE_FACTORS.size) {
            assertTrue(controller.onSample(highCpu, window))
            assertEquals(CpuBudgetController.THROTTLE_FACTORS[index], controller.settings.throttleFactor)
        }

        assertFalse(controller.onSample(highCpu, window))
        assertEquals(CpuBudgetController.THROTTLE_FACTORS.last(), controller.settings.throttleFactor)
    }

    @Test
    fun `low cpu recovers frame rate slowly after several samples`() {
        val controller = CpuBudgetController(processors = 4, recoverSamples = 3)
        val highCpu = 800_000_000L // 20%
        val lowCpu = 100_000_000L // 2.5%

        assertTrue(controller.onSample(highCpu, window))
        val degraded = controller.settings.throttleFactor
        assertTrue(degraded > 1.0)

        assertFalse(controller.onSample(lowCpu, window))
        assertFalse(controller.onSample(lowCpu, window))
        assertEquals(degraded, controller.settings.throttleFactor)

        assertTrue(controller.onSample(lowCpu, window))
        assertEquals(1.0, controller.settings.throttleFactor)
    }

    @Test
    fun `cpu percentage is relative to logical processor count`() {
        val singleCore = CpuBudgetController(processors = 1)
        assertFalse(singleCore.onSample(150_000_000L, window)) // 15% on one core
        assertEquals(1.0, singleCore.settings.throttleFactor)

        val fourCores = CpuBudgetController(processors = 4)
        assertFalse(fourCores.onSample(150_000_000L, window)) // 3.75% of four cores
        assertEquals(1.0, fourCores.settings.throttleFactor)

        assertTrue(fourCores.onSample(800_000_000L, window)) // 20% of four cores exceeds budget
        assertEquals(0.20, fourCores.lastCpuFraction, 0.0001)
        assertTrue(fourCores.settings.throttleFactor > 1.0)
    }

    @Test
    fun `slow frame degrade raises throttle one step`() {
        val controller = CpuBudgetController(processors = 4)
        assertTrue(controller.forceThrottleStep())
        assertEquals(CpuBudgetController.THROTTLE_FACTORS[1], controller.settings.throttleFactor)
        while (controller.settings.throttleFactor < CpuBudgetController.THROTTLE_FACTORS.last()) {
            assertTrue(controller.forceThrottleStep())
        }
        assertFalse(controller.forceThrottleStep())
        assertEquals(CpuBudgetController.THROTTLE_FACTORS.last(), controller.settings.throttleFactor)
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
        assertEquals(1.0, controller.settings.throttleFactor)
        assertEquals(0.0, controller.lastCpuFraction)
    }
}
