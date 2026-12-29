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
    implementation(project(":core"))
    implementation(project(":youtube"))
    // The look of the windows
    implementation("com.formdev:flatlaf:3.6")
    // YouTube's sound (AAC), decoded in plain Java, so that it's the same on every system
    implementation("com.tianscar.javasound:javasound-aac:0.9.8")
    // The downloaded MP3s
    implementation("javazoom:jlayer:1.0.1") { exclude("junit") }
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.json:json:20240303")
    // The media keys and the player in the panel, on Linux
    implementation("com.github.hypfvieh:dbus-java-core:5.2.0")
    implementation("com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.2.0")
    implementation("org.slf4j:slf4j-nop:2.0.17")
    testImplementation("junit:junit:4.13.2")
}

// (the listening AI's file is shared with the Android app)
sourceSets.main { resources.srcDir("../app/src/main/assets") }

val appVersion = System.getenv("APP_VERSION") ?: "0.0.0"
tasks.processResources {
    inputs.property("version", appVersion)
    filesMatching("version.txt") { expand("version" to appVersion) }
}

tasks.jar { archiveFileName.set("openfy.jar") }

// Everything the app needs, in out/lib (java -cp "out/lib/*" org.mcos.openfy.MainKt)
tasks.register<Sync>("stage") {
    from(tasks.jar, configurations.runtimeClasspath)
    into(rootProject.layout.projectDirectory.dir("out/lib"))
}

// The test that uses the installed app like a person (tests/desktop.py): out/tour.jar
val tour = sourceSets.create("tour")
dependencies { "tourCompileOnly"(project(":core")) }  // (for its pretend phone)
tasks.register<Jar>("tour") {
    from(tour.output)
    archiveFileName.set("tour.jar")
    destinationDirectory.set(rootProject.layout.projectDirectory.dir("out"))
    manifest { attributes("Premain-Class" to "Tour") }
}
