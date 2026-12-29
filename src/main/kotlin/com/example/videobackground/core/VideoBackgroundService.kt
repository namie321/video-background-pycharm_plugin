package com.example.videobackground.core

import com.example.videobackground.settings.DecodeResolution
import com.example.videobackground.settings.DisplayMode
import com.example.videobackground.settings.SettingsChangedListener
import com.example.videobackground.settings.SettingsState
import com.example.videobackground.settings.VIDEO_BACKGROUND_SETTINGS_TOPIC
import com.example.videobackground.settings.VideoBackgroundSettingsService
import com.intellij.ide.PowerSaveMode
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationActivationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ProjectManagerListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.impl.IdeBackgroundUtil
import com.intellij.util.messages.MessageBusConnection
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.lang.management.ManagementFactory
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import javax.swing.JComponent
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Application-level coordinator that owns exactly three worker threads:
 * `videobg-state`, `videobg-decoder` and `videobg-renderer`.
 *
 * It wires together the persistent settings, the pause state machine, the FFmpeg
 * decoder, the frame buffer, the renderer and IntelliJ's temporary background
 * transforms on every IDE frame.
 */
class VideoBackgroundService : Disposable {
    private val application = ApplicationManager.getApplication()
    private val logger = Logger.getInstance(VideoBackgroundService::class.java)

    private val workerThreads = CopyOnWriteArrayList<Thread>()
    private val threadBean = ManagementFactory.getThreadMXBean()

    private fun newWorkerThread(name: String, runnable: Runnable): Thread =
        Thread(runnable, name).apply {
            isDaemon = true
            workerThreads.add(this)
        }

    private fun workerCpuTimeNanos(): Long {
        if (!threadBean.isThreadCpuTimeSupported) return -1L
        if (!threadBean.isThreadCpuTimeEnabled) {
            val enabled = runCatching {
                threadBean.isThreadCpuTimeEnabled = true
                threadBean.isThreadCpuTimeEnabled
            }.getOrDefault(false)
            if (!enabled) return -1L
        }
        var total = 0L
        var found = false
        for (thread in workerThreads) {
            val id = thread.threadId()
            if (id <= 0) continue
            val time = try {
                threadBean.getThreadCpuTime(id)
            } catch (_: Throwable) {
                -1L
            }
            if (time >= 0) {
                total += time
                found = true
            }
        }
        return if (found) total else -1L
    }

    private val stateExecutor = Executors.newSingleThreadExecutor { runnable ->
        newWorkerThread("videobg-state", runnable)
    }
    private val frameBuffer = FrameBuffer<BufferedImage>(FrameBuffer.MAX_CAPACITY)
    private val decoder = VideoDecoder(
        buffer = frameBuffer,
        logger = logger,
        onSourceOpened = { path, width, height ->
            postState { handleSourceOpened(path, width, height) }
        },
        threadFactory = { runnable -> newWorkerThread("videobg-decoder", runnable) },
    )
    private val renderer = BackgroundRenderer(
        buffer = frameBuffer,
        onDegradeRequested = { postState { handleDegradeRequest() } },
        logger = logger,
        threadFactory = { runnable -> newWorkerThread("videobg-renderer", runnable) },
        cpuTimeNanos = { workerCpuTimeNanos() },
        onThrottleFactorChanged = { throttleFactor ->
            postState { decoder.setThrottleFactor(throttleFactor) }
        },
    )

    private val settingsService = application.getService(VideoBackgroundSettingsService::class.java)
    private val busConnection: MessageBusConnection = application.messageBus.connect()

    // EDT-confined state.
    private val bindings = LinkedHashMap<JComponent, FrameBinding>()
    private var minimizedState = false
    private var editorRetryTimer: Timer? = null
    private var editorRetryAttempts = 0

    // State-executor-confined state (currentSettings is also read on the EDT).
    @Volatile
    private var currentSettings = SettingsState()
    private var active = false
    private var degradeResolution: DecodeResolution? = null
    private var lastSourceDimensions: SourceDimensions? = null
    private var pauseInputs = PauseInputs()
    private lateinit var pauseController: PauseController

    @Volatile
    private var disposed = false

