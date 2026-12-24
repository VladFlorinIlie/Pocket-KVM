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
        // Each of these two has libraries that are nowhere else, and nothing else may come from them. "Exclusive" also means that no other server is asked
        // for those: an error 429 from Maven Central would end the build, even though it doesn't have them.
        exclusiveContent { // Termux's terminal emulator
            forRepository { maven("https://jitpack.io") }
            filter { includeGroupByRegex("com\\.termux.*") }
        }
        exclusiveContent { // JetBrains' terminal emulator
            forRepository { maven("https://packages.jetbrains.team/maven/p/ij/intellij-dependencies") }
            filter { includeGroup("org.jetbrains.jediterm") }
        }
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "PocketKVM"
include(":core", ":desktop")

// Whoever works only on the desktop app doesn't need the Android SDK
val hasAndroidSdk = listOf("ANDROID_HOME", "ANDROID_SDK_ROOT").any { !System.getenv(it).isNullOrBlank() } ||
    file("local.properties").let { it.exists() && it.readText().contains(Regex("(?m)^\\s*sdk\\.dir")) }
if (hasAndroidSdk) include(":android") else println("No Android SDK here, so the Android app is left out. See docs/BUILDING.md")
