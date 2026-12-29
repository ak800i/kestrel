import dev.kestrel.build.CopyAssetsTask

plugins {
    id("kestrel.android.library")
    id("com.google.devtools.ksp")
    id("androidx.room")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// The version of Kestrel's database (KestrelDatabase.VERSION) has one source, database-version.txt, which the scripts
// read too: scripts\install.ps1 and scripts\connected-test.ps1 refuse to put a build on a device whose Kestrel has a
// newer database (Assert-NoDatabaseDowngrade in scripts\lib\DeviceGuard.ps1).
val databaseVersionFile = layout.projectDirectory.file("database-version.txt")
val databaseVersion = providers.fileContents(databaseVersionFile).asText.get().trim().toInt()

android {
    namespace = "dev.kestrel.privacy"
    buildFeatures {
        // The link between Kestrel's main process and the hidden page reader's (web\PageRenderer.kt).
        aidl = true
        buildConfig = true
    }
    defaultConfig {
        buildConfigField("int", "DATABASE_VERSION", "$databaseVersion")
    }
    // FakeWeb, the made-up web, serves the tests on the PC and on a device.
    sourceSets {
        named("test") { kotlin.directories.add("src/sharedTest/kotlin") }
        named("androidTest") { kotlin.directories.add("src/sharedTest/kotlin") }
    }
    testOptions {
        // OkHttp's Android build calls android.util.Log when it starts. On the PC that call would
        // fail and print a stack trace, so this module's unit tests get default return values.
        unitTests.isReturnDefaultValues = true
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

androidComponents {
    onVariants { variant ->
        // Every build, the release build too, carries its database version as kestrel/database-version.txt in its
        // assets, where the scripts read the version of the Kestrel that a device has installed, without starting it.
        val record = tasks.register<CopyAssetsTask>("${variant.name}DatabaseVersionAsset") {
            files.from(databaseVersionFile)
            folder.set("kestrel")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(record, CopyAssetsTask::outputDirectory)
    }
}

// NetworkPolicyTest compares the updates' hosts with the audit's rules.
tasks.withType<Test>().configureEach {
    inputs.file(rootProject.layout.projectDirectory.file("audit/rules.txt")).withPathSensitivity(PathSensitivity.NONE).withPropertyName("auditRules")
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    api(libs.okhttp)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.webkit)
    ksp(libs.androidx.room.compiler)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver3)
    testImplementation(libs.okhttp.tls)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.okhttp.mockwebserver3)
    androidTestImplementation(libs.okhttp.tls)
}
