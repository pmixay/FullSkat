import java.net.URI
import java.security.MessageDigest
import javax.inject.Inject

// Code both apps share: the rich-text and figure renderer (with the math font), the v2 API client, the local
// copy of the user's dialogs that syncs through the server, the chat repository and the session.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// On-device Russian speech recognition, shared by the watch and the phone: sherpa-onnx runtime (AAR, see
// settings.gradle.kts) plus the streaming Zipformer "small-ru-vosk" model (int8, ~23 MB). The model is downloaded at
// build time, verified and packed into the library's assets (asr/ru/), which both APKs take in; it is not kept in git.
val asrModelUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16.tar.bz2"
val asrModelSha256 = "6ba68a01ff3c5445aaf2d61e9b97b026f1149dcc9049d11af3f44f55176341d8"
val asrModelFiles = listOf("encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt")

abstract class FetchAsrModel : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Input abstract val files: ListProperty<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val archives: ArchiveOperations
    @get:Inject abstract val fileSystem: FileSystemOperations

    @TaskAction
    fun fetch() {
        val archive = temporaryDir.resolve("model.tar.bz2")
        fun digest() = MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).joinToString("") { "%02x".format(it) }
        if (!archive.exists() || digest() != sha256.get()) {
            URI(url.get()).toURL().openStream().use { input -> archive.outputStream().use { input.copyTo(it) } }
            check(digest() == sha256.get()) { "Checksum mismatch for ${url.get()}" }
        }
        val wanted = files.get()
        fileSystem.copy {
            from(archives.tarTree(archives.bzip2(archive))) {
                include(wanted.map { "*/$it" })
                eachFile { path = name }
            }
            includeEmptyDirs = false
            into(outputDir.get().asFile.resolve("asr/ru"))
        }
    }
}

android {
    namespace = "com.fullskat.core"
    compileSdk = 37

    defaultConfig {
        minSdk = 31
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // ./gradlew :core:testDebugUnitTest -Pinterop=http://127.0.0.1:8765 runs ServerInteropTest against a
                // real server (tools/interop/fake_server.py); without the property that test is skipped.
                providers.gradleProperty("interop").orNull?.let { url -> it.systemProperty("fullskat.interop.url", url) }
                // Robolectric's native graphics (real image decoding in AttachmentPrepareTest) reaches into JDK internals.
                it.jvmArgs(
                    "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                )
            }
        }
    }
}

val fetchAsrModel = tasks.register<FetchAsrModel>("fetchAsrModel") {
    url.set(asrModelUrl)
    sha256.set(asrModelSha256)
    files.set(asrModelFiles)
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(fetchAsrModel, FetchAsrModel::outputDir)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.foundation)
    api(libs.androidx.core.ktx)
    api(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    api(libs.datastore.preferences)
    api(libs.okhttp)
    implementation(libs.androidx.exifinterface)
    implementation("com.k2fsa.sherpa:sherpa-onnx-static-link-onnxruntime:${libs.versions.sherpaOnnx.get()}@aar")
    api(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation("org.json:json:20260814") // the real org.json for JVM tests (android.jar only has stubs)
    testImplementation("com.squareup.okhttp3:mockwebserver:${libs.versions.okhttp.get()}")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.coroutines.get()}")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("androidx.test:core:1.8.0-alpha01")
}
