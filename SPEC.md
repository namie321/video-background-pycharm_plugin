# Video Background Plugin — Technical Specification (implementation reference)

This document describes the implemented plugin and maps the requirements in `spec.txt` to concrete classes and behaviors. It reflects the actual code in this repository.

## 1. Overview

- Plugin ID: `com.example.videobackground`
- Name: `Video Background`
- Target IDE: PyCharm 2025.1+ only (`since-build="251"`, open-ended `until-build`)
- Build system: Gradle 8.13 (Wrapper), IntelliJ Platform Gradle Plugin 2.5.0, Kotlin JVM 2.1.20, JVM toolchain 21
- IDE dependency for compilation/tests: local PyCharm `2025.1.1.1` (`PY-251.25410.159`)
- Media stack: JavaCV 1.5.14 (`javacv`, core `javacpp` 1.5.14, `ffmpeg` 8.1.2-1.5.14) with native classifier jars bundled for `windows-x86_64`, `linux-x86_64`, `linux-arm64`, `macosx-x86_64`, `macosx-arm64`

Only `com.intellij.modules.platform` is declared as a plugin dependency.

## 2. Functional requirements

### 2.1 Playback

- Supported file extensions: `mp4`, `webm`, `mov`, `webp`, `apng`, `avif` (`SUPPORTED_VIDEO_EXTENSIONS` in `SettingsState.kt`).
- Coverage depends on the **display mode** (`DisplayMode`, key `displayMode`, default `fullWindow`):
  - `fullWindow`: the painter is installed on every IDE frame component (`IdeFrame.getComponent()`, i.e. the frame root component), so the video layer spans the entire IDE window behind the project tree, toolbars, editor, tool windows and status bar.
  - `editor`: the painter is installed on the main editor area component (`FileEditorManagerEx.getComponent()` for every open project), so the video layer covers only editor tabs and editor content; side tool windows, toolbars and status bar keep the normal IDE theme background.
- Layer order: painting uses `IdeBackgroundUtil.createTemporaryBackgroundTransform(host, painter, disposable)` with a custom `AbstractPainter`. IntelliJ invokes background painters during root painting before child UI components, so the video never covers editor text or controls.
- Fill modes (`FillMode`): `cover`, `contain`, `stretch`. Geometry is computed by `FillGeometry.compute`.
  - `cover`: `scale = max(targetW/sourceW, targetH/sourceH)`; draws centered with negative or zero offsets, cropping overflow.
  - `contain`: `scale = min(targetW/sourceW, targetH/sourceH)`; draws centered with non-negative offsets (letterbox/pillarbox).
  - `stretch`: independent `scaleX = targetW/sourceW`, `scaleY = targetH/sourceH`, zero offsets.

### 2.2 Visual effects

- **Opacity** (0–100): multiplies the alpha channel by `opacity / 100`; `0` produces a fully transparent image (`BackgroundRenderer.renderFrame` returns a 1×1 transparent image).
- **Blur radius** (0–20 pixels): separable box blur (`BoxBlur.blur`) on ARGB pixels; radius 0 is a no-op.
- **Darkening** (0–100): multiplies RGB by `(100 - darken) / 100`, which is visually equivalent to compositing a semi-transparent black layer over the video (`PixelEffects.applyDarkenAndOpacity`).
- Effects are applied off the EDT on the renderer thread before the frame is published to the painter.

### 2.3 Playback control

- **FPS limit** 1–120, default 24: `FpsLimiter` gates draws using a nanosecond interval `1_000_000_000 / fpsLimit`; `BackgroundRenderer` also schedules its tick at the same interval.
- **Decode resolution limit** (`DecodeResolution`): `640x360`, `1280x720`, `1920x1080`, `2560x1440`, `original`; default `1280x720`. `VideoDecoder.convertAndFit` downscales decoded frames with `FillGeometry.fitWithin` (aspect-preserving, never upscales) on the decoder thread.
- **Pausing** (`PauseController` FSM, states `Running` and `Paused(reasons)`):
  - Focus loss via `ApplicationActivationListener` (`applicationActivated` / `applicationDeactivated`), gated by `pauseOnFocusLoss`.
  - Minimize via `WindowListener` (`windowIconified` / `windowDeiconified`) on all bound IDE frames; minimized means all bound displayable windows are iconified, gated by `pauseOnMinimize`.
  - Power Save Mode via `PowerSaveMode.Listener` subscribed to `PowerSaveMode.TOPIC`, gated by `pauseOnPowerSave`. (`PauseController.kt` exposes a `PowerSaveModeListener` adapter type as named in the specification; the actual extension API in 2025.1 is `com.intellij.ide.PowerSaveMode.Listener`.)
