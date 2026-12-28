// Openfy for Android. ":core" is the DJ, the library and the MP3 maker in plain Kotlin; ":youtube"
// finds music with NewPipe Extractor; ":app" is the Android app around them.
// Only the parts that need no Android SDK: gradle -PcoreOnly :core:test
val coreOnly = providers.gradleProperty("coreOnly").isPresent
// Google's copy of Maven Central comes first: Maven Central itself sometimes refuses CI
// runners ("429 Too Many Requests").
pluginManagement {
    repositories {
        if (!providers.gradleProperty("coreOnly").isPresent) google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
    plugins {
        id("com.android.application") version "8.13.0"
        id("org.jetbrains.kotlin.android") version "2.5.0"
        id("org.jetbrains.kotlin.jvm") version "2.5.0"
        id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    }
}
dependencyResolutionManagement {
    repositories {
        if (!coreOnly) google()
        // (NewPipe Extractor is only published on JitPack; nothing else may come from there)
        exclusiveContent {
            forRepository { if (coreOnly) mavenLocal() else maven("https://jitpack.io") }
            filter { includeGroupByRegex("com\\.github\\.TeamNewPipe.*") }
        }
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "openfy"
if (coreOnly) rootProject.buildFileName = "core-only.gradle.kts"
include(":core", ":youtube")
if (!coreOnly) include(":app")
