# Video Background for JetBrains IDEs

A plugin for IntelliJ Platform-based JetBrains IDEs (IntelliJ IDEA, PyCharm, WebStorm, PhpStorm, GoLand, CLion, RubyMine, Rider, DataGrip, RustRover, Aqua and others) that plays a video or animated image as a background layer of the IDE, with two display modes:

- **Full window** (default) — the media covers the entire IDE window, behind all UI (project tree, toolbars, editor, tool windows, status bar), so editor text and controls stay fully readable.
- **Editor** — the media is restricted to the editor area (editor tabs and editor content); tool windows, toolbars and the status bar keep the normal IDE background.

The plugin uses JavaCV/FFmpeg for decoding and IntelliJ's public global Swing graphics transform (`JBSwingUtilities.addGlobalCGTransform`) for painting. Native FFmpeg libraries for Windows, macOS and Linux are bundled in the plugin archive.

## Installation

- **JetBrains Marketplace:** <https://plugins.jetbrains.com/plugin/37858-video-background> — in your IDE open **Settings → Plugins → Marketplace**, search for **Video Background for JetBrains IDEs** and click **Install**.
- **GitHub Release:** download `video-background-plugin-1.0.1.zip` from <https://github.com/namie321/video-background-for-jetbrains-ides/releases> and use **Settings → Plugins → ⚙ → Install Plugin from Disk...**.

## Requirements

- Any IntelliJ Platform-based IDE 2025.1 or newer (build `251+`, plugin `until-build` is open-ended): IntelliJ IDEA, PyCharm, WebStorm, PhpStorm, GoLand, CLion, RubyMine, Rider, DataGrip, RustRover, Aqua and other compatible JetBrains products
- JDK 21 for building
- Gradle Wrapper 8.13 (included in this repository)

The build uses the local PyCharm installation at
`C:/Program Files/JetBrains/PyCharm 2025.1.1.1` as its IntelliJ Platform SDK when it exists. If PyCharm is installed elsewhere
(or you build on CI), the build automatically falls back to downloading PyCharm Community 2025.1 from
JetBrains repositories; you can also point the `localPycharm` variable in `build.gradle.kts` at your
own IntelliJ Platform IDE installation.

## Supported formats

`mp4`, `webm`, `mov`, `webp`, `apng`, `avif`.

Actual decoding depends on the capabilities of the bundled FFmpeg build. Single-frame images (for example a static WebP/AVIF) are shown as a still background; animations and videos loop.

## Settings

Open:

**Settings → Appearance & Behavior → Video Background**

| Key | Type | Range / values | Default |
|---|---|---|---|
| `enabled` | Boolean | `true` / `false` | `false` |
| `displayMode` | Enum | `fullWindow`, `editor` | `fullWindow` |
| `videoPath` | String | path to a media file | `""` |
| `opacity` | Int | 0–100 (%) | `20` |
| `blurRadius` | Int | 0–20 (pixels) | `2` |
| `darken` | Int | 0–100 (%) | `0` |
| `fillMode` | Enum | `cover`, `contain`, `stretch` | `cover` |
| `fpsLimit` | Int | 1–120 | `24` |
| `decodeResolution` | Enum | `640x360`, `1280x720`, `1920x1080`, `2560x1440`, `original` | `1280x720` |
| `pauseOnFocusLoss` | Boolean | `true` / `false` | `true` |
| `pauseOnMinimize` | Boolean | `true` / `false` | `true` |
| `pauseOnPowerSave` | Boolean | `true` / `false` | `true` |

All changes are applied live when you press **Apply** or **OK**; no IDE restart is required. Settings are persisted to `videobackground.xml` in the IDE configuration directory.

When `original` is selected and the opened file exceeds the maximum supported resolution (2560×1440 / 2K) on either axis, the plugin automatically switches `decodeResolution` to `2560x1440` and persists that change.

All numeric settings (**Opacity**, **Blur radius**, **Darken**, **FPS limit**) can be entered directly from the keyboard in their text fields; the sliders for opacity, blur and darken stay synchronized with the typed value. Out-of-range numbers are clamped to the allowed range, and invalid text reverts to the last valid value on Enter, focus loss or **Apply**.

### Display modes

- **`fullWindow`** — installs the background painter on the IDE frame root component, covering the whole window (project tree, toolbars, editor, tool windows, status bar).
- **`editor`** — installs the background painter on the main editor area (`FileEditorManagerEx.component`), so the video is visible only behind editor tabs and code; side tool windows, toolbars and status bar remain untouched.

Switching **Display mode** in settings immediately detaches the previous host and attaches the other one while playback keeps running.

### Fill modes

- **cover** — proportional scaling, overflow is cropped, the whole window is filled.
- **contain** — proportional scaling, the entire video is visible, empty margins are left where needed.
- **stretch** — non-proportional scaling to fill the window on both axes.

### Pausing and auto-resume

Playback pauses when any enabled condition is active:

- the IDE window loses focus (`pauseOnFocusLoss`);
- the IDE window is minimized (`pauseOnMinimize`);
- Power Save Mode is enabled (`pauseOnPowerSave`).

Playback resumes automatically as soon as all active pause conditions are cleared.

### Performance behavior

