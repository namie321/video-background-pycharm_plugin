plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.1.20"
    id("org.jetbrains.intellij.platform") version "2.5.0"
}

group = "com.example"
version = "1.0.1"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

// FFmpeg/JavaCPP natives are bundled for every desktop platform supported by the plugin.
val nativePlatforms = listOf(
    "windows-x86_64",
    "linux-x86_64",
    "linux-arm64",
    "macosx-x86_64",
    "macosx-arm64",
)

// Use the locally installed PyCharm when available (keeps offline builds fast);
// otherwise resolve PyCharm Community from JetBrains repositories (e.g. on CI).
val localPycharm = file("C:/Program Files/JetBrains/PyCharm 2025.1.1.1")

dependencies {
    intellijPlatform {
        // The plugin targets IntelliJ Platform 2025.1+ (build 251+); PyCharm is used as the local build/test IDE.
        if (localPycharm.isDirectory) {
            local(localPycharm)
        } else {
            pycharmCommunity("2025.1")
        }
    }

    // Only the JavaCV core and the FFmpeg preset are required; other presets
    // (OpenCV, OpenBLAS, etc.) are deliberately excluded to keep the plugin small.
    implementation("org.bytedeco:javacv:1.5.14") {
        isTransitive = false
    }
    implementation("org.bytedeco:javacpp:1.5.14")
    implementation("org.bytedeco:ffmpeg:8.1.2-1.5.14") {
        isTransitive = false
    }

    nativePlatforms.forEach { platform ->
        runtimeOnly("org.bytedeco:javacpp:1.5.14:$platform")
        runtimeOnly("org.bytedeco:ffmpeg:8.1.2-1.5.14:$platform")
    }

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    // IntelliJ's JUnit 5 test-environment initializer references JUnit 4 types.
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

kotlin {
    jvmToolchain(21)
}

intellijPlatform {
    instrumentCode = false
    buildSearchableOptions = false

    pluginConfiguration {
        id = "io.github.namie321.videobackground"
        name = "Video Background for JetBrains IDEs"
        version = "1.0.1"

        ideaVersion {
            sinceBuild = "251"
            untilBuild = provider { null }
        }
    }
}

tasks {
    test {
        useJUnitPlatform()
    }
}
