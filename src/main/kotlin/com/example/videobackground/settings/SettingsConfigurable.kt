package com.example.videobackground.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JSlider
import javax.swing.SwingConstants
import javax.swing.event.ChangeListener
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Settings page shown under `Settings -> Appearance & Behavior -> Video Background`.
 */
class SettingsConfigurable : SearchableConfigurable {
    private var panel: SettingsPanel? = null

    private val settingsService: VideoBackgroundSettingsService
        get() = ApplicationManager.getApplication().getService(VideoBackgroundSettingsService::class.java)

    override fun getId(): String = ID

    override fun getDisplayName(): String = "Video Background"

    override fun createComponent(): JComponent {
        val created = SettingsPanel(settingsService.currentState())
        panel = created
        return created.component
    }

    override fun isModified(): Boolean {
        val current = panel ?: return false
        return current.toState().normalized() != settingsService.currentState()
    }

    override fun apply() {
        val current = panel ?: return
        val state = current.toState().normalized()
        settingsService.updateState(state)
        current.load(state)
    }

    override fun reset() {
        panel?.load(settingsService.currentState())
    }

    override fun disposeUIResources() {
        panel = null
    }

    companion object {
        const val ID = "com.example.videobackground.settings"
    }
}

private fun numericField(value: Int): JBTextField = JBTextField(value.toString(), 4).apply {
    horizontalAlignment = SwingConstants.RIGHT
}

private fun numericWithSuffix(field: JBTextField, suffix: String): JPanel =
    JPanel(BorderLayout(4, 0)).apply {
        add(field, BorderLayout.CENTER)
        add(JLabel(suffix), BorderLayout.EAST)
    }

private fun parseClamped(text: String, min: Int, max: Int, fallback: Int): Int =
    text.trim().toIntOrNull()?.coerceIn(min, max) ?: fallback

private class SettingsPanel(initial: SettingsState) {
    private val enabledBox = JCheckBox("Enable video background", initial.enabled)
    private val pathField = JBTextField(initial.videoPath)
    private val browseButton = JButton("Browse...")

    private val opacitySlider = JSlider(0, 100, initial.opacity.coerceIn(0, 100))
    private val opacityField = numericField(initial.opacity.coerceIn(0, 100))
    private val blurSlider = JSlider(0, 20, initial.blurRadius.coerceIn(0, 20))
    private val blurField = numericField(initial.blurRadius.coerceIn(0, 20))
    private val darkenSlider = JSlider(0, 100, initial.darken.coerceIn(0, 100))
    private val darkenField = numericField(initial.darken.coerceIn(0, 100))

    private val displayModeCombo = JComboBox(DisplayMode.entries.map { it.displayName }.toTypedArray())
    private val fillModeCombo = JComboBox(FillMode.entries.map { it.displayName }.toTypedArray())
    private val fpsField = numericField(initial.fpsLimit.coerceIn(1, 120))
    private val decodeResolutionCombo = JComboBox(DecodeResolution.entries.map { it.id }.toTypedArray())

    private val pauseFocusBox = JCheckBox("Pause when the IDE window loses focus", initial.pauseOnFocusLoss)
    private val pauseMinimizeBox = JCheckBox("Pause when the IDE window is minimized", initial.pauseOnMinimize)
    private val pausePowerSaveBox = JCheckBox("Pause in Power Save Mode", initial.pauseOnPowerSave)

    // Prevents slider <-> text field feedback loops while values are synchronized.
    private var syncing = false
    private var lastValidFps = initial.fpsLimit.coerceIn(1, 120)

    val component: JComponent

    init {
        bindSliderAndField(opacitySlider, opacityField, 0, 100)
        bindSliderAndField(blurSlider, blurField, 0, 20)
        bindSliderAndField(darkenSlider, darkenField, 0, 100)
        bindStandaloneField(fpsField, 1, 120)

        browseButton.addActionListener { chooseVideoFile() }

        val pathPanel = JPanel(BorderLayout(8, 0)).apply {
            add(pathField, BorderLayout.CENTER)
            add(browseButton, BorderLayout.EAST)
        }

        val pausePanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(pauseFocusBox)
            add(pauseMinimizeBox)
            add(pausePowerSaveBox)
            alignmentX = Component.LEFT_ALIGNMENT
        }
        pauseFocusBox.alignmentX = Component.LEFT_ALIGNMENT
        pauseMinimizeBox.alignmentX = Component.LEFT_ALIGNMENT
        pausePowerSaveBox.alignmentX = Component.LEFT_ALIGNMENT

        component = FormBuilder.createFormBuilder()
            .addComponent(enabledBox)
            .addLabeledComponent("Video file:", pathPanel)
            .addSeparator()
            .addLabeledComponent("Opacity:", sliderRow(opacitySlider, opacityField, "%"))
            .addLabeledComponent("Blur radius:", sliderRow(blurSlider, blurField, "px"))
            .addLabeledComponent("Darken:", sliderRow(darkenSlider, darkenField, "%"))
            .addLabeledComponent("Display mode:", displayModeCombo)
            .addLabeledComponent("Fill mode:", fillModeCombo)
            .addLabeledComponent("FPS limit:", numericWithSuffix(fpsField, "fps"))
            .addLabeledComponent("Decode resolution:", decodeResolutionCombo)
            .addSeparator()
            .addLabeledComponent("Pause:", pausePanel)
            .addComponentFillVertically(JPanel(), 0)
            .panel

