package com.example.videobackground.settings

import com.intellij.util.xmlb.XmlSerializer
import org.jdom.Element
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsStateTest {
    @Test
    fun `defaults match specification`() {
        val state = SettingsState()
        assertEquals(false, state.enabled)
        assertEquals(DisplayMode.FULL_WINDOW, state.displayMode)
        assertEquals("", state.videoPath)
        assertEquals(20, state.opacity)
        assertEquals(2, state.blurRadius)
        assertEquals(0, state.darken)
        assertEquals(FillMode.COVER, state.fillMode)
        assertEquals(24, state.fpsLimit)
        assertEquals(DecodeResolution.R1280x720, state.decodeResolution)
        assertEquals(true, state.pauseOnFocusLoss)
        assertEquals(true, state.pauseOnMinimize)
        assertEquals(true, state.pauseOnPowerSave)
    }

    @Test
    fun `serialize deserialize round trip preserves every setting and key`() {
        val original = SettingsState().apply {
            enabled = true
            displayMode = DisplayMode.EDITOR
            videoPath = "C:/videos/background.webm"
            opacity = 55
            blurRadius = 7
            darken = 33
            fillMode = FillMode.STRETCH
            fpsLimit = 60
            decodeResolution = DecodeResolution.R1920x1080
            pauseOnFocusLoss = false
            pauseOnMinimize = false
            pauseOnPowerSave = false
        }

        val element = XmlSerializer.serialize(original)

        val primitiveKeys = listOf(
            "enabled",
            "displayMode",
            "videoPath",
            "opacity",
            "blurRadius",
            "darken",
            "fpsLimit",
            "pauseOnFocusLoss",
            "pauseOnMinimize",
            "pauseOnPowerSave",
        )
        for (key in primitiveKeys) {
            assertTrue(findValue(element, key) != null, "Serialized XML must contain key '$key': ${element.toString()}")
        }
        assertEquals("true", findValue(element, "enabled"))
        assertEquals("editor", findValue(element, "displayMode"))
        assertEquals("C:/videos/background.webm", findValue(element, "videoPath"))
        assertEquals("55", findValue(element, "opacity"))
        assertEquals("7", findValue(element, "blurRadius"))
        assertEquals("33", findValue(element, "darken"))
        assertEquals("60", findValue(element, "fpsLimit"))
        assertEquals("false", findValue(element, "pauseOnFocusLoss"))
        assertEquals("false", findValue(element, "pauseOnMinimize"))
        assertEquals("false", findValue(element, "pauseOnPowerSave"))
        assertEquals("stretch", findValue(element, "fillMode"))
        assertEquals("1920x1080", findValue(element, "decodeResolution"))

        val restored = XmlSerializer.deserialize(element, SettingsState::class.java)
        assertEquals(original, restored)
    }

    @Test
    fun `fill modes and decode resolutions use specification values`() {
        assertEquals(setOf("fullWindow", "editor"), DisplayMode.entries.map { it.id }.toSet())
        assertEquals(DisplayMode.EDITOR, DisplayMode.fromId("editor"))
        assertEquals(DisplayMode.FULL_WINDOW, DisplayMode.fromId("fullWindow"))
        assertEquals(DisplayMode.FULL_WINDOW, DisplayMode.fromId("unknown"))
        assertEquals(DisplayMode.FULL_WINDOW, DisplayMode.fromId(null))
        assertEquals(setOf("cover", "contain", "stretch"), FillMode.entries.map { it.id }.toSet())
        assertEquals(
            setOf("640x360", "1280x720", "1920x1080", "2560x1440", "original"),
            DecodeResolution.entries.map { it.id }.toSet(),
        )
        assertEquals(FillMode.CONTAIN, FillMode.fromId("contain"))
        assertEquals(FillMode.COVER, FillMode.fromId("unknown"))
        assertEquals(DecodeResolution.R2560x1440, DecodeResolution.fromId("2560x1440"))
        assertEquals(DecodeResolution.R1280x720, DecodeResolution.fromId(null))
    }

    @Test
    fun `decode resolution degrades one step and stops at lowest`() {
        assertEquals(DecodeResolution.R2560x1440, DecodeResolution.ORIGINAL.lower())
        assertEquals(DecodeResolution.R1920x1080, DecodeResolution.R2560x1440.lower())
        assertEquals(DecodeResolution.R1280x720, DecodeResolution.R1920x1080.lower())
        assertEquals(DecodeResolution.R640x360, DecodeResolution.R1280x720.lower())
        assertEquals(null, DecodeResolution.R640x360.lower())
    }

    @Test
    fun `original falls back to 2K only for sources above limits`() {
        assertEquals(DecodeResolution.ORIGINAL, DecodeResolution.ORIGINAL.constrainedFor(2560, 1440))
        assertEquals(DecodeResolution.ORIGINAL, DecodeResolution.ORIGINAL.constrainedFor(1920, 1080))
        assertEquals(DecodeResolution.R2560x1440, DecodeResolution.ORIGINAL.constrainedFor(2561, 1440))
        assertEquals(DecodeResolution.R2560x1440, DecodeResolution.ORIGINAL.constrainedFor(2560, 1441))
        assertEquals(DecodeResolution.R2560x1440, DecodeResolution.ORIGINAL.constrainedFor(3840, 2160))
        assertEquals(DecodeResolution.R2560x1440, DecodeResolution.ORIGINAL.constrainedFor(2160, 3840))
        assertEquals(DecodeResolution.R1280x720, DecodeResolution.R1280x720.constrainedFor(3840, 2160))
        assertEquals(DecodeResolution.ORIGINAL, DecodeResolution.ORIGINAL.constrainedFor(0, 0))
    }

    @Test
    fun `normalization clamps ranges`() {
        val state = SettingsState().apply {
            opacity = 150
            blurRadius = -3
            darken = 300
            fpsLimit = 0
            videoPath = "  /tmp/video.mp4  "
        }
        val normalized = state.normalized()
        assertEquals(100, normalized.opacity)
        assertEquals(0, normalized.blurRadius)
        assertEquals(100, normalized.darken)
        assertEquals(1, normalized.fpsLimit)
        assertEquals("/tmp/video.mp4", normalized.videoPath)
    }

    @Test
    fun `empty xml deserializes to defaults`() {
        val restored = XmlSerializer.deserialize(Element("VideoBackgroundSettings"), SettingsState::class.java)
        assertEquals(SettingsState(), restored)
    }

    private fun findValue(element: Element, key: String): String? {
        element.getAttributeValue(key)?.let { return it }
        for (child in element.children) {
            val childElement = child as Element
            if (childElement.getAttributeValue("name") == key) {
                childElement.getAttributeValue("value")?.let { return it }
            }
            findValue(childElement, key)?.let { return it }
        }
        return null
    }
}
