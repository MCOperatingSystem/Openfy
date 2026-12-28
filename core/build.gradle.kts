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
    implementation("de.sciss:jump3r:1.0.5")  // LAME, for the MP3s
    compileOnly("org.json:json:20240303")  // (Android has it built in)
    testImplementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}
