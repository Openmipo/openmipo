import java.io.File

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// WSL2 /mnt/* performance optimization: redirect thousands of intermediate compiler outputs to native
// Linux tmpfs (/tmp/openmipo-gradle-build) to avoid 9p cross-OS small-file latency.
// Override with -PlocalBuildDir=true to keep build/ inside the project folder.
val useInTreeBuildDir = providers.gradleProperty("localBuildDir")
    .map { it.equals("true", ignoreCase = true) }
    .orElse(false)
    .get()

if (!useInTreeBuildDir && rootDir.absolutePath.startsWith("/mnt/")) {
    val fastRoot = File("/tmp/openmipo-gradle-build")
    allprojects {
        layout.buildDirectory.set(File(fastRoot, name))
    }
}
