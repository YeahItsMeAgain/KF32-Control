import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("rust")
}

val tauriProperties = Properties().apply {
    val propFile = file("tauri.properties")
    if (propFile.exists()) {
        propFile.inputStream().use { load(it) }
    }
}

// Release signing is driven by the environment so no secret ever lives in
// the repo (same pattern as PocketLibrary). scripts/release.sh checks the
// same variables and refuses to build without them; debug builds are exempt.
val releaseKeystorePath = System.getenv("KF32FPV_KEYSTORE")
val releaseKeystorePassword = System.getenv("KF32FPV_KEYSTORE_PASS")
val releaseKeyAlias = System.getenv("KF32FPV_KEY_ALIAS")
val missingReleaseSigning = buildList {
    if (releaseKeystorePath.isNullOrBlank()) add("KF32FPV_KEYSTORE")
    if (releaseKeystorePassword.isNullOrBlank()) add("KF32FPV_KEYSTORE_PASS")
    if (releaseKeyAlias.isNullOrBlank()) add("KF32FPV_KEY_ALIAS")
}
val releaseSigningReady = missingReleaseSigning.isEmpty()
val buildingRelease =
    gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }
if (buildingRelease && !releaseSigningReady) {
    throw GradleException(
        "Release signing is not configured: missing " +
            "${missingReleaseSigning.joinToString(", ")}. " +
            "Export KF32FPV_KEYSTORE, KF32FPV_KEYSTORE_PASS and " +
            "KF32FPV_KEY_ALIAS (keystore outside the repo) first."
    )
}

android {
    // SDK 37 is not installed on this machine's sdkmanager; 36 is (same
    // adjustment PocketLibrary makes in its generated project).
    compileSdk = 36
    namespace = "io.github.yeahitsmeagain.kf32fpv"
    defaultConfig {
        manifestPlaceholders["usesCleartextTraffic"] = "false"
        applicationId = "io.github.yeahitsmeagain.kf32fpv"
        minSdk = 24
        targetSdk = 36
        versionCode = tauriProperties.getProperty("tauri.android.versionCode", "1").toInt()
        versionName = tauriProperties.getProperty("tauri.android.versionName", "1.0")
    }
    signingConfigs {
        if (releaseSigningReady) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword!!
                keyAlias = releaseKeyAlias!!
                keyPassword = releaseKeystorePassword!!
            }
        }
    }
    buildTypes {
        getByName("debug") {
            manifestPlaceholders["usesCleartextTraffic"] = "true"
            isDebuggable = true
            isJniDebuggable = true
            isMinifyEnabled = false
            packaging {
                jniLibs.keepDebugSymbols.add("*/arm64-v8a/*.so")
                jniLibs.keepDebugSymbols.add("*/armeabi-v7a/*.so")
                jniLibs.keepDebugSymbols.add("*/x86/*.so")
                jniLibs.keepDebugSymbols.add("*/x86_64/*.so")
            }
        }
        getByName("release") {
            if (releaseSigningReady) {
                signingConfig = signingConfigs.getByName("release")
            }
            // R8 fails on libadb-android's reference to the missing
            // AdbProtocol$AuthType class, and shrinking risks the
            // reflection-registered Tauri plugins; keep release
            // unminified like debug.
            optimization {
               enable = false
            }
            proguardFiles(
                *fileTree(".") {
                  include("**/*.pro")
                  exclude("build/**")
                }.files.toTypedArray()
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    buildFeatures {
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_1_8
    }
}

rust {
    rootDirRel = "../../../"
}

dependencies {
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-process:2.10.0")
    // Self-ADB for the dual-Wi-Fi unlock (see docs/ANDROID_PLATFORM.md).
    // Versions mirror mouldybread/adb-auto-enable's working catalog:
    // libadb-android (Apache-2.0 grant; LGPL spake2 — see THIRD_PARTY_NOTICES.md),
    // Conscrypt (same-device TLS exporter on Android 15/16), BouncyCastle (cert gen).
    implementation("com.github.MuntashirAkon:libadb-android:1.0.1")
    implementation("org.conscrypt:conscrypt-android:2.10.0")
    implementation("org.bouncycastle:bcprov-jdk15on:1.70")
    implementation("org.bouncycastle:bcpkix-jdk15on:1.70")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.4")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.0")
}

apply(from = file("tauri.build.gradle.kts"))
