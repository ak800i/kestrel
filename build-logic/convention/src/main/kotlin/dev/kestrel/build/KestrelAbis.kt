package dev.kestrel.build

/**
 * The ABIs of Kestrel's native libraries and of its APKs (design spec, section 17). Kestrel runs on arm64 phones and on
 * the x86_64 emulator. Each other ABI would add 16-27 MB of sherpa-onnx's native library, and the one for x86 comes with
 * a separate copy of ONNX Runtime (design spec, section 8.2).
 */
internal object KestrelAbis {
    /** The ABIs that every module builds and that the universal APK holds. */
    val SUPPORTED = listOf("arm64-v8a", "x86_64")

    /**
     * The ABIs that each get an APK of their own beside the universal one in a release: `kestrel-<version>-<abi>.apk`
     * (docs/building.md, "Releasing").
     */
    val RELEASE_SPLITS = listOf("arm64-v8a")

    /** Every ABI that Android knows; the APKs leave out those that are not [SUPPORTED]. */
    val ANDROID = listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64", "riscv64")

    /**
     * The ABIs of the APKs of one ABI that a build type has beside its universal APK. The debug build, which the scripts
     * install and the device tests run, has the universal APK alone.
     */
    fun splits(buildType: String?): List<String> = if (buildType == "release") RELEASE_SPLITS else emptyList()
}
