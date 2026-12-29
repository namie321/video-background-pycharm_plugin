package com.example.videobackground.settings

import com.intellij.util.xmlb.Converter
import com.intellij.util.xmlb.annotations.OptionTag

/**
 * Supported video/animated-image formats.
 */
val SUPPORTED_VIDEO_EXTENSIONS: Set<String> = setOf(
    "mp4", "webm", "mov", "webp", "apng", "avif",
)

enum class FillMode(val id: String, val displayName: String) {
    COVER("cover", "Cover (fill the window, crop overflow)"),
    CONTAIN("contain", "Contain (fit inside, keep aspect ratio)"),
    STRETCH("stretch", "Stretch (fill the window, ignore aspect ratio)");

    companion object {
        fun fromId(id: String?): FillMode =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: COVER
    }
}

/**
 * Where the video layer is shown:
 * - [FULL_WINDOW] covers the entire IDE frame behind all tool windows and controls.
 * - [EDITOR] is restricted to the editor area (editor tabs and editor content).
 */
enum class DisplayMode(val id: String, val displayName: String) {
    FULL_WINDOW("fullWindow", "Full window (entire IDE window)"),
    EDITOR("editor", "Editor area only");

    companion object {
        fun fromId(id: String?): DisplayMode =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: FULL_WINDOW
    }
}

enum class DecodeResolution(val id: String, val maxWidth: Int?, val maxHeight: Int?) {
    R640x360("640x360", 640, 360),
    R1280x720("1280x720", 1280, 720),
    R1920x1080("1920x1080", 1920, 1080),
    R2560x1440("2560x1440", 2560, 1440),
    ORIGINAL("original", null, null);

    /**
     * One step lower than the current decoding resolution, or `null` when already at the lowest step.
     */
    fun lower(): DecodeResolution? = entries.getOrNull(ordinal - 1)

    /**
     * Applies the auto-fallback for [ORIGINAL]: when the source exceeds the highest supported
     * resolution (2560x1440, "2K") on either axis, [R2560x1440] is returned instead.
     * Other selected resolutions are returned unchanged.
     */
    fun constrainedFor(sourceWidth: Int, sourceHeight: Int): DecodeResolution {
        if (this != ORIGINAL || sourceWidth <= 0 || sourceHeight <= 0) return this
        val maxWidth = R2560x1440.maxWidth ?: return this
        val maxHeight = R2560x1440.maxHeight ?: return this
        return if (sourceWidth > maxWidth || sourceHeight > maxHeight) R2560x1440 else this
    }

    companion object {
        fun fromId(id: String?): DecodeResolution =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: R1280x720
    }
}

class FillModeConverter : Converter<FillMode>() {
    override fun fromString(value: String): FillMode = FillMode.fromId(value)
    override fun toString(value: FillMode): String = value.id
}

class DecodeResolutionConverter : Converter<DecodeResolution>() {
    override fun fromString(value: String): DecodeResolution = DecodeResolution.fromId(value)
    override fun toString(value: DecodeResolution): String = value.id
}

class DisplayModeConverter : Converter<DisplayMode>() {
    override fun fromString(value: String): DisplayMode = DisplayMode.fromId(value)
    override fun toString(value: DisplayMode): String = value.id
}

/**
 * Persistent plugin settings. Public fields are serialized as XML attributes by IntelliJ's
 * [com.intellij.util.xmlb.XmlSerializer] using the exact key names from the specification.
 */
class SettingsState {
    @JvmField
    var enabled: Boolean = DEFAULT_ENABLED

    @field:OptionTag(converter = DisplayModeConverter::class)
    @JvmField
    var displayMode: DisplayMode = DEFAULT_DISPLAY_MODE

    @JvmField
    var videoPath: String = DEFAULT_VIDEO_PATH

    @JvmField
    var opacity: Int = DEFAULT_OPACITY

    @JvmField
    var blurRadius: Int = DEFAULT_BLUR_RADIUS

    @JvmField
    var darken: Int = DEFAULT_DARKEN

    @field:OptionTag(converter = FillModeConverter::class)
    @JvmField
    var fillMode: FillMode = DEFAULT_FILL_MODE

