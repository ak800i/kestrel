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

// gradle/gradle-daemon-jvm.properties names the Java version that Gradle starts its daemon on. This build has no
// toolchain download repository and downloads no JDKs, so the file lists no download addresses.
tasks.named<org.gradle.buildconfiguration.tasks.UpdateDaemonJvm>("updateDaemonJvm") {
    toolchainPlatforms.empty()
}