    init {
        val initial = settingsService.currentState()
        currentSettings = initial.normalized()
        val initiallyActive = runCatching { application.isActive }.getOrDefault(true)
        val initialPowerSave = runCatching { PowerSaveMode.isEnabled() }.getOrDefault(false)
        pauseInputs = PauseInputs(
            focusLost = !initiallyActive,
            minimized = false,
            powerSave = initialPowerSave,
        )
        pauseController = PauseController(
            initialPolicy = PausePolicy(
                pauseOnFocusLoss = initial.pauseOnFocusLoss,
                pauseOnMinimize = initial.pauseOnMinimize,
                pauseOnPowerSave = initial.pauseOnPowerSave,
            ),
            initialInputs = pauseInputs,
            onStateChanged = { state -> applyPauseState(state) },
        )

        subscribeToMessageBus()

        postState {
            applyPauseState(pauseController.state)
            applySettings(initial, forceReset = true)
        }
        requestRefreshFrames()
    }

    private fun subscribeToMessageBus() {
        busConnection.subscribe(ApplicationActivationListener.TOPIC, object : ApplicationActivationListener {
            override fun applicationActivated(ideFrame: IdeFrame) {
                postState { updatePauseInputs { it.copy(focusLost = false) } }
            }

            override fun applicationDeactivated(ideFrame: IdeFrame) {
                postState { updatePauseInputs { it.copy(focusLost = true) } }
            }
        })

        busConnection.subscribe(PowerSaveMode.TOPIC, PowerSaveModeListener {
            val enabled = runCatching { PowerSaveMode.isEnabled() }.getOrDefault(false)
            postState { updatePauseInputs { it.copy(powerSave = enabled) } }
        })

        busConnection.subscribe(ProjectManager.TOPIC, object : ProjectManagerListener {
            override fun projectOpened(project: Project) = requestRefreshFrames()

            override fun projectClosed(project: Project) = requestRefreshFrames()
        })

        busConnection.subscribe(
            VIDEO_BACKGROUND_SETTINGS_TOPIC,
            SettingsChangedListener { state ->
                postState { applySettings(state, forceReset = false) }
            },
        )
    }

    private fun postState(action: () -> Unit) {
        if (disposed) return
        try {
            stateExecutor.execute {
                if (!disposed) action()
            }
        } catch (_: RejectedExecutionException) {
            // State executor is already shut down during disposal.
        }
    }

    // ----- State machine / runtime control (state thread) -----

    private fun updatePauseInputs(transform: (PauseInputs) -> PauseInputs) {
        pauseInputs = transform(pauseInputs)
        pauseController.updateInputs(pauseInputs)
    }

    private fun applyPauseState(state: PauseState) {
        val paused = state is PauseState.Paused
        decoder.setPaused(paused)
        updateRendererRunning()
    }

    private fun updateRendererRunning() {
        val shouldRun = active && pauseController.state is PauseState.Running
        renderer.setRunning(shouldRun)
    }

    private fun applySettings(incoming: SettingsState, forceReset: Boolean) {
        val normalized = incoming.normalized()
        val previous = currentSettings
        val wasActive = active
        val activeChanged = normalized.enabled != previous.enabled
        val pathChanged = normalized.videoPath != previous.videoPath
        val resolutionChanged = normalized.decodeResolution != previous.decodeResolution
        val displayModeChanged = normalized.displayMode != previous.displayMode

        currentSettings = normalized
        active = normalized.enabled && normalized.videoPath.isNotBlank()

        if (!active || pathChanged) {
            lastSourceDimensions = null
        }
        if (!active || pathChanged || resolutionChanged || activeChanged || displayModeChanged) {
            degradeResolution = null
        }

        renderer.resetPerformance()
        renderer.updateConfig(
            RendererConfig(
                fpsLimit = normalized.fpsLimit,
                opacity = normalized.opacity,
                blurRadius = normalized.blurRadius,
                darken = normalized.darken,
                fillMode = normalized.fillMode,
            ),
        )

        pauseController.updatePolicy(
            PausePolicy(
                pauseOnFocusLoss = normalized.pauseOnFocusLoss,
                pauseOnMinimize = normalized.pauseOnMinimize,
                pauseOnPowerSave = normalized.pauseOnPowerSave,
            ),
        )

        if (active) {
            val effective = effectiveResolution()
            if (!wasActive || pathChanged) {
                decoder.stop()
                frameBuffer.clear()
                renderer.clearFrames()
            }
            decoder.configure(normalized.videoPath, effective.maxWidth, effective.maxHeight)
            if (forceReset) {
                frameBuffer.clear()
                renderer.clearFrames()
            }
        } else {
            decoder.stop()
            if (wasActive || forceReset) {
                frameBuffer.clear()
                renderer.clearFrames()
            }
        }

        updateRendererRunning()

        if (displayModeChanged) {
            requestRefreshFrames()
        }
        limitOriginalResolutionIfNeeded()
    }