    @JvmField
    var fpsLimit: Int = DEFAULT_FPS_LIMIT

    @field:OptionTag(converter = DecodeResolutionConverter::class)
    @JvmField
    var decodeResolution: DecodeResolution = DEFAULT_DECODE_RESOLUTION

    @JvmField
    var pauseOnFocusLoss: Boolean = DEFAULT_PAUSE_ON_FOCUS_LOSS

    @JvmField
    var pauseOnMinimize: Boolean = DEFAULT_PAUSE_ON_MINIMIZE

    @JvmField
    var pauseOnPowerSave: Boolean = DEFAULT_PAUSE_ON_POWER_SAVE

    fun copy(): SettingsState = SettingsState().also { target ->
        target.enabled = enabled
        target.displayMode = displayMode
        target.videoPath = videoPath
        target.opacity = opacity
        target.blurRadius = blurRadius
        target.darken = darken
        target.fillMode = fillMode
        target.fpsLimit = fpsLimit
        target.decodeResolution = decodeResolution
        target.pauseOnFocusLoss = pauseOnFocusLoss
        target.pauseOnMinimize = pauseOnMinimize
        target.pauseOnPowerSave = pauseOnPowerSave
    }

    /**
     * Returns a copy with all numeric values clamped to their allowed ranges.
     */
    fun normalized(): SettingsState = copy().also { target ->
        target.videoPath = target.videoPath.trim()
        target.opacity = target.opacity.coerceIn(0, 100)
        target.blurRadius = target.blurRadius.coerceIn(0, 20)
        target.darken = target.darken.coerceIn(0, 100)
        target.fpsLimit = target.fpsLimit.coerceIn(1, 120)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SettingsState) return false
        return enabled == other.enabled &&
            displayMode == other.displayMode &&
            videoPath == other.videoPath &&
            opacity == other.opacity &&
            blurRadius == other.blurRadius &&
            darken == other.darken &&
            fillMode == other.fillMode &&
            fpsLimit == other.fpsLimit &&
            decodeResolution == other.decodeResolution &&
            pauseOnFocusLoss == other.pauseOnFocusLoss &&
            pauseOnMinimize == other.pauseOnMinimize &&
            pauseOnPowerSave == other.pauseOnPowerSave
    }

    override fun hashCode(): Int {
        var result = enabled.hashCode()
        result = 31 * result + displayMode.hashCode()
        result = 31 * result + videoPath.hashCode()
        result = 31 * result + opacity
        result = 31 * result + blurRadius
        result = 31 * result + darken
        result = 31 * result + fillMode.hashCode()
        result = 31 * result + fpsLimit
        result = 31 * result + decodeResolution.hashCode()
        result = 31 * result + pauseOnFocusLoss.hashCode()
        result = 31 * result + pauseOnMinimize.hashCode()
        result = 31 * result + pauseOnPowerSave.hashCode()
        return result
    }

    override fun toString(): String =
        "SettingsState(enabled=$enabled, displayMode=$displayMode, videoPath='$videoPath', opacity=$opacity, " +
            "blurRadius=$blurRadius, darken=$darken, fillMode=$fillMode, fpsLimit=$fpsLimit, " +
            "decodeResolution=$decodeResolution, pauseOnFocusLoss=$pauseOnFocusLoss, " +
            "pauseOnMinimize=$pauseOnMinimize, pauseOnPowerSave=$pauseOnPowerSave)"

    companion object {
        const val DEFAULT_ENABLED = false
        val DEFAULT_DISPLAY_MODE = DisplayMode.FULL_WINDOW
        const val DEFAULT_VIDEO_PATH = ""
        const val DEFAULT_OPACITY = 20
        const val DEFAULT_BLUR_RADIUS = 2
        const val DEFAULT_DARKEN = 0
        val DEFAULT_FILL_MODE = FillMode.COVER
        const val DEFAULT_FPS_LIMIT = 24
        val DEFAULT_DECODE_RESOLUTION = DecodeResolution.R1280x720
        const val DEFAULT_PAUSE_ON_FOCUS_LOSS = true
        const val DEFAULT_PAUSE_ON_MINIMIZE = true
        const val DEFAULT_PAUSE_ON_POWER_SAVE = true
    }
}
