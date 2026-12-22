pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Only used for Termux's terminal emulator; nothing else may come from here.
        maven("https://jitpack.io") {
            content { includeGroupByRegex("com\\.termux.*") }
        }
    }
}
rootProject.name = "PocketKVM"
include(":core", ":app")
