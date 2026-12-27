package com.example.videobackground.core

import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity

/**
 * Ensures the background service is initialized and existing frames are picked up
 * as soon as a project is opened, including when the plugin was installed dynamically.
 */
class VideoBackgroundStartupActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        VideoBackgroundService.getInstance().requestRefreshFrames()
    }
}
