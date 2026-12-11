pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "SaltOSLauncher"
include(":app")
include(":mc-engine")
project(":mc-engine").projectDir = file("../mc-engine")
include(":lwjgl-bridge")
project(":lwjgl-bridge").projectDir = file("../lwjgl-bridge")
