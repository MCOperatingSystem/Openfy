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
    implementation("com.github.TeamNewPipe.NewPipeExtractor:extractor:v0.27.2")
    testImplementation("junit:junit:4.13.2")
}

// The tests here ask the real YouTube: gradle :youtube:test -Pyoutube
tasks.test {
    onlyIf { providers.gradleProperty("youtube").isPresent }
    testLogging { showStandardStreams = true }
}
