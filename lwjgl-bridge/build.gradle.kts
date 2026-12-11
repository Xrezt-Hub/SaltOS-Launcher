/*
 * Copyright (c) 2026 Xrezt-Hub. All rights reserved.
 * Proprietary and Confidential - SaltOS Launcher (com.saltos.launcher).
 * Unauthorized copying, distribution, or modification of this file is strictly prohibited.
 */

plugins {
    `java-library`
}

group = "com.saltos.lwjgl"
version = "0.1.0"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(17)
    options.compilerArgs.addAll(
        listOf(
            "-Xlint:all",
            "-Xlint:-serial"
        )
    )
}

tasks.named<Jar>("jar") {
    archiveFileName.set("saltos-lwjgl-bridge.jar")
    manifest {
        attributes(
            "Implementation-Title" to "SaltOS LWJGL Bridge",
            "Implementation-Version" to project.version.toString(),
            "Implementation-Vendor" to "Xrezt-Hub",
            "Automatic-Module-Name" to "com.saltos.lwjgl"
        )
    }
}

dependencies {
    // Strictly zero third-party runtime dependencies: pure Java 17 standard library only.
    // Prepended directly onto the game JVM classpath as saltos-lwjgl-bridge.jar.
}
