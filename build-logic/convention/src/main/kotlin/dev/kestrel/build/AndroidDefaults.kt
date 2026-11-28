package dev.kestrel.build

import com.android.build.api.dsl.CommonExtension
import org.gradle.api.JavaVersion

/** Settings that every Kestrel Android module shares: SDK levels (design spec, section 6), Java 17 and packaging. */
internal fun CommonExtension.applyKestrelAndroidDefaults() {
    compileSdk { version = release(KestrelSdk.COMPILE) }
    defaultConfig.apply {
        minSdk { version = release(KestrelSdk.MIN) }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Kestrel runs on arm64 phones and on the x86_64 emulator. Each other ABI would add 16-27 MB of sherpa-onnx's
        // native library, and the one for x86 comes with a separate copy of ONNX Runtime (design spec, section 8.2).
        ndk.abiFilters += setOf("arm64-v8a", "x86_64")
    }
    compileOptions.apply {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging.resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/LICENSE*", "/META-INF/NOTICE*")
    // Libraries from dependencies arrive stripped, and Kestrel's own, :core:voice's libkestrel_memory.so, links its
    // release without debug information (its CMakeLists.txt), so every library is packaged as it comes, and no strip
    // step depends on the NDK's version. The audit's release scan fails a library that carries debug information or a
    // path of the build machine (NativeLibraryRules.releaseLeaks).
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
}