- **Resume rule**: the state is `Running` only when no enabled pause reason is active; when the last reason is cleared the state machine emits `Running`, the decoder is unpaused and the renderer is restarted automatically.
- **Settings UI** (`SettingsConfigurable`, a `SearchableConfigurable`):
  - Location: **Settings → Appearance & Behavior → Video Background** (`parentId="appearance"`, ID `com.example.videobackground.settings`, display name `Video Background`).
  - Swing UI built with `FormBuilder`: enable checkbox, display mode combo (`Full window` / `Editor area only`), path field with file chooser filtered to supported extensions, opacity/blur/darken sliders synchronized with editable numeric text fields (typing a value moves the slider; out-of-range values are clamped on Apply/Enter/focus loss; invalid text reverts), fill mode combo, editable FPS text field, decode resolution combo, and three pause checkboxes. All numeric settings (opacity, blur radius, darken, FPS limit) can be entered directly from the keyboard.
  - **Apply/OK** normalizes values, saves to `VideoBackgroundSettingsService`, and publishes `VIDEO_BACKGROUND_SETTINGS_TOPIC`; `VideoBackgroundService` reacts by updating decoder/renderer live without restart.
  - **Reset** reloads the persisted state; **Cancel** discards edits.

### 2.4 Configuration keys and defaults

Persisted via `SettingsState` (`@State(name = "VideoBackgroundSettings", storages = [Storage("videobackground.xml")])`). Public `@JvmField` fields are serialized as XML attributes with exactly these names. `displayMode`, `fillMode` and `decodeResolution` use `@OptionTag(converter = ...)` converters writing the specification values.

| Key | Type | Range / values | Default |
|---|---|---|---|
| `enabled` | Boolean | `true` / `false` | `false` |
| `displayMode` | Enum | `fullWindow` / `editor` | `fullWindow` |
| `videoPath` | String | file path (trimmed on normalize) | `""` |
| `opacity` | Int | 0–100 | `20` |
| `blurRadius` | Int | 0–20 | `2` |
| `darken` | Int | 0–100 | `0` |
| `fillMode` | Enum | `cover` / `contain` / `stretch` | `cover` |
| `fpsLimit` | Int | 1–120 | `24` |
| `decodeResolution` | Enum | `640x360`, `1280x720`, `1920x1080`, `2560x1440`, `original` | `1280x720` |
| `pauseOnFocusLoss` | Boolean | `true` / `false` | `true` |
| `pauseOnMinimize` | Boolean | `true` / `false` | `true` |
| `pauseOnPowerSave` | Boolean | `true` / `false` | `true` |

## 3. Non-functional requirements

### 3.1 Performance and threading

The plugin owns exactly **three** single-threaded daemon executors:

| Thread | Owner | Responsibility |
|---|---|---|
| `videobg-state` | `VideoBackgroundService.stateExecutor` | Serializes settings application, pause FSM updates and degradation requests |
| `videobg-decoder` | `VideoDecoder.executor` | Opens/reads media with `FFmpegFrameGrabber`, converts frames, downscales to decode cap, offers frames to `FrameBuffer`, paces decoding to source frame rate, waits while paused/stopped |
| `videobg-renderer` | `BackgroundRenderer.scheduler` | Wakes every `1000 / fpsLimit` ms, polls newest frame, scales/fills/blurs/darkens/applies opacity per target window size, publishes prepared frames |

