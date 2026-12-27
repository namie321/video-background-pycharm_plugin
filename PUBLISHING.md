# Publishing and releases

- GitHub repository: <https://github.com/namie321/video-background-pycharm_plugin>
- JetBrains Marketplace plugin ID: `io.github.namie321.videobackground`

The code is already pushed to the `main` branch. The built plugin archive is kept locally in
`release\video-background-plugin-1.0.0.zip` (ignored by Git) and attached to the GitHub Release
`v1.0.0`.

## Installing from a GitHub Release

Download `video-background-plugin-1.0.0.zip` from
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

## Publishing to JetBrains Marketplace (first upload)

1. Sign in at <https://plugins.jetbrains.com> with your JetBrains Account.
2. Create/select your Vendor profile (`namie321`) and accept the JetBrains Marketplace Developer
   Agreement.
3. Upload `release\video-background-plugin-1.0.0.zip` (127 MB, below the 400 MB limit).
4. Fill in the plugin page: license **MIT** with a link to the GitHub repository, category/tags,
   screenshots from `demo/`, free price, PyCharm 2025.1+ (build 251+).
5. Submit for review. After the JetBrains team approves the plugin, it becomes available in
   **Settings → Plugins → Marketplace** in PyCharm.

The GitHub Actions workflow `.github/workflows/build.yml` runs tests and builds the plugin on every
push or pull request using PyCharm Community 2025.1. The built zip is available as a workflow
artifact.
