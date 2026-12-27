# Video Background Plugin for PyCharm

A PyCharm plugin that plays a video or animated image as a background layer of the IDE, with two display modes:

- **Full window** (default) — the media covers the entire IDE window, behind all UI (project tree, toolbars, editor, tool windows, status bar), so editor text and controls stay fully readable.
- **Editor** — the media is restricted to the editor area (editor tabs and editor content); tool windows, toolbars and the status bar keep the normal IDE background.

The plugin uses JavaCV/FFmpeg for decoding and IntelliJ's `IdeBackgroundUtil.createTemporaryBackgroundTransform` for painting. Native FFmpeg libraries for Windows, macOS and Linux are bundled in the plugin archive.

## Installation

- **JetBrains Marketplace:** <https://plugins.jetbrains.com/plugin/37858-video-background> — in PyCharm open **Settings → Plugins → Marketplace**, search for **Video Background** and click **Install**.
- **GitHub Release:** download `video-background-plugin-1.0.0.zip` from <https://github.com/namie321/video-background-pycharm_plugin/releases> and use **Settings → Plugins → ⚙ → Install Plugin from Disk...**.

## Requirements

- PyCharm 2025.1 or newer (build `251+`, plugin `until-build` is open-ended)
- JDK 21 for building
- Gradle Wrapper 8.13 (included in this repository)

The build uses the local PyCharm installation at
`C:/Program Files/JetBrains/PyCharm 2025.1.1.1` when it exists. If your PyCharm is installed elsewhere
(or you build on CI), the build automatically falls back to downloading PyCharm Community 2025.1 from
JetBrains repositories; you can also point the `localPycharm` variable in `build.gradle.kts` at your
own installation.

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

- All decoding and image processing runs off the EDT; the EDT only executes a single prepared `drawImage` per repaint.
- Three daemon threads are used in total: `videobg-state` (pause/state/settings), `videobg-decoder` (FFmpeg decode) and `videobg-renderer` (scaling, blur, darken, opacity).
- The frame buffer holds at most 4 frames and never blocks: when full, the oldest frame is overwritten.
- Output FPS is limited by `fpsLimit`.
- If 10 consecutive frames take longer than `2 × frame interval` (preparation + EDT paint), the effective decode resolution is automatically lowered by one step.

> **CPU load warning:** decoding, scaling, blur and darkening all run on the CPU. High-resolution or high-FPS videos, large blur radii and large IDE windows can noticeably increase CPU usage, fan noise and laptop battery drain, and may cause UI lag on weaker machines. Start with a modest `fpsLimit` (24 or lower), a `decodeResolution` of `1280x720` or lower and a small `blurRadius`, and keep `pauseOnFocusLoss`, `pauseOnMinimize` and `pauseOnPowerSave` enabled. If the IDE becomes sluggish, reduce these settings or disable the background.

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
build/distributions/video-background-plugin-1.0.0.zip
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
2. In PyCharm open **Settings → Plugins → ⚙ → Install Plugin from Disk...**
3. Select `build/distributions/video-background-plugin-1.0.0.zip`.
4. Restart PyCharm if prompted.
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

See [SPEC.md](SPEC.md) for the detailed technical specification and implementation mapping.

## Demo project and screenshots

`demo/` contains a ready-to-use demonstration:

- `demo/demo.mp4` — looping 12-second 960x540 animated MP4 (recorded with the bundled FFmpeg).
- `demo/demo-project/` — small PyCharm project (`main.py`, `README.md`) used to show the background behind real UI.
- `demo/working-1.png`, `demo/working-2.png` — full-window mode screenshots of the `runIde` instance taken 1.2 s apart, showing the animated background behind the project tree, toolbars and editor while text stays readable.
- `demo/editor-mode-1.png`, `demo/editor-mode-2.png` — editor-mode screenshots taken 1.2 s apart, showing the same animation restricted to the editor area while the project tree and toolbars stay on the normal theme background.

Run the demo with `runIde` and configure **Settings → Appearance & Behavior → Video Background** with `videoPath=...\demo\demo.mp4`, `opacity=38`, `blurRadius=2`, `darken=8`, `fpsLimit=24`, `decodeResolution=1280x720`, and either **Full window** or **Editor area only**:

```powershell
.\gradlew.bat runIde --args="D:\studying\it\project\demo\demo-project"
```

## Project layout

```
build.gradle.kts / settings.gradle.kts / gradle.properties
gradlew / gradlew.bat / gradle/wrapper/
src/main/resources/META-INF/plugin.xml
src/main/kotlin/com/example/videobackground/
  core/       FrameBuffer, FpsLimiter, FillGeometry, VideoDecoder,
              BackgroundRenderer, BackgroundPainter, PauseController,
              SlowFrameDetector, BoxBlur/ImageEffects, VideoBackgroundService,
              AppLifecycleBridge, VideoBackgroundStartupActivity
  settings/   SettingsState (+ enums/converters), VideoBackgroundSettingsService,
              SettingsConfigurable
src/test/kotlin/com/example/videobackground/
  core/       FpsLimiterTest, FillGeometryTest, PauseControllerTest,
              FrameBufferTest, SlowFrameDetectorTest, BackgroundPainterTest
  settings/   SettingsStateTest
demo/         demo.mp4, demo-project/, working-1.png, working-2.png,
              editor-mode-1.png, editor-mode-2.png
```

## Distribution

- **GitHub Releases**: <https://github.com/namie321/video-background-pycharm_plugin/releases> (zip produced by `buildPlugin`).
- **JetBrains Marketplace**: <https://plugins.jetbrains.com/plugin/37858-video-background> (PyCharm 2025.1+, build 251+).

The plugin descriptor declares only `com.intellij.modules.platform`, so it can be installed in PyCharm 2025.1+ without extra plugin dependencies.

Step-by-step GitHub publishing instructions are in [PUBLISHING.md](PUBLISHING.md).

## License

[MIT](LICENSE)
