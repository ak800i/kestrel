package dev.kestrel.build

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.HasDeviceTests
import org.gradle.api.Project

/**
 * Makes `check` build the APK of each variant's device tests, so that the gate (`check`, and CI's build job) compiles
 * every Android module's `androidTest` sources. The device tests run only on a device, through the scripts that the
 * README names, so without this a change of the code under test could break their compilation unseen. The APK is the
 * artifact that the device tests need, so building it also checks their resources and their manifest. A module without
 * device-test sources is left out: its APK would hold nothing to check, and building it would only cost the gate time.
 */
internal fun Project.checkBuildsDeviceTests() {
    if (!hasDeviceTestSources()) return
    extensions.getByType(AndroidComponentsExtension::class.java).onVariants { variant ->
        val apks = (variant as? HasDeviceTests)?.deviceTests?.values.orEmpty().map { it.artifacts.get(SingleArtifact.APK) }
        tasks.named("check") { dependsOn(apks) }
    }
}

// The device tests' sources are the source sets src/androidTest and src/androidTest<Variant>, such as androidTestDebug.
private fun Project.hasDeviceTestSources(): Boolean =
    layout.projectDirectory.dir("src").asFile.listFiles()?.any { it.isDirectory && it.name.startsWith("androidTest") } == true

/**
 * Makes each module's device tests run `sync` in Android before their first test (`:devicetest`'s SyncAtRunStart, the
 * runner's `listener` argument), so that the APKs that Gradle installed for the run are on the device's disk before a test
 * can end the emulator: Gradle installs them and starts the tests at once, and Android writes an install's files without
 * waiting for the disk (docs/testing.md, the emulator). A module without device-test sources is left out.
 */
internal fun Project.syncInstallsAtDeviceTestStart() {
    if (!hasDeviceTestSources()) return
    extensions.getByType(CommonExtension::class.java).defaultConfig.testInstrumentationRunnerArguments["listener"] =
        "dev.kestrel.devicetest.SyncAtRunStart"
    dependencies.add("androidTestImplementation", project(":devicetest"))
}