    private fun effectiveResolution(): DecodeResolution {
        val configured = currentSettings.decodeResolution
        val degraded = degradeResolution
        return if (degraded != null && degraded.ordinal < configured.ordinal) degraded else configured
    }

    private fun handleDegradeRequest() {
        if (disposed || !active) {
            renderer.resetPerformance()
            return
        }
        val current = effectiveResolution()
        val next = current.lower()
        if (next != null) {
            degradeResolution = next
            decoder.updateResolution(next.maxWidth, next.maxHeight)
            logger.info("Video background is running slowly: decode resolution lowered to ${next.id}")
        }
        renderer.resetPerformance()
    }

    private fun handleSourceOpened(path: String, width: Int, height: Int) {
        if (disposed) return
        val state = settingsService.currentState()
        if (!state.enabled || state.videoPath != path) return
        lastSourceDimensions = SourceDimensions(path, width, height)
        limitOriginalResolutionIfNeeded()
    }

    /**
     * When `original` is selected for a file larger than the highest supported resolution
     * (2560x1440), persist the `2560x1440` setting so the UI and decoder both use 2K.
     */
    private fun limitOriginalResolutionIfNeeded() {
        if (disposed) return
        val state = settingsService.currentState()
        if (!state.enabled || state.videoPath.isBlank()) return
        if (state.decodeResolution != DecodeResolution.ORIGINAL) return
        val source = lastSourceDimensions ?: return
        if (source.path != state.videoPath) return
        val limited = state.decodeResolution.constrainedFor(source.width, source.height)
        if (limited == state.decodeResolution) return
        logger.info(
            "Video background source '${source.path}' is ${source.width}x${source.height}, " +
                "above the 2560x1440 limit; decode resolution changed from original to ${limited.id}",
        )
        val updated = state.copy()
        updated.decodeResolution = limited
        settingsService.updateState(updated)
    }

    // ----- Frame registration (EDT) -----

    fun requestRefreshFrames() {
        if (disposed) return
        val refresh = Runnable { if (!disposed) refreshFrames() }
        try {
            application.invokeLater(refresh)
        } catch (_: Throwable) {
            // Application is shutting down.
        }
    }

    private fun refreshFrames() {
        if (disposed) return

        val mode = currentSettings.displayMode
        val desired = collectDesiredHosts(mode)

        var changed = false
        val iterator = bindings.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val existing = entry.value
            if (desired[entry.key] !== existing.frame) {
                iterator.remove()
                detachBinding(existing, repaint = true)
                changed = true
            }
        }

        for ((host, frame) in desired) {
            if (bindings.containsKey(host)) continue
            if (attachBinding(host, frame)) {
                changed = true
            }
        }