- EDT work is limited to `BackgroundPainter.executePaint`: a single `Graphics2D.drawImage` of a pre-rendered target-sized image per opaque fill region. No decoding, scaling, blur or settings work runs on the EDT.
- `BackgroundPainter.needsRepaint()` returns `true` while a rendered frame is available. This is required because IntelliJ invokes background painters after every opaque fill of a paint pass; `AbstractPainter.paint()` clears its internal flag after the first invocation, so a plain `AbstractPainter` would only paint the first fill and later fills in the same pass would cover the video. IntelliJ's own `ImagePainter` likewise always reports `needsRepaint = true`. (Found and fixed during live PyCharm verification; covered by `BackgroundPainterTest`.)
- `BackgroundPainter.publish`/`clear` trigger repaint with `setNeedsRepaint(true, null)` rather than passing the host component. IntelliJ's `PainterHelper.onNeedsRepaint` treats `component.getBounds()` as a local rectangle; for the editor host `EditorsSplitters` (bounds `x=456, width=846` inside `ThreeComponentsSplitter`) this repainted only `x=456..846`, leaving the left part of the editor with a stale frame. Passing `null` makes `PainterHelper` call `rootComponent.repaint()` for the full host. Covered by `BackgroundPainterTest`.
- Slow-frame feedback is recorded once per `RenderedFrame` (identity), not once per fill invocation, so multiple fills/repaints of the same frame cannot exhaust the 10-frame streak or trigger premature degradation.
- Frame buffer: `FrameBuffer<BufferedImage>` capacity `4` (`FrameBuffer.MAX_CAPACITY`). `offer` is non-blocking and, when full, removes the oldest frame and inserts the newest. `pollLatest` discards older queued frames and returns the newest.
- FPS cap: `FpsLimiter` records the last allowed draw timestamp and rejects early draws; `BackgroundRenderer.tick` additionally skips rendering if the current frame/settings signature has not changed.
- Auto-degradation: `SlowFrameDetector` counts frames where `prepareTime + EDT paint time > 2 × frame interval`. After 10 consecutive slow frames it signals `VideoBackgroundService.handleDegradeRequest`, which lowers the effective decode resolution by one enum step (`DecodeResolution.lower()`, e.g. `original → 2560x1440 → 1920x1080 → 1280x720 → 640x360`; no further change at `640x360`). The override resets on settings/path/resolution changes, and the detector is reset after each trigger until performance is re-evaluated.

### 3.2 Stability

- `VideoBackgroundService` is an application service implementing `Disposable`; on disposal it shuts down all three executors, closes the decoder, disposes the message-bus connection, removes every background painter registration and window listener (`register` disposables are disposed via `Disposer`) and repaints the IDE. Removing/disabling the plugin removes the background completely.
- Because each painter is registered through a per-frame `Disposable`, disabling/unloading the plugin (or disabling the `enabled` setting) removes the temporary background transform and clears painted frames.
- Missing/unreadable/corrupt media: opening or decoding errors are logged as warnings and handled inside the decoder thread (retry on configuration change or after a delay); no exception is thrown on the EDT. The background stays absent while still keeping the IDE responsive.
- Loop behavior: videos restart from the beginning immediately on EOF; single-frame/still images are reloaded with a delay (`STILL_IMAGE_RELOAD_DELAY_MS`) to avoid CPU spin.
- Memory: the buffer holds at most 4 images, the renderer retains one last raw frame plus one prepared frame per target; old frames are released on clear/re-render. Each decoded `Frame` is closed after conversion.

### 3.3 Compatibility

- PyCharm 2025.1+ (build 251+); `plugin.xml` declares `<idea-version since-build="251"/>` and no upper bound.
- Windows x86_64, macOS x86_64/arm64 and Linux x86_64/arm64 native FFmpeg/JavaCPP libraries are packaged in the plugin zip. (FFmpeg 8.1.2-1.5.14 does not publish a `windows-arm64` classifier; Windows arm64 would run under emulation only if a compatible native binary is supplied separately.)
- The build itself targets JVM 21; the plugin bytecode is compiled with the Kotlin 2.1.20 toolchain.

## 4. Architecture mapping

Specification component → implementation:

| Specification | Implementation |
|---|---|
| `VideoBackgroundPlugin (Disposable)` | `VideoBackgroundService : Disposable` (application service registered in `plugin.xml`; coordinates lifecycle and owns decoder/renderer/state threads) |
| `SettingsState (PersistentStateComponent)` | `SettingsState` data class + `VideoBackgroundSettingsService : PersistentStateComponent<SettingsState>` |
| `VideoDecoder` | `VideoDecoder` (single `videobg-decoder` thread) |
| `FrameBuffer` (capacity 4) | `FrameBuffer` (capacity 1..4, default 4; bounded ring-like deque with overwrite-oldest `offer`) |
| `BackgroundRenderer` | `BackgroundRenderer` (single scheduled `videobg-renderer` thread) + `BackgroundPainter : AbstractPainter` |
| `PauseController` FSM | `PauseController` with `PauseState.Running` / `PauseState.Paused(reasons)` and `PauseInputs`/`PausePolicy`; `PowerSaveModeListener` adapter |
| `SettingsConfigurable` Swing UI | `SettingsConfigurable` + private `SettingsPanel` |
| Startup/lifecycle hooks | `AppLifecycleBridge : AppLifecycleListener` (registered via `<applicationListeners>` with topic `com.intellij.ide.AppLifecycleListener`) and `VideoBackgroundStartupActivity : StartupActivity` (`<postStartupActivity>`) |

### Key APIs used

- `com.intellij.openapi.wm.impl.IdeBackgroundUtil.createTemporaryBackgroundTransform(hostComponent: JComponent, painter: Painter, disposable: Disposable)` — installs the temporary background transform/painter for each IDE frame; the per-frame `Disposable` unregisters it. `IdeBackgroundUtil.repaintAllWindows()` is used after cleanup.
- `com.intellij.openapi.util.Disposer` — creates the per-frame registration disposable and disposes it on detach/unload.
- `com.intellij.ide.AppLifecycleListener` — refreshes bound frames when the app starts, a frame is created, or a project frame closes.
- `com.intellij.openapi.application.ApplicationActivationListener` (topic `ApplicationActivationListener.TOPIC`) — focus gained/lost events.
- `com.intellij.ide.PowerSaveMode` and `PowerSaveMode.TOPIC` with `PowerSaveMode.Listener.powerSaveStateChanged()` — Power Save Mode events.
- `java.awt.event.WindowListener` (`WindowAdapter`) — iconified/deiconified/closed events on bound frames.
- `com.intellij.openapi.components.PersistentStateComponent`, `@State`, `@Storage`, `com.intellij.util.xmlb.XmlSerializer`, `@OptionTag(converter = ...)` — persistence.
- `com.intellij.openapi.options.SearchableConfigurable` — settings page.
- `org.bytedeco.javacv.FFmpegFrameGrabber`, `FFmpegFrameRecorder` (tests/smoke only), `Java2DFrameConverter`, `Frame` — decoding/conversion.

### Frame lifecycle (EDT ↔ background threads)

1. `VideoBackgroundService` subscribes to activation, power-save, project open/close and settings topics, and schedules `refreshFrames()` on the EDT.
2. `refreshFrames()` resolves the desired hosts for the current `displayMode`: either all `Window.getWindows()` entries implementing `IdeFrame` with a displayable component (`fullWindow`) or each open project's `FileEditorManagerEx.component` editor area (`editor`). For each new host it attaches a `BackgroundPainter` via `IdeBackgroundUtil.createTemporaryBackgroundTransform(host, painter, registration)` and adds its `RenderTarget` to the renderer; removed/changed hosts (including after a mode switch) are detached, their listener removed, target removed, disposable disposed and repainted. A changing mode triggers an EDT refresh from the state thread. If a project's editor area is not shown yet, a one-shot EDT `SwingTimer` retries briefly (no extra thread); project open/close events also trigger refreshes.
3. `WindowAdapter` events update minimized state, posting `PauseInputs.minimized` to the state thread.
4. On the state thread, `PauseController` emits transitions; `VIDEO_BACKGROUND_SETTINGS_TOPIC` updates apply settings: config → renderer, pause policy → FSM, active/path/resolution → decoder `configure`/`stop` or `updateResolution`.
5. Decoder loops: `FFmpegFrameGrabber` reads frames; frames are converted, downscaled to the effective resolution cap, and offered to `FrameBuffer`; pacing waits between frames using the source frame rate while still waking early on pause/stop/config change.
6. Renderer tick: polls newest frame (or reuses the last raw frame if only config/size changed), renders each visible target's prepared image via `FillGeometry` + `BoxBlur` + `PixelEffects`, wraps it in `RenderedFrame` with timing metadata, and publishes to `BackgroundPainter` (which requests a full-host repaint via `setNeedsRepaint(true, null)`).
7. EDT: `BackgroundPainter.executePaint` draws the latest prepared image at `(0,0)`; paint duration is reported to the renderer's `SlowFrameDetector`.

