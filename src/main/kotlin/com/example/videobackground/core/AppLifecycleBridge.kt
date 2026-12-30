package com.example.videobackground.core

import com.intellij.ide.AppLifecycleListener

/**
 * Application lifecycle hook that bootstraps the background service and refreshes
 * frame registrations when IDE windows are created or closed.
 */
class AppLifecycleBridge : AppLifecycleListener {
    override fun appFrameCreated(commandLineArgs: List<String>) {
        VideoBackgroundService.getInstance().requestRefreshFrames()
    }

    override fun welcomeScreenDisplayed() {
        VideoBackgroundService.getInstance().requestRefreshFrames()
    }

    override fun projectFrameClosed() {
        VideoBackgroundService.getInstance().requestRefreshFrames()
    }
}
