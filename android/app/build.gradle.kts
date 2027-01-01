import org.gradle.api.GradleException
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val generatedOnnxAssetsDir = layout.buildDirectory.dir("generated/onnxAssets")
val generatedWebAdminAssetsDir = layout.buildDirectory.dir("generated/webAdminAssets")
val generatedSharedConfigAssetsDir = layout.buildDirectory.dir("generated/sharedConfigAssets")

val debugKeystorePath = System.getenv("ANDROID_DEBUG_KEYSTORE_FILE").orEmpty().trim()
val isGithubActions = System.getenv("GITHUB_ACTIONS") == "true"
if (isGithubActions && debugKeystorePath.isEmpty()) {
    throw GradleException(
        "ANDROID_DEBUG_KEYSTORE_FILE is required in GitHub Actions so debug APKs use the persistent keystore.",
    )
}

val prodCloudBaseUrl = "https://api.mipohome.com"
val stagingCloudBaseUrl = "https://staging-api.mipohome.com"
val mipoCloudBaseUrlOverride = providers.gradleProperty("mipoCloudBaseUrl")
    .orNull
    ?.trim()
    ?.trimEnd('/')
    .orEmpty()
val nonProdCloudBaseUrl = mipoCloudBaseUrlOverride.ifBlank { stagingCloudBaseUrl }
val hasCloudBaseUrlOverride = mipoCloudBaseUrlOverride.isNotEmpty()

fun escapeBuildConfigString(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"")

