package com.example.videobackground.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PauseControllerTest {
    @Test
    fun `pause reasons combine and resume only when all are cleared`() {
        val states = mutableListOf<PauseState>()
        val controller = PauseController(
            initialPolicy = PausePolicy(true, true, true),
            initialInputs = PauseInputs(),
            onStateChanged = { states.add(it) },
        )
        assertEquals(PauseState.Running, controller.state)

        controller.setFocusLost(true)
        assertEquals(PauseState.Paused(setOf(PauseReason.FOCUS_LOST)), controller.state)

        controller.setMinimized(true)
        assertEquals(
            PauseState.Paused(setOf(PauseReason.FOCUS_LOST, PauseReason.MINIMIZED)),
            controller.state,
        )

        controller.setPowerSave(true)
        assertEquals(
            PauseState.Paused(setOf(PauseReason.FOCUS_LOST, PauseReason.MINIMIZED, PauseReason.POWER_SAVE)),
            controller.state,
        )

        controller.setFocusLost(false)
        assertEquals(
            PauseState.Paused(setOf(PauseReason.MINIMIZED, PauseReason.POWER_SAVE)),
            controller.state,
        )

        controller.setMinimized(false)
        assertEquals(PauseState.Paused(setOf(PauseReason.POWER_SAVE)), controller.state)

        controller.setPowerSave(false)
        assertEquals(PauseState.Running, controller.state)

        assertEquals(
            listOf(
                PauseState.Paused(setOf(PauseReason.FOCUS_LOST)),
                PauseState.Paused(setOf(PauseReason.FOCUS_LOST, PauseReason.MINIMIZED)),
                PauseState.Paused(setOf(PauseReason.FOCUS_LOST, PauseReason.MINIMIZED, PauseReason.POWER_SAVE)),
                PauseState.Paused(setOf(PauseReason.MINIMIZED, PauseReason.POWER_SAVE)),
                PauseState.Paused(setOf(PauseReason.POWER_SAVE)),
                PauseState.Running,
            ),
            states,
        )
    }

    @Test
    fun `disabled pause policies are ignored`() {
        val controller = PauseController(
            initialPolicy = PausePolicy(
                pauseOnFocusLoss = false,
                pauseOnMinimize = true,
                pauseOnPowerSave = false,
            ),
            initialInputs = PauseInputs(focusLost = true, minimized = false, powerSave = true),
        )
        assertEquals(PauseState.Running, controller.state)

        controller.setMinimized(true)
        assertEquals(PauseState.Paused(setOf(PauseReason.MINIMIZED)), controller.state)

        // Clearing a reason that was ignored does not change the state.
        controller.setFocusLost(false)
        controller.setPowerSave(false)
        assertEquals(PauseState.Paused(setOf(PauseReason.MINIMIZED)), controller.state)

        controller.setMinimized(false)
        assertEquals(PauseState.Running, controller.state)
    }

    @Test
    fun `changing policy can pause or automatically resume`() {
        val states = mutableListOf<PauseState>()
        val controller = PauseController(
            initialPolicy = PausePolicy(pauseOnFocusLoss = false, pauseOnMinimize = false, pauseOnPowerSave = false),
            initialInputs = PauseInputs(focusLost = true, minimized = true, powerSave = true),
            onStateChanged = { states.add(it) },
        )
        assertEquals(PauseState.Running, controller.state)

        controller.updatePolicy(PausePolicy(pauseOnFocusLoss = true, pauseOnMinimize = false, pauseOnPowerSave = false))
        assertEquals(PauseState.Paused(setOf(PauseReason.FOCUS_LOST)), controller.state)

        controller.updatePolicy(PausePolicy(pauseOnFocusLoss = false, pauseOnMinimize = false, pauseOnPowerSave = false))
        assertEquals(PauseState.Running, controller.state)

        controller.setPowerSave(true)
        assertEquals(PauseState.Running, controller.state)
        controller.updatePolicy(PausePolicy(pauseOnFocusLoss = false, pauseOnMinimize = false, pauseOnPowerSave = true))
        assertEquals(PauseState.Paused(setOf(PauseReason.POWER_SAVE)), controller.state)

        assertEquals(
            listOf(
                PauseState.Paused(setOf(PauseReason.FOCUS_LOST)),
                PauseState.Running,
                PauseState.Paused(setOf(PauseReason.POWER_SAVE)),
            ),
            states,
        )
    }

    @Test
    fun `identical input updates do not emit duplicate transitions`() {
        var callbacks = 0
        val controller = PauseController(
            initialInputs = PauseInputs(focusLost = true),
            onStateChanged = { callbacks++ },
        )
        assertEquals(PauseState.Paused(setOf(PauseReason.FOCUS_LOST)), controller.state)

        controller.setFocusLost(true)
        controller.setMinimized(false)
        controller.updateInputs(PauseInputs(focusLost = true))
        assertEquals(0, callbacks)

        controller.setFocusLost(false)
        controller.setFocusLost(false)
        assertEquals(1, callbacks)
        assertEquals(PauseState.Running, controller.state)
    }
}
