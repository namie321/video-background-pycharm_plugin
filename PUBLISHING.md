# Publishing and releases

- GitHub repository: <https://github.com/namie321/video-background-pycharm_plugin>
- JetBrains Marketplace page: <https://plugins.jetbrains.com/plugin/37858-video-background>
- JetBrains Marketplace plugin ID: `io.github.namie321.videobackground`

The code is pushed to the `main` branch. The built plugin archive is kept locally in
`release\video-background-plugin-1.0.0.zip` (ignored by Git) and attached to the GitHub Release
`v1.0.0`. Version 1.0.0 was uploaded to JetBrains Marketplace as plugin 37858.

## Installing

- **JetBrains Marketplace:** <https://plugins.jetbrains.com/plugin/37858-video-background>
- **GitHub Release:** download `video-background-plugin-1.0.0.zip` from
  <https://github.com/namie321/video-background-pycharm_plugin/releases>, then in PyCharm open
  **Settings → Plugins → ⚙ → Install Plugin from Disk...** and select the zip.

## Releasing a new version

1. Update the version in `build.gradle.kts` (both `version = "..."` and
   `pluginConfiguration { version = "..." }`).
2. Run tests and build the archive:

   ```powershell
   $env:GRADLE_USER_HOME = "C:\gradle-home"   # only needed on systems with non-ASCII user paths
   .\gradlew.bat test buildPlugin
   ```

3. Copy `build/distributions/video-background-plugin-<version>.zip` to `release/`.
4. Commit the version bump, push to GitHub, create a tag `v<version>` and attach the zip to the
   GitHub Release.
5. Upload the same zip on JetBrains Marketplace (**Upload new version** on the plugin page, or via
   the upload API with a permanent token from <https://plugins.jetbrains.com/author/me/tokens>).

## Publishing to JetBrains Marketplace

Version 1.0.0 has already been uploaded manually at
<https://plugins.jetbrains.com/plugin/37858-video-background> (plugin ID `io.github.namie321.videobackground`,
vendor `namie`, license MIT, free). Further versions can be uploaded on the plugin page or via the
upload API (`POST https://plugins.jetbrains.com/api/updates/upload`, permanent token from
<https://plugins.jetbrains.com/author/me/tokens>, form fields `pluginId=37858` and `file=@<zip>`).

The GitHub Actions workflow `.github/workflows/build.yml` runs tests and builds the plugin on every
push or pull request using PyCharm Community 2025.1. The built zip is available as a workflow
artifact.