val bundleOnnxModel by tasks.registering {
    val modelFilename = "yolo26n-pose.onnx"
    val workspaceCachedModel = rootProject.file("../../.toolchain/models/$modelFilename")
    val homeCachedModel = File(System.getProperty("user.home"), ".cache/openmipo/$modelFilename")
    val outDir = generatedOnnxAssetsDir
    val preloadModel = providers.gradleProperty("preloadModel")
        .map { it.equals("true", ignoreCase = true) }
        .orElse(false)

    outputs.dir(outDir)

    doLast {
        val dir = outDir.get().asFile
        dir.mkdirs()
        // Remove any legacy cached model files from generated assets
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name != modelFilename) f.delete()
        }
        val destFile = File(dir, modelFilename)
        val cachedSource = listOf(workspaceCachedModel, homeCachedModel)
            .firstOrNull { it.isFile && it.length() > 1_000_000L }

        if (cachedSource != null) {
            Files.copy(cachedSource.toPath(), destFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            logger.lifecycle("OpenMipo: bundled cached $modelFilename into APK assets (${destFile.length()} bytes).")
        } else if (preloadModel.get()) {
            val url = URI("https://huggingface.co/onnx-community/yolo26n-pose-ONNX/resolve/main/onnx/model.onnx").toURL()
            val tmpFile = File(dir, "$modelFilename.part")
            logger.lifecycle("OpenMipo: downloading $modelFilename (-PpreloadModel=true)...")
            url.openStream().use { input ->
                Files.copy(input, tmpFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            Files.move(tmpFile.toPath(), destFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            logger.lifecycle("OpenMipo: preloaded $modelFilename into APK assets (${destFile.length()} bytes).")
        } else {
            if (destFile.exists()) {
                destFile.delete()
            }
            logger.lifecycle("OpenMipo: no local cached $modelFilename; app will download model on first launch.")
        }
    }
}

val bundleWebAdminAssets by tasks.registering(Sync::class) {
    from(rootProject.file("../web-admin")) {
        exclude("README.md")
    }
    from(rootProject.file("../locales")) {
        include("*.json")
        into("locales")
    }
    into(generatedWebAdminAssetsDir.map { it.dir("web-admin") })
}

val bundleSharedConfig by tasks.registering(Sync::class) {
    from(rootProject.file("../config")) {
        exclude("README.md", "README.zh-CN.md")
    }
    into(generatedSharedConfigAssetsDir.map { it.dir("config") })
}

android {
    namespace = "com.openmipo.hub"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.openmipo.hub"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (debugKeystorePath.isNotEmpty()) {
            getByName("debug") {
                storeFile = file(debugKeystorePath)
                storePassword = System.getenv("ANDROID_DEBUG_KEYSTORE_PASSWORD").orEmpty()
                keyAlias = System.getenv("ANDROID_DEBUG_KEY_ALIAS").orEmpty().ifBlank { "androiddebugkey" }
                keyPassword = System.getenv("ANDROID_DEBUG_KEY_PASSWORD").orEmpty()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Release builds stay permanently pinned to production and ignore -PmipoCloudBaseUrl.
            buildConfigField("String", "CLOUD_BASE_URL", "\"${escapeBuildConfigString(prodCloudBaseUrl)}\"")
            buildConfigField("boolean", "ALLOW_CLOUD_URL_OVERRIDE", "false")
            buildConfigField("boolean", "CLOUD_URL_OVERRIDDEN", "false")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            buildConfigField("String", "CLOUD_BASE_URL", "\"${escapeBuildConfigString(nonProdCloudBaseUrl)}\"")
            buildConfigField("boolean", "ALLOW_CLOUD_URL_OVERRIDE", "true")
            buildConfigField("boolean", "CLOUD_URL_OVERRIDDEN", hasCloudBaseUrlOverride.toString())
            if (debugKeystorePath.isNotEmpty()) {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
        create("staging") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".debug.staging"
            versionNameSuffix = "-staging"
            matchingFallbacks += listOf("debug")
            buildConfigField("String", "CLOUD_BASE_URL", "\"${escapeBuildConfigString(nonProdCloudBaseUrl)}\"")
            buildConfigField("boolean", "ALLOW_CLOUD_URL_OVERRIDE", "true")
            buildConfigField("boolean", "CLOUD_URL_OVERRIDDEN", hasCloudBaseUrlOverride.toString())
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            assets.srcDir(generatedOnnxAssetsDir)
            assets.srcDir(generatedWebAdminAssetsDir)
            assets.srcDir(generatedSharedConfigAssetsDir)
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

tasks.named("preBuild") {
    dependsOn(bundleOnnxModel, bundleWebAdminAssets, bundleSharedConfig)
}

tasks.matching { it.name == "assembleDebug" }.configureEach {
    doLast {
        val apkDir = layout.buildDirectory.dir("outputs/apk/debug").get().asFile
        val builtApk = apkDir.listFiles()?.firstOrNull { it.extension == "apk" }
        if (builtApk != null && builtApk.isFile) {
            val distDir = rootProject.file("dist").apply { mkdirs() }
            val destApk = File(distDir, "openmipo-hub-debug.apk")
            Files.copy(builtApk.toPath(), destApk.toPath(), StandardCopyOption.REPLACE_EXISTING)
            logger.lifecycle("OpenMipo: copied Debug APK -> ${destApk.absolutePath} (${destApk.length() / 1024} KB)")
        }
    }
}

tasks.matching { it.name == "assembleStaging" }.configureEach {
    doLast {
        val apkDir = layout.buildDirectory.dir("outputs/apk/staging").get().asFile
        val builtApk = apkDir.listFiles()?.firstOrNull { it.extension == "apk" }
        if (builtApk != null && builtApk.isFile) {
            val distDir = rootProject.file("dist").apply { mkdirs() }
            val destApk = File(distDir, "openmipo-hub-staging.apk")
            Files.copy(builtApk.toPath(), destApk.toPath(), StandardCopyOption.REPLACE_EXISTING)
            logger.lifecycle("OpenMipo: copied Staging APK -> ${destApk.absolutePath} (${destApk.length() / 1024} KB)")
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.rtsp)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.onnxruntime.android)
    implementation(libs.okhttp)
    implementation(libs.androidx.security.crypto)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}
