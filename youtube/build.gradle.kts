plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core"))
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.2")
    compileOnly("org.json:json:20240303")  // (Android has it built in)
    testImplementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}

// YouTubeTest asks the real YouTube, only with -Pyoutube: gradle :youtube:test -Pyoutube
tasks.test {
    if (!providers.gradleProperty("youtube").isPresent) exclude("**/YouTubeTest*")
    testLogging { showStandardStreams = true }
}
