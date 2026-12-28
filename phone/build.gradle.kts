// The phone app: choosing or installing the server, sign-up, chat by text, voice and images, models and settings,
// linking the watch, the server owner's settings (gateway, Codex LB accounts). Everything
// it shares with the watch (API client, synced dialogs, chat, renderer) lives in :core.
import java.util.Properties
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The watch app travels inside the phone app: a release build carries the watch's release APK as the asset
// watch/fullskat-watch.apk (stored uncompressed), which Settings -> Install the watch app puts on the watch over
// wireless debugging. Debug builds (unit tests, screenshots) do not build the watch app; their installer says so.
abstract class BundleWatchApk : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val apkDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val fileSystem: FileSystemOperations

    @TaskAction
    fun bundle() {
        val apks = apkDir.get().asFile.listFiles { f -> f.extension == "apk" }.orEmpty()
        check(apks.size == 1) { "Expected one watch APK in ${apkDir.get().asFile}, found ${apks.map { it.name }}" }
        fileSystem.sync {
            from(apks[0]) {
                into("watch")
                rename { "fullskat-watch.apk" }
            }
            into(outputDir)
        }
    }
}

// Wired by task path and output folder only (no access to the :app project object), so the configuration cache holds.
val bundleWatchApk = tasks.register<BundleWatchApk>("bundleWatchApk") {
    dependsOn(":app:assembleRelease")
    apkDir.set(rootProject.layout.projectDirectory.dir("app/build/outputs/apk/release"))
}

// The server travels inside the phone app too: its installer (first launch -> Install FullSkat on a VDS) uploads the
// asset fullskat-server.tgz, made from this repository's server/ (code and pyproject only), and installs it there.
// Not ".tar.gz": the asset merger gunzips every *.gz asset and drops the extension, so the app would find a plain
// fullskat-server.tar under another name.
val bundleServer = tasks.register<Tar>("bundleServer") {
    compression = Compression.GZIP
    archiveFileName.set("fullskat-server.tgz")
    destinationDirectory.set(layout.buildDirectory.dir("intermediates/serverArchive"))
    from(rootProject.layout.projectDirectory.dir("server")) {
        include("pyproject.toml", "README.md", "fullskat_server/**")
        exclude("**/__pycache__/**", "**/*.pyc")
    }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// Puts the archive into a variant's generated assets. A Tar task cannot be wired in directly: its output folder is
// not a tracked output, so the asset merge would neither run it nor wait for it (and a clean build had no archive).
abstract class ServerAsset : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val archive: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val fileSystem: FileSystemOperations

    @TaskAction
    fun copy() {
        fileSystem.sync {
            from(archive)
            into(outputDir)
        }
    }
}

// FullSkat Lite for Xiaomi (Redmi Watch 6, HyperOS/Vela) travels inside the phone app too, as the asset
// watch/fullskat-lite.rpk. CI builds it from vela/ (npm ci && npm run build) before Gradle; a build without
// vela/dist (a plain local build) simply carries no rpk, and the Xiaomi installer says so.
abstract class BundleLiteRpk : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val rpks: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val fileSystem: FileSystemOperations

    @TaskAction
    fun bundle() {
        val found = rpks.files.filter { it.isFile }
        check(found.size <= 1) { "Expected at most one rpk in vela/dist, found ${found.map { it.name }}" }
        fileSystem.sync {
            found.firstOrNull()?.let { rpk ->
                from(rpk) {
                    into("watch")
                    rename { "fullskat-lite.rpk" }
                }
            }
            into(outputDir)
        }
    }
}

val bundleLiteRpk = tasks.register<BundleLiteRpk>("bundleLiteRpk") {
    rpks.from(rootProject.layout.projectDirectory.dir("vela/dist").asFileTree.matching { include("*.rpk") })
    outputDir.set(layout.buildDirectory.dir("generated/liteAssets"))
}

// GigaAM-v4, the phone's speech model, is not in the APK: Settings downloads it from the GitHub release that CI
// publishes (job gigaam-model, tools/gigaam/model.properties names the release).
val gigaam = Properties().apply {
    rootProject.layout.projectDirectory.file("tools/gigaam/model.properties").asFile.inputStream().use { load(it) }
}

