package com.example.videobackground.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.util.messages.Topic

fun interface SettingsChangedListener {
    fun settingsChanged(state: SettingsState)
}

val VIDEO_BACKGROUND_SETTINGS_TOPIC: Topic<SettingsChangedListener> =
    Topic.create("Video Background Settings", SettingsChangedListener::class.java)

/**
 * Persistent application-level storage for plugin settings. The state is saved to
 * `videobackground.xml` in the IDE configuration directory.
 */
@State(
    name = "VideoBackgroundSettings",
    storages = [Storage("videobackground.xml")],
)
class VideoBackgroundSettingsService : PersistentStateComponent<SettingsState> {
    @Volatile
    private var myState: SettingsState = SettingsState()

    override fun getState(): SettingsState = myState

    override fun loadState(state: SettingsState) {
        myState = state.normalized()
    }

    fun currentState(): SettingsState = myState.copy()

    /**
     * Replaces the persisted settings and notifies runtime listeners about the change.
     * Safe to call from the EDT: listeners are expected to offload heavy work.
     */
    fun updateState(newState: SettingsState) {
        val normalized = newState.normalized()
        myState = normalized
        val application = ApplicationManager.getApplication() ?: return
        application.messageBus.syncPublisher(VIDEO_BACKGROUND_SETTINGS_TOPIC)
            .settingsChanged(normalized.copy())
    }
}