- All decoding and image processing runs off the EDT; the EDT only executes a single opaque 1:1 `drawImage` per repaint.
- Three daemon plugin threads are used in total: `videobg-state` (pause/state/settings), `videobg-decoder` (FFmpeg decode with up to two native decode threads) and `videobg-renderer` (scaling, blur, darken, opacity).
- The frame buffer holds at most 4 frames and never blocks: when full, the oldest frame is overwritten.
- Output FPS is limited by `fpsLimit`; missed frame slots are skipped instead of catching up in a burst.
- The achievable frame rate is bounded by the source video's own frame rate: a 30 fps source renders at most 30 unique frames per second.
- Frames are composed at the exact host window resolution with a fused two-pass bilinear resample and preblended darken, opacity and host background color into an opaque `TYPE_INT_RGB` image. Prepared frames are pooled and reused; nothing is downscaled or upscaled on the EDT, so video detail is preserved in large windows.
- Decoding uses FFmpeg's native scaler to the selected `decodeResolution`.
- An adaptive CPU budget measures the plugin's own worker, native decode and EDT CPU time and keeps it below 20% of total machine CPU capacity where possible: it throttles output and decode frame rate step by step and recovers gradually once usage drops. Render resolution is never reduced.
- If 10 consecutive frames take longer than `2 × frame interval` (preparation + EDT paint), the frame rate is lowered by one step; resolution is preserved.

> **CPU load warning:** decoding, scaling, blur and darkening all run on the CPU. The adaptive CPU budget throttles the frame rate to keep the plugin's own load within 20% of total machine CPU capacity where possible, but high-resolution videos, large blur radii and large IDE windows can still use a noticeable share of weaker CPUs. The rendered frame rate cannot exceed the source video's own frame rate (a 30 fps video stays at 30 fps), so use a higher-frame-rate source if you want more than 30 fps. Start with a modest `fpsLimit` (24 or lower), a `decodeResolution` of `1280x720` or lower and a small `blurRadius`, and keep `pauseOnFocusLoss`, `pauseOnMinimize` and `pauseOnPowerSave` enabled. If the IDE becomes sluggish, reduce these settings or disable the background.

## Build, test and run

```powershell
# Windows
.\gradlew.bat test
.\gradlew.bat buildPlugin

# macOS / Linux
./gradlew test
./gradlew buildPlugin
```

`buildPlugin` creates:

```
build/distributions/video-background-plugin-1.0.1.zip
```

The zip is roughly 130 MB because it bundles FFmpeg native libraries for all supported desktop platforms.

Run a development IDE instance with the plugin installed:

```powershell
.\gradlew.bat runIde
```

> **Windows note:** If Gradle fails with `Could not find or load main class worker.org.gradle.process.internal.worker.GradleWorkerMain`, set `GRADLE_USER_HOME` to an ASCII-only path before running Gradle, for example:
>
> ```powershell
> $env:GRADLE_USER_HOME = "C:\gradle-home"
> .\gradlew.bat test
> ```
>
> This is a Gradle worker classpath issue on systems whose user profile path contains non-ASCII characters.

### Installing the built plugin

1. Run `buildPlugin`.
2. In your IDE open **Settings → Plugins → ⚙ → Install Plugin from Disk...**
3. Select `build/distributions/video-background-plugin-1.0.1.zip`.
4. Restart the IDE if prompted.
5. Configure the background under **Settings → Appearance & Behavior → Video Background**.

## Manual integration checklist (`runIde`)

1. Open a project and select an `.mp4` file in the settings, enable the background and press **Apply**.
2. Verify the video covers the whole IDE window (**Full window**) and does not cover editor text, toolbars, tool windows or the status bar.
3. Switch **Display mode** to **Editor area only** and apply; verify the video is now visible only behind the editor area while the project tree, toolbars and status bar show the normal IDE background. Switch back to **Full window** and verify full coverage again.
4. Change **opacity**, **blur** and **darken** with the background running; verify the effect updates in real time without restart.
5. Switch **fill mode** between cover/contain/stretch and verify framing.
6. Switch to another application; playback pauses. Return focus; playback resumes automatically.
7. Minimize the IDE window; playback pauses. Restore it; playback resumes.
8. Enable Power Save Mode (or simulate it); playback pauses. Disable it; playback resumes.
9. Disable the plugin in **Settings → Plugins** (or turn off `enabled`); the background and all visual effects disappear and the normal IDE background is restored.
10. Point `videoPath` at a missing or invalid file; verify the IDE stays responsive, no EDT exception is thrown and the background simply stays absent.

## Project layout

```
build.gradle.kts / settings.gradle.kts / gradle.properties
gradlew / gradlew.bat / gradle/wrapper/
src/main/resources/META-INF/plugin.xml
src/main/kotlin/com/example/videobackground/
  core/       FrameBuffer, FpsLimiter, FillGeometry, VideoDecoder,
              BackgroundRenderer, BackgroundPainter, BackgroundTransform,
              PauseController, SlowFrameDetector, BoxBlur/ImageEffects,
              VideoBackgroundService, AppLifecycleBridge,
              VideoBackgroundStartupActivity
  settings/   SettingsState (+ enums/converters), VideoBackgroundSettingsService,
              SettingsConfigurable
src/test/kotlin/com/example/videobackground/
  core/       FpsLimiterTest, FillGeometryTest, PauseControllerTest,
              FrameBufferTest, SlowFrameDetectorTest, BackgroundPainterTest
  settings/   SettingsStateTest
```

## Distribution

- **GitHub Releases**: <https://github.com/namie321/video-background-for-jetbrains-ides/releases> (zip produced by `buildPlugin`).
- **JetBrains Marketplace**: <https://plugins.jetbrains.com/plugin/37858-video-background> (IntelliJ Platform 2025.1+, build 251+).

The plugin descriptor declares only `com.intellij.modules.platform`, so it can be installed in any IntelliJ Platform-based IDE 2025.1+ without extra plugin dependencies. The build and automated verification use PyCharm 2025.1.1.1 as the reference IDE.

## License

[MIT](LICENSE)