// Release signing: uses a keystore from environment variables (CI secrets) when present,
// otherwise falls back to the debug keystore so every build produces an installable APK.
val releaseKeystore = System.getenv("FULLSKAT_KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.exists() }

android {
    namespace = "com.fullskat.phone"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.fullskat.phone"
        minSdk = 31
        targetSdk = 37
        versionCode = (System.getenv("FULLSKAT_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("FULLSKAT_VERSION_NAME") ?: "1.0.0"
        // 64-bit ARM only: almost every phone on Android 12+ is arm64 (32-bit ARM would add ~13 MB, mostly ONNX Runtime), and
        // Conscrypt and SPAKE2 (the watch installer) ship x86 libraries we do not need either. The watch app keeps
        // armeabi-v7a: several Wear OS watches run 32-bit apps.
        ndk { abiFilters += listOf("arm64-v8a") }
        buildConfigField(
            "String",
            "GIGAAM_URL",
            "\"https://github.com/${gigaam.getProperty("repository")}/releases/download/${gigaam.getProperty("tag")}/\"",
        )
        buildConfigField("String", "GIGAAM_TAG", "\"${gigaam.getProperty("tag")}\"")
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = System.getenv("FULLSKAT_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("FULLSKAT_KEY_ALIAS")
                keyPassword = System.getenv("FULLSKAT_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (releaseKeystore != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        localeFilters += listOf("en", "ru")
        // The bundled watch APK is compressed inside already; stored as is, it is copied out without inflating.
        noCompress += "apk"
    }

    sourceSets { getByName("test") { kotlin.directories += "../core/src/sharedTest/java" } }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // ./gradlew :phone:testDebugUnitTest -Pscreenshots renders the screens to phone/build/screenshots (see PhoneScreenshotTest).
                // Robolectric (screenshots, and the tests of plain Android screens) reaches into JDK internals (Java 17+).
                it.jvmArgs(
                    "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                )
                // ./gradlew :phone:testDebugUnitTest -Pgigaam=<dir> runs GigaAmStreamTest on a model made by tools/gigaam/export.py.
                providers.gradleProperty("gigaam").orNull?.let { dir -> it.systemProperty("fullskat.gigaam.dir", dir) }
                // -Pemulator=<speech.wav> -Pinterop=<server> with it: LiteEmulatorTest, FullSkat Lite on the Vela emulator.
                providers.gradleProperty("emulator").orNull?.let { wav -> it.systemProperty("fullskat.emulator.wav", wav) }
                providers.gradleProperty("interop").orNull?.let { url -> it.systemProperty("fullskat.interop.url", url) }
                if (providers.gradleProperty("screenshots").isPresent) {
                    it.systemProperty("fullskat.screenshots", "true")
                    it.systemProperty("roborazzi.test.record", "true")
                    it.maxHeapSize = "3g"
                }
            }
        }
    }

    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/*.version", "kotlin/**", "DebugProbesKt.bin")
        // BouncyCastle's post-quantum tables and certificate-path report texts (1.4 MB): the installer uses neither.
        resources.excludes += setOf("org/bouncycastle/pqc/**", "org/bouncycastle/x509/*.properties", "org/bouncycastle/pkix/*.properties")
        // Conscrypt's TLS library is stored compressed (a smaller APK); the installer unpacks only the phone's own ABI.
        jniLibs.useLegacyPackaging = true
    }
}

// Robolectric brings the desktop Conscrypt for its own TLS; the Android one (same classes, Android-only native library)
// would shadow it in JVM tests and fail to load.
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "org.conscrypt", module = "conscrypt-android")
    // The same for ONNX Runtime: JVM tests use the desktop build (same API, natives for the build machine).
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(bundleWatchApk, BundleWatchApk::outputDir)
        variant.sources.assets?.addGeneratedSourceDirectory(bundleLiteRpk, BundleLiteRpk::outputDir)
    }
    onVariants { variant ->
        val serverAsset = tasks.register<ServerAsset>("serverAsset${variant.name.replaceFirstChar { it.uppercase() }}") {
            archive.set(bundleServer.flatMap { it.archiveFile })
        }
        variant.sources.assets?.addGeneratedSourceDirectory(serverAsset, ServerAsset::outputDir)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.androidx.exifinterface)
    implementation(libs.kotlinx.coroutines.android)
    // Installing the watch app over wireless debugging: the ADB client with pairing (libadb-android, used under
    // Apache-2.0; it brings BouncyCastle and SPAKE2), Conscrypt for TLS 1.3, BouncyCastle PKIX for the client certificate.
    implementation(libs.libadb.android)
    implementation(libs.conscrypt.android)
    implementation(libs.bouncycastle.pkix)
    // Linking the watch over the Wear OS data layer (Bluetooth, or Wi-Fi and the cloud when the watch is away).
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.play.services)
    // Installing the server on a VDS over SSH (password login), first launch.
    implementation(libs.jsch)
    // Speech recognition with GigaAM-v4 (downloaded in Settings, see tools/gigaam): ONNX Runtime runs its streaming graphs.
    implementation(libs.onnxruntime.android)
    // The in-app camera (the popup above the composer): CameraX with its controller and preview view.
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation(libs.junit)
    testImplementation(libs.onnxruntime.jvm) // the desktop runtime for JVM tests (see the exclusion above)
    testImplementation("com.squareup.okhttp3:mockwebserver:${libs.versions.okhttp.get()}")
    testImplementation("org.json:json:20260814") // the real org.json for JVM tests (android.jar only has stubs)
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("androidx.test:core:1.8.0-alpha01")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.77.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.77.0")
}
