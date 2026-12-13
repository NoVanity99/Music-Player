import java.util.Properties

// Vanity Music Server: a small background program for the owner's Mac that streams a music folder
// to every Vanity Player. No window; started at login by launchd (see packaging/macos-musicserver).
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

val appVersion: String = providers.gradleProperty("app.versionName").get()

// Native FFmpeg/JavaCPP binaries for the OS we package for.
val nativeClassifier: String = providers.gradleProperty("desktop.natives").orNull ?: run {
    val os = System.getProperty("os.name").lowercase()
    val arch = if (System.getProperty("os.arch").contains("aarch64")) "arm64" else "x86_64"
    when {
        os.contains("win") -> "windows-$arch"
        os.contains("mac") -> "macosx-$arch"
        else -> "linux-$arch"
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    // Tags, lengths and covers come from FFmpeg (the same build the desktop app plays with).
    implementation(libs.javacpp)
    implementation(libs.ffmpeg)
    runtimeOnly(variantOf(libs.javacpp) { classifier(nativeClassifier) })
    runtimeOnly(variantOf(libs.ffmpeg) { classifier(nativeClassifier) })
    testImplementation(kotlin("test-junit"))
}

application {
    mainClass.set("com.novanity.musicserver.MainKt")
    applicationDefaultJvmArgs = listOf("-Djava.awt.headless=true", "-Xmx512m")
}

// The account server and access key built into every Vanity Player, so the server needs no setup.
val generatedResources = layout.buildDirectory.dir("generated/serverConfig")
val serverConfig by tasks.registering {
    val url = providers.gradleProperty("cloud.serverUrl").orElse("")
    val key = providers.gradleProperty("cloud.appKey").orElse("")
    inputs.property("url", url)
    inputs.property("key", key)
    inputs.property("version", appVersion)
    outputs.dir(generatedResources)
    doLast {
        val dir = generatedResources.get().asFile.resolve("com/novanity/musicserver").apply { mkdirs() }
        val props = Properties()
        props["accountServer"] = url.get()
        props["appKey"] = key.get()
        props["version"] = appVersion
        dir.resolve("server.properties").outputStream().use { props.store(it, null) }
    }
}
sourceSets.main { resources.srcDir(serverConfig) }

tasks.jar { archiveFileName.set("musicserver.jar") }
