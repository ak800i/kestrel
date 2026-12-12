plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
    id("kestrel.ktlint")
}

// The convention plugins lint every module's Kotlin. The root project lints the build scripts at the root and the Kotlin
// of build-logic, whose build cannot apply its own plugins (docs/building.md, "The Kotlin linter").
ktlint {
    source.from(fileTree("build-logic") { include("*.gradle.kts", "*/*.gradle.kts", "*/src/**/*.kt", "*/src/**/*.kts") })
}

// gradle/gradle-daemon-jvm.properties is the one definition of the JDK that Kestrel builds on, in every environment: its
// Java version and vendor, Eclipse Temurin, and the address of one Temurin release for each platform, from which Gradle
// downloads it wherever it has no Temurin of that version (docs/building.md, "The JDK"). This task writes the file:
// `scripts/gradle.ps1 updateDaemonJvm --jvm-version=<version>`, which asks kestrel.repositories' TemurinResolver.
tasks.named<org.gradle.buildconfiguration.tasks.UpdateDaemonJvm>("updateDaemonJvm") {
    vendor.set(JvmVendorSpec.ADOPTIUM)
}

// Writes the home of the JDK that the build runs on, for the scripts' tools from that JDK (Get-KestrelJdk in
// scripts/lib/Repository.ps1).
tasks.register("jdkHome") {
    val home = providers.systemProperty("java.home")
    val file = layout.buildDirectory.file("jdk-home.txt")
    inputs.property("home", home)
    outputs.file(file)
    doLast { file.get().asFile.writeText(home.get()) }
}
