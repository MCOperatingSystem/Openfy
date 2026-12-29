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

// A computer for the phone's test to sync with (tests/e2e.py): out/computer.jar
val computer = sourceSets.create("computer") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
dependencies {
    "computerImplementation"(project(":core"))
    "computerImplementation"("org.json:json:20240303")
}
tasks.register<Jar>("computer") {
    from(computer.output, sourceSets.main.get().output)
    from({ computer.runtimeClasspath.filter { it.name.startsWith("kotlin-stdlib") || it.name.startsWith("json-") }.map(::zipTree) })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    archiveFileName.set("computer.jar")
    destinationDirectory.set(rootProject.layout.projectDirectory.dir("out"))
    manifest { attributes("Main-Class" to "ComputerKt") }
}
