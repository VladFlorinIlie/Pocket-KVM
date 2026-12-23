// Google's copy of Maven Central comes first: Maven Central itself often turns GitHub's shared machines away with error 429.
pluginManagement {
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        // Only used for Termux's terminal emulator; nothing else may come from here.
        maven("https://jitpack.io") {
            content { includeGroupByRegex("com\\.termux.*") }
        }
        // Only used for JetBrains' terminal emulator
        maven("https://packages.jetbrains.team/maven/p/ij/intellij-dependencies") {
            content { includeGroup("org.jetbrains.jediterm") }
        }
    }
}
rootProject.name = "PocketKVM"
include(":core", ":desktop")

// Whoever works only on the desktop app doesn't need the Android SDK
val hasAndroidSdk = listOf("ANDROID_HOME", "ANDROID_SDK_ROOT").any { !System.getenv(it).isNullOrBlank() } ||
    file("local.properties").let { it.exists() && it.readText().contains(Regex("(?m)^\\s*sdk\\.dir")) }
if (hasAndroidSdk) include(":android") else println("No Android SDK here, so the Android app is left out. See docs/BUILDING.md")