        if (changed) {
            updateMinimizedState()
        }
        scheduleEditorRetryIfNeeded(mode, desired)
    }

    /**
     * Resolves the host components for the current display mode.
     *
     * - FULL_WINDOW: every displayable [IdeFrame] root pane.
     * - EDITOR: the main editor area (`FileEditorManagerEx.component`) of every
     *   open project, which contains the editor tabs and editor content but not
     *   tool windows, toolbars or the status bar.
     */
    private fun collectDesiredHosts(mode: DisplayMode): LinkedHashMap<JComponent, IdeFrame> {
        val desired = LinkedHashMap<JComponent, IdeFrame>()
        if (mode == DisplayMode.EDITOR) {
            for (project in ProjectManager.getInstance().openProjects) {
                if (project.isDisposed) continue
                val host = runCatching {
                    (FileEditorManager.getInstance(project) as? FileEditorManagerEx)?.component
                }.getOrNull() ?: continue
                if (!host.isShowing) continue
                val window = SwingUtilities.getWindowAncestor(host) as? Window ?: continue
                val frame = window as? IdeFrame ?: continue
                if (!window.isDisplayable) continue
                desired.putIfAbsent(host, frame)
            }
        } else {
            for (window in Window.getWindows()) {
                if (window !is IdeFrame || !window.isDisplayable) continue
                val host: JComponent = window.component ?: continue
                desired.putIfAbsent(host, window)
            }
        }
        return desired
    }

    /**
     * The editor area may not be created/shown yet when a project is still opening.
     * Retry briefly (on the EDT via a one-shot Swing timer) until every open project
     * has its host attached. No extra thread is created.
     */
    private fun scheduleEditorRetryIfNeeded(mode: DisplayMode, desired: Map<JComponent, IdeFrame>) {
        editorRetryTimer?.stop()
        editorRetryTimer = null
        if (mode != DisplayMode.EDITOR) {
            editorRetryAttempts = 0
            return
        }
        val openProjects = ProjectManager.getInstance().openProjects.count { !it.isDisposed }
        if (openProjects == 0 || desired.size >= openProjects) {
            editorRetryAttempts = 0
            return
        }
        if (editorRetryAttempts >= MAX_EDITOR_RETRIES) return
        editorRetryAttempts++
        val timer = Timer(EDITOR_RETRY_DELAY_MS) {
            editorRetryTimer = null
            if (!disposed) refreshFrames()
        }
        timer.isRepeats = false
        editorRetryTimer = timer
        timer.start()
    }

    private fun attachBinding(host: JComponent, frame: IdeFrame): Boolean {
        val window = frame as? Window
        val target = renderer.createTarget(host)
        val registration = Disposer.newDisposable("VideoBackgroundFrame")
        val listener = object : WindowAdapter() {
            override fun windowIconified(e: WindowEvent?) = onWindowStateChanged()

            override fun windowDeiconified(e: WindowEvent?) = onWindowStateChanged()

            override fun windowClosed(e: WindowEvent?) = requestRefreshFrames()
        }

        window?.addWindowListener(listener)
        try {
            IdeBackgroundUtil.createTemporaryBackgroundTransform(host, target.painter, registration)
        } catch (t: Throwable) {
            logger.warn("Cannot install video background painter", t)
            window?.removeWindowListener(listener)
            runCatching { Disposer.dispose(registration) }
            return false
        }

        renderer.addTarget(target)
        bindings[host] = FrameBinding(host, frame, window, target, registration, listener)
        return true
    }

    private fun detachBinding(binding: FrameBinding, repaint: Boolean) {
        binding.window?.removeWindowListener(binding.windowListener)
        renderer.removeTarget(binding.target)
        runCatching { Disposer.dispose(binding.registration) }
        if (repaint) {
            binding.window?.repaint()
            runCatching { IdeBackgroundUtil.repaintAllWindows() }
        }
    }

    private fun onWindowStateChanged() {
        if (disposed) return
        updateMinimizedState()
    }

    private fun updateMinimizedState() {
        val windows = bindings.values.mapNotNull { it.window }
        val minimized = windows.isNotEmpty() && windows.all { isMinimized(it) }
        if (minimized != minimizedState) {
            minimizedState = minimized
            postState { updatePauseInputs { it.copy(minimized = minimized) } }
        }
    }

    private fun isMinimized(window: Window): Boolean =
        window is java.awt.Frame && (window.extendedState and java.awt.Frame.ICONIFIED) != 0

    // ----- Disposal -----

    override fun dispose() {
        if (disposed) return
        disposed = true

        runCatching { stateExecutor.shutdownNow() }
        runCatching { decoder.close() }
        runCatching { busConnection.dispose() }
        runCatching { renderer.shutdown() }

        val cleanup = Runnable {
            editorRetryTimer?.stop()
            editorRetryTimer = null
            editorRetryAttempts = 0
            for (binding in bindings.values.toList()) {
                detachBinding(binding, repaint = false)
            }
            bindings.clear()
            runCatching { IdeBackgroundUtil.repaintAllWindows() }
        }

        if (application.isDispatchThread) {
            cleanup.run()
        } else {
            val posted = runCatching { application.invokeLater(cleanup) }.isSuccess
            if (!posted) {
                cleanup.run()
            }
        }
    }

    private data class SourceDimensions(
        val path: String,
        val width: Int,
        val height: Int,
    )

    private class FrameBinding(
        val host: JComponent,
        val frame: IdeFrame,
        val window: Window?,
        val target: RenderTarget,
        val registration: Disposable,
        val windowListener: WindowAdapter,
    )

    companion object {
        private const val EDITOR_RETRY_DELAY_MS = 250
        private const val MAX_EDITOR_RETRIES = 40

        fun getInstance(): VideoBackgroundService =
            ApplicationManager.getApplication().getService(VideoBackgroundService::class.java)
    }
}
