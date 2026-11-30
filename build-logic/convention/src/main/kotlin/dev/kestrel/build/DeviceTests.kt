package dev.kestrel.build

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.HasDeviceTests
import org.gradle.api.Project

/**
 * Makes `check` build the APK of each variant's device tests, so that the gate (`check`, and CI's build job) compiles
 * every Android module's `androidTest` sources. The device tests run only on a device, through the scripts that the
 * README names, so without this a change of the code under test could break their compilation unseen. The APK is the
 * artifact that the device tests need, so building it also checks their resources and their manifest.
 */
internal fun Project.checkBuildsDeviceTests() {
    extensions.getByType(AndroidComponentsExtension::class.java).onVariants { variant ->
        val apks = (variant as? HasDeviceTests)?.deviceTests?.values.orEmpty().map { it.artifacts.get(SingleArtifact.APK) }
        tasks.named("check") { dependsOn(apks) }
    }
}