        load(initial)
    }

    private fun bindSliderAndField(slider: JSlider, field: JBTextField, min: Int, max: Int) {
        fun commitField() {
            val parsed = parseClamped(field.text, min, max, slider.value)
            syncing = true
            try {
                field.text = parsed.toString()
                slider.value = parsed
            } finally {
                syncing = false
            }
        }

        slider.addChangeListener(ChangeListener {
            if (syncing) return@ChangeListener
            syncing = true
            try {
                field.text = slider.value.toString()
            } finally {
                syncing = false
            }
        })

        field.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = fieldEdited()

            override fun removeUpdate(e: DocumentEvent?) = fieldEdited()

            override fun changedUpdate(e: DocumentEvent?) = fieldEdited()

            private fun fieldEdited() {
                if (syncing) return
                val parsed = field.text.trim().toIntOrNull() ?: return
                syncing = true
                try {
                    slider.value = parsed.coerceIn(min, max)
                } finally {
                    syncing = false
                }
            }
        })

        field.addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent?) = commitField()
        })
        field.addActionListener { commitField() }
    }

    private fun bindStandaloneField(field: JBTextField, min: Int, max: Int) {
        fun commitField() {
            val parsed = parseClamped(field.text, min, max, lastValidFps)
            lastValidFps = parsed
            if (field.text != parsed.toString()) {
                field.text = parsed.toString()
            }
        }
        field.addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent?) = commitField()
        })
        field.addActionListener { commitField() }
    }

    private fun sliderRow(slider: JSlider, field: JBTextField, suffix: String): JPanel {
        slider.preferredSize = Dimension(340, slider.preferredSize.height)
        return JPanel(BorderLayout(8, 0)).apply {
            add(slider, BorderLayout.CENTER)
            add(numericWithSuffix(field, suffix), BorderLayout.EAST)
        }
    }

    private fun chooseVideoFile() {
        val descriptor = FileChooserDescriptorFactory.createSingleFileDescriptor()
            .withTitle("Select Video Background")
            .withFileFilter { virtualFile ->
                val extension = virtualFile.extension?.lowercase()
                extension != null && extension in SUPPORTED_VIDEO_EXTENSIONS
            }
        val chosen = FileChooser.chooseFile(descriptor, null, null)
        if (chosen != null) {
            pathField.text = chosen.path
        }
    }

    fun load(state: SettingsState) {
        syncing = true
        try {
            enabledBox.isSelected = state.enabled
            pathField.text = state.videoPath
            val opacity = state.opacity.coerceIn(0, 100)
            val blur = state.blurRadius.coerceIn(0, 20)
            val darken = state.darken.coerceIn(0, 100)
            val fps = state.fpsLimit.coerceIn(1, 120)
            lastValidFps = fps
            opacitySlider.value = opacity
            opacityField.text = opacity.toString()
            blurSlider.value = blur
            blurField.text = blur.toString()
            darkenSlider.value = darken
            darkenField.text = darken.toString()
            displayModeCombo.selectedIndex = state.displayMode.ordinal
            fillModeCombo.selectedIndex = state.fillMode.ordinal
            fpsField.text = fps.toString()
            decodeResolutionCombo.selectedIndex = state.decodeResolution.ordinal
            pauseFocusBox.isSelected = state.pauseOnFocusLoss
            pauseMinimizeBox.isSelected = state.pauseOnMinimize
            pausePowerSaveBox.isSelected = state.pauseOnPowerSave
        } finally {
            syncing = false
        }
    }

    fun toState(): SettingsState = SettingsState().also { state ->
        state.enabled = enabledBox.isSelected
        state.videoPath = pathField.text.trim()
        state.opacity = parseClamped(opacityField.text, 0, 100, opacitySlider.value)
        state.blurRadius = parseClamped(blurField.text, 0, 20, blurSlider.value)
        state.darken = parseClamped(darkenField.text, 0, 100, darkenSlider.value)
        state.displayMode =
            DisplayMode.entries.getOrElse(displayModeCombo.selectedIndex) { DisplayMode.FULL_WINDOW }
        state.fillMode = FillMode.entries.getOrElse(fillModeCombo.selectedIndex) { FillMode.COVER }
        state.fpsLimit = parseClamped(fpsField.text, 1, 120, lastValidFps)
        state.decodeResolution =
            DecodeResolution.entries.getOrElse(decodeResolutionCombo.selectedIndex) { DecodeResolution.R1280x720 }
        state.pauseOnFocusLoss = pauseFocusBox.isSelected
        state.pauseOnMinimize = pauseMinimizeBox.isSelected
        state.pauseOnPowerSave = pausePowerSaveBox.isSelected
    }
}