### Settings persistence flow

`SettingsConfigurable.createComponent()` loads `VideoBackgroundSettingsService.currentState()` into Swing controls. `isModified()` compares `toState().normalized()` with persisted state. `apply()` calls `settingsService.updateState(state)`, which normalizes, stores and publishes on `VIDEO_BACKGROUND_SETTINGS_TOPIC`; the service updates runtime components on the state thread. `reset()` reloads persisted state. The XML storage file is `videobackground.xml`.

## 5. Tests

Unit tests run with JUnit Jupiter 5.11.4 (`./gradlew test`; JUnit 4 is also on the test classpath because IntelliJ's JUnit 5 test-environment initializer references it):

- `settings/SettingsStateTest`:
  - defaults match every key in section 2.4;
  - `XmlSerializer.serialize` contains all key names and exact values (`true`, `editor`, path, numbers, `stretch`, `1920x1080`) and `XmlSerializer.deserialize` round-trips equal state;
  - enum string values (`fullWindow`/`editor`, fill modes, decode resolutions) and conversion fallbacks;
  - degradation steps; range clamping normalization; empty XML defaults.
- `core/FpsLimiterTest`: interval math for 10/24/1/120 FPS and clamping; early draws rejected; draws allowed at/after interval; reset/update behavior; backward-clock reset.
- `core/FillGeometryTest`: cover/contain/stretch scale and offset math for non-square targets and aspect-matching targets; `fitWithin` resolution limiting.
- `core/PauseControllerTest`: combined focus/minimize/power-save reasons, resume only when all clear, transition callback deduplication; disabled policy flags ignored; policy changes triggering pause/auto-resume; duplicate input update suppression.
- `core/FrameBufferTest`: capacity constraints (1–4), overwrite-oldest at >4 offers, `pollLatest` returns newest and discards older frames, clear behavior.
- `core/SlowFrameDetectorTest`: exactly 10 consecutive frames slower than 2× interval trigger once and reset; fast frames reset the streak; strict `>` comparison at 2×; manual reset.
- `core/BackgroundPainterTest`: regression tests that `needsRepaint()` is `false` with no frame, `true` after `publish`, and remains `true` after `paint()` so subsequent opaque fills in the same paint pass still receive the video frame; `publish`/`clear` request a full-host repaint with a null component; `clear()` resets it.

Manual integration checklist is in `README.md` (load MP4, verify UI not obscured, live opacity/blur/darken, pause/resume on focus/minimize/Power Save Mode, background removed on disable, missing-file behavior).

Build verification performed in this repository:

- `./gradlew.bat test buildPlugin` succeeds (28 tests, 0 failures).
- Live verification in PyCharm 2025.1.1.1 via `runIde --args=...\demo\demo-project`:
  - `fullWindow` mode: the animated video is visible behind the project tree, toolbars and editor, text remains readable, and consecutive screenshots show the animation advancing (`demo/working-1.png`, `demo/working-2.png`).
  - `editor` mode: the animated video is visible only in the editor area behind tabs and code; the project tree, toolbars and status bar keep the normal theme background, and consecutive screenshots show the animation advancing (`demo/editor-mode-1.png`, `demo/editor-mode-2.png`).
  - Logs show no startup migration warning, no painter installation errors and no premature resolution degradation.
- `build/distributions/video-background-plugin-1.0.0.zip` contains `video-background-plugin-1.0.0.jar`, `javacv-1.5.14.jar`, `javacpp`/`ffmpeg` core jars and all five platform-native classifier jars.
- A native smoke run using the packaged classpath recorded and decoded a short MP4 with FFmpeg (`6` frames decoded at `160x90`), confirming the bundled Windows x86_64 native libraries load.

## 6. Distribution

- GitHub Releases: attach `build/distributions/video-background-plugin-1.0.0.zip` produced by `buildPlugin`.
- JetBrains Marketplace: upload the same zip, with description (formats, settings, pause conditions, bundled FFmpeg natives), compatibility (PyCharm 2025.1+, build 251+), screenshots and vendor/contact information.
