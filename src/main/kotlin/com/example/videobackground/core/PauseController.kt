package com.example.videobackground.core

import com.intellij.ide.PowerSaveMode

enum class PauseReason {
    FOCUS_LOST,
    MINIMIZED,
    POWER_SAVE,
}

sealed class PauseState {
    object Running : PauseState()

    data class Paused(val reasons: Set<PauseReason>) : PauseState()
}

data class PauseInputs(
    val focusLost: Boolean = false,
    val minimized: Boolean = false,
    val powerSave: Boolean = false,
)

data class PausePolicy(
    val pauseOnFocusLoss: Boolean = true,
    val pauseOnMinimize: Boolean = true,
    val pauseOnPowerSave: Boolean = true,
)

/**
 * Adapter with the name used in the specification. In the 2025.1 platform the listener
 * interface is `com.intellij.ide.PowerSaveMode.Listener` with topic `PowerSaveMode.TOPIC`.
 */
fun interface PowerSaveModeListener : PowerSaveMode.Listener {
    override fun powerSaveStateChanged()
}

/**
 * Pure pause state machine.
 *
 * State is [PauseState.Running] only when no enabled pause reason is active, otherwise
 * [PauseState.Paused] with the set of active reasons. The callback is invoked only on an
 * actual state transition, including automatic resume when the last reason disappears.
 */
class PauseController(
    initialPolicy: PausePolicy = PausePolicy(),
    initialInputs: PauseInputs = PauseInputs(),
    private val onStateChanged: (PauseState) -> Unit = {},
) {
    private var policy: PausePolicy = initialPolicy
    private var inputs: PauseInputs = initialInputs

    var state: PauseState = computeState(initialInputs, initialPolicy)
        private set

    fun updateInputs(newInputs: PauseInputs) {
        if (newInputs == inputs) return
        inputs = newInputs
        recompute()
    }

    fun updatePolicy(newPolicy: PausePolicy) {
        if (newPolicy == policy) return
        policy = newPolicy
        recompute()
    }

    fun setFocusLost(value: Boolean) = updateInputs(inputs.copy(focusLost = value))

    fun setMinimized(value: Boolean) = updateInputs(inputs.copy(minimized = value))

    fun setPowerSave(value: Boolean) = updateInputs(inputs.copy(powerSave = value))

    private fun recompute() {
        val next = computeState(inputs, policy)
        if (next != state) {
            state = next
            onStateChanged(next)
        }
    }

    companion object {
        fun computeState(inputs: PauseInputs, policy: PausePolicy): PauseState {
            val reasons = linkedSetOf<PauseReason>()
            if (policy.pauseOnFocusLoss && inputs.focusLost) reasons.add(PauseReason.FOCUS_LOST)
            if (policy.pauseOnMinimize && inputs.minimized) reasons.add(PauseReason.MINIMIZED)
            if (policy.pauseOnPowerSave && inputs.powerSave) reasons.add(PauseReason.POWER_SAVE)
            return if (reasons.isEmpty()) PauseState.Running else PauseState.Paused(reasons)
        }
    }
}
