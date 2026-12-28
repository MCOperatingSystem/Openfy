plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "org.mcos.openfy"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.mcos.openfy"
        minSdk = 29
        targetSdk = 35
        versionName = System.getenv("APP_VERSION") ?: "0.0.0"
        // 1.2.3 -> 1002003, as MCOS Updater expects
        versionCode = versionName!!.split(".").mapNotNull { it.toIntOrNull() }.let {
            (it.getOrElse(0) { 0 } * 1000000 + it.getOrElse(1) { 0 } * 1000 + it.getOrElse(2) { 0 }).coerceIn(1, 2100000000)
        }
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    // The key all MCOS apps are signed with. It has to stay the same: Android refuses an update
    // signed with another key.
    signingConfigs {
        create("mcos") {
            storeFile = rootProject.file("release-key.jks")
            storePassword = "server-link-public"
            keyAlias = "server-link"
            keyPassword = "server-link-public"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("mcos")
        }
        // for the tests: the same app with a pretend YouTube (src/debug)
        debug {
            applicationIdSuffix = ".test"
        }
    }

    buildFeatures { buildConfig = true; compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // (NewPipe Extractor uses newer Java than Android 10 has)
        isCoreLibraryDesugaringEnabled = true
    }

    androidResources { noCompress += "tflite" }

    packaging {
        resources.excludes += setOf("META-INF/versions/**", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA",
            "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES")
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        optIn.addAll("androidx.media3.common.util.UnstableApi", "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.foundation.layout.ExperimentalLayoutApi")
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":youtube"))
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    // The screens: Jetpack Compose with Material 3
    implementation(platform("androidx.compose:compose-bom:2025.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.10.1")
    // The player, also from the lock screen and headphones
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-datasource:1.8.0")
    implementation("androidx.media3:media3-database:1.8.0")
    implementation("androidx.media3:media3-session:1.8.0")
    // The covers
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")
    // Runs the AI that listens to music (assets/yamnet.tflite)
    implementation("org.tensorflow:tensorflow-lite:2.17.0")
}
