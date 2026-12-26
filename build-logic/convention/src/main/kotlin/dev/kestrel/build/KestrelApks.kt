package dev.kestrel.build

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.FilterConfiguration
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/**
 * The app's APKs (design spec, section 17; docs/building.md, "Releasing"), from one build and with one versionCode: the
 * universal APK, `app-universal-<build type>.apk`, which holds the native libraries of every ABI of
 * [KestrelAbis.SUPPORTED], and, in a release, an APK for each ABI of [KestrelAbis.RELEASE_SPLITS],
 * `app-<abi>-release.apk`, which holds that ABI's libraries alone. The audit checks the result (`kestrelCheckApkAbis`).
 */
internal fun Project.applyKestrelApks() {
    extensions.configure<ApplicationExtension> {
        // AGP refuses ndk.abiFilters beside ABI splits, so the app leaves out the other ABIs' libraries when it packages
        // them. This also leaves out x86's second libonnxruntime.so, which sherpa-onnx and onnxruntime-android both
        // ship, before the merge checks for duplicates.
        packaging.jniLibs.excludes += (KestrelAbis.ANDROID - KestrelAbis.SUPPORTED.toSet()).map { "lib/$it/**" }
        splits.abi {
            isEnable = true
            reset()
            include(*KestrelAbis.RELEASE_SPLITS.toTypedArray())
            isUniversalApk = true
        }
    }
    extensions.configure<ApplicationAndroidComponentsExtension> {
        onVariants { variant ->
            val splits = KestrelAbis.splits(variant.buildType)
            variant.outputs
                .filter { output ->
                    val abi = output.filters.singleOrNull { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
                    abi != null && abi !in splits
                }
                .forEach { it.enabled.set(false) }
        }
    }
}
