package dev.kestrel.build.audit

import org.junit.Assert.assertEquals
import org.junit.Test

class ApkAbisTest {
    private val supported = listOf("arm64-v8a", "x86_64")
    private val universal = BuiltApk("app-universal-release.apk", splitAbi = null, versionCode = 123, libAbis = setOf("arm64-v8a", "x86_64"))
    private val arm64 = BuiltApk("app-arm64-v8a-release.apk", splitAbi = "arm64-v8a", versionCode = 123, libAbis = setOf("arm64-v8a"))

    @Test
    fun aReleaseWithItsUniversalApkAndItsArm64ApkPasses() {
        assertEquals(emptyList<String>(), ApkAbis.problems(listOf(universal, arm64), listOf("arm64-v8a"), supported))
    }

    @Test
    fun aReleaseWithoutItsArm64ApkFails() {
        val single = universal.copy(name = "app-release.apk")
        assertEquals(
            listOf("The build has no APK for arm64-v8a."),
            ApkAbis.problems(listOf(single), listOf("arm64-v8a"), supported),
        )
    }

    @Test
    fun anApkThatTheBuildTypeDoesNotHaveFails() {
        assertEquals(
            listOf("app-arm64-v8a-release.apk is an APK for arm64-v8a, which this build type does not have."),
            ApkAbis.problems(listOf(universal, arm64), emptyList(), supported),
        )
    }

    @Test
    fun theArm64ApkMayHoldTheLibrariesOfArm64Alone() {
        val mixed = arm64.copy(libAbis = setOf("arm64-v8a", "x86_64"))
        assertEquals(
            listOf("app-arm64-v8a-release.apk holds lib/arm64-v8a, lib/x86_64 instead of lib/arm64-v8a."),
            ApkAbis.problems(listOf(universal, mixed), listOf("arm64-v8a"), supported),
        )
    }

    @Test
    fun theUniversalApkHoldsEverySupportedAbiAndNoOther() {
        val extra = universal.copy(libAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64"))
        val missing = universal.copy(libAbis = setOf("arm64-v8a"))
        assertEquals(
            listOf("app-universal-release.apk holds lib/arm64-v8a, lib/armeabi-v7a, lib/x86_64 instead of lib/arm64-v8a, lib/x86_64."),
            ApkAbis.problems(listOf(extra, arm64), listOf("arm64-v8a"), supported),
        )
        assertEquals(
            listOf("app-universal-release.apk holds lib/arm64-v8a instead of lib/arm64-v8a, lib/x86_64."),
            ApkAbis.problems(listOf(missing, arm64), listOf("arm64-v8a"), supported),
        )
    }

    @Test
    fun theApksShareOneVersionCode() {
        val other = arm64.copy(versionCode = 124)
        assertEquals(
            listOf("The APKs have different versionCodes: app-universal-release.apk 123, app-arm64-v8a-release.apk 124."),
            ApkAbis.problems(listOf(universal, other), listOf("arm64-v8a"), supported),
        )
    }

    @Test
    fun theAbisOfAnApkAreTheFoldersOfItsNativeLibraries() {
        val entries = listOf("classes.dex", "lib/arm64-v8a/libone.so", "lib/arm64-v8a/libtwo.so", "lib/x86_64/libone.so", "assets/lib/x.txt")
        assertEquals(setOf("arm64-v8a", "x86_64"), ApkAbis.libAbis(entries.asSequence()))
    }
}
