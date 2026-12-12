// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

evaluationDependsOn(":lwjgl-bridge")

val generatedSaltosBridgeAssetsDir = layout.buildDirectory.dir("generated/saltosBridgeAssets")
val lwjglBridgeJarTask = project(":lwjgl-bridge").tasks.named("jar")

val stageLwjglBridgeJar by tasks.registering(Copy::class) {
    group = "saltos"
    description = "Stages saltos-lwjgl-bridge.jar into generated Android assets without dirtying source trees."
    dependsOn(lwjglBridgeJarTask)
    from(lwjglBridgeJarTask) {
        include("saltos-lwjgl-bridge.jar")
    }
    into(layout.buildDirectory.dir("generated/saltosBridgeAssets/bridge"))
}

android {
    namespace = "com.saltos.launcher"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.saltos.launcher"
        minSdk = 29 // Android 10
        targetSdk = 36 // Android 16 / 17 ready
        versionCode = 1
        versionName = "0.1.0-alpha"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // 64-bit ABIs only for modern Android and 16 KB ELF page alignment compliance
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    sourceSets {
        getByName("main") {
            assets.srcDir(generatedSaltosBridgeAssetsDir)
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Required for Android 15/16/17 16 KB page-size alignment and direct APK mmap loading
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

val buildMissingLwjglVma by tasks.registering(Exec::class) {
    group = "saltos"
    description = "Cross-compiles Android arm64-v8a liblwjgl_vma.so (16 KB ELF) if missing from jniLibs."
    val scriptFile = rootProject.file("../scripts/build_lwjgl_vma.sh")
    val outSo = file("src/main/jniLibs/arm64-v8a/liblwjgl_vma.so")
    onlyIf {
        !outSo.isFile &&
            scriptFile.isFile &&
            (!System.getenv("ANDROID_NDK_ROOT").isNullOrBlank() ||
                !System.getenv("ANDROID_NDK_HOME").isNullOrBlank())
    }
    commandLine("bash", scriptFile.absolutePath, outSo.absolutePath)
}

tasks.named("preBuild") {
    dependsOn(stageLwjglBridgeJar)
    dependsOn(buildMissingLwjglVma)
}

dependencies {
    // Internal SaltOS Launcher modules (100% Proprietary)
    implementation(project(":mc-engine"))

    // Permissive dependencies only (Apache-2.0 / MIT / BSD / Public Domain)
    val composeBom = platform("androidx.compose:compose-bom:2025.04.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    // AndroidX & Jetpack Compose (Apache-2.0)
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.9")

    // Kotlin Coroutines & Serialization (Apache-2.0)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")

    // Networking (Apache-2.0)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Streaming archive extraction for runtime packages (Apache-2.0 & Public Domain)
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")

    // Official Android Bionic 16 KB-aligned libjnidispatch.so for MC 26.x NativeLibrariesBootstrap (Apache-2.0)
    implementation("net.java.dev.jna:jna:5.17.0@aar")

    // Debug & Testing (Apache-2.0 / MIT / EPL-1.0 test-only)
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
}
