import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing: uses a keystore from environment variables (CI secrets) when present,
// otherwise falls back to the debug keystore so every build produces an installable APK.
val releaseKeystore = System.getenv("FULLSKAT_KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.exists() }

android {
    namespace = "com.fullskat.watch"
    compileSdk = 37

    defaultConfig {
        // The phone app's package: the Wear OS data layer (linking the watch from the phone) only connects apps with
        // the same package name and signature. The code keeps its own namespace.
        applicationId = "com.fullskat.phone"
        minSdk = 33
        targetSdk = 37
        versionCode = (System.getenv("FULLSKAT_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("FULLSKAT_VERSION_NAME") ?: "1.0.0"
        vectorDrawables.useSupportLibrary = true
        // Wear OS watches are arm; skipping x86 drops ~30 MB of native libraries.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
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
        // The speech model (core, asr/ru) is stored compressed (25 MB -> ~20 MB): LocalSpeech copies it out of the APK
        // once per installed build into internal storage and loads it from there, so it is inflated only on that first start.
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // ./gradlew :app:testDebugUnitTest -Pscreenshots renders the screens to app/build/screenshots (see ScreenshotTest).
                // Robolectric (screenshots, Compose tests such as AutoListenTest) reaches into JDK internals (Java 17+).
                it.jvmArgs(
                    "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                )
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
        // The recognizer's native library (onnxruntime linked in) is 23 MB for arm64 and 16 MB for armv7. Stored
        // compressed it takes ~16 MB for both; the installer unpacks only the watch's own ABI. This keeps the APK small
        // to copy and to carry inside the phone app, at no extra storage on the watch.
        jniLibs.useLegacyPackaging = true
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
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.wear.compose.material3)
    implementation(libs.wear.compose.foundation)
    implementation(libs.wear.compose.navigation)
    implementation(libs.wear.tooling.preview)
    implementation(libs.wear.input)
    implementation(libs.wear.remote.interactions)
    implementation(libs.wear.tiles)
    implementation(libs.wear.protolayout)
    implementation(libs.wear.complications.datasource.ktx)
    implementation(libs.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.concurrent.futures)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation(libs.junit)
    testImplementation("org.json:json:20260814") // the real org.json for JVM tests (android.jar only has stubs)
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("androidx.test:core:1.8.0-alpha01")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.77.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.77.0")
}
