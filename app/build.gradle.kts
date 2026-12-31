import com.android.build.api.artifact.SingleArtifact
import dev.kestrel.build.BuildCommitTask
import dev.kestrel.build.CopyAssetsTask
import dev.kestrel.build.MergedManifestArgument
import dev.kestrel.build.addDeviceTestRunnerArguments

plugins {
    id("kestrel.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "dev.kestrel.app"
    defaultConfig {
        applicationId = "dev.kestrel"
        // Design spec, section 17: the tag of a release is v and the version name; each release raises the code.
        versionCode = 1100
        versionName = "1.10.0"
        // The digest of the release key's certificate, by which Kestrel knows a build that a release updates (D57).
        val releaseSigner = providers.fileContents(layout.projectDirectory.file("release-signer.txt")).asText.get().trim()
        buildConfigField("String", "RELEASE_SIGNER", "\"$releaseSigner\"")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    buildTypes {
        // The release leaves out the code and resources that nothing uses (docs/building.md, "Shrinking").
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    // Robolectric's Compose tests read the app's strings and the debug manifest's test activity.
    testOptions.unitTests.isIncludeAndroidResources = true
    sourceSets {
        getByName("androidTest") {
            // Room's MigrationTestHelper reads each version's schema from the test APK's own assets (plan 8E).
            assets.directories.add(project(":core:privacy").layout.projectDirectory.dir("schemas").asFile.path)
            kotlin.directories.add("src/sharedTest/kotlin")
        }
        // The Compose tests that run on a device and on Robolectric alike, with their fakes (plan 2026-12-26).
        getByName("test") {
            kotlin.directories.add("src/sharedTest/kotlin")
        }
    }
}

// Every :app device test runs inside OwnerStoreGuard, which keeps the owner's store as stored around it, by the runner
// builder that wraps each test class (plan 8H, "Changes to the design" 19). The builder refuses class-level code, so the
// recogniser that a voice test class shares is closed at the class's end by a runner listener instead (review I2).
addDeviceTestRunnerArguments(
    mapOf("runnerBuilder" to "dev.kestrel.app.OwnerStoreRunnerBuilder", "listener" to "dev.kestrel.app.voice.SharedRecognizerClose"),
)

dependencies {
    implementation(project(":core:commands"))
    // Sub-project 7: the conversation, whose archive port :app implements on :core:privacy (plan 7C).
    implementation(project(":core:conversation"))
    // Sub-project 8: the store of customizations, whose rows :app keeps in :core:privacy's encrypted tables (plan 8C).
    implementation(project(":core:customization"))
    testImplementation(testFixtures(project(":core:customization")))
    // A picked zip is read into memory, within its limit, and opened as a seekable channel (spec 22.3.8; plan 8C).
    implementation(libs.commons.compress)
    implementation(project(":core:privacy"))
    implementation(project(":core:providers"))
    implementation(project(":core:safety"))
    implementation(project(":core:screen"))
    implementation(project(":core:voice"))
    // sub-project 5B: dependencies
    // The scripted model of the debug hook agent-script and of the agent's device tests (design D28 of sub-project 5).
    debugImplementation(testFixtures(project(":core:agent")))
    // Plan 8F, Task 10: the conversion-death harness (app/src/debug) opens its disposable database with Room, which
    // :core:privacy already brings into the APK; this only lets the debug code name it.
    debugImplementation(libs.androidx.room.runtime)
    androidTestImplementation(testFixtures(project(":core:agent")))
    androidTestImplementation(testFixtures(project(":core:customization")))
    implementation(project(":core:datatools"))
    implementation(project(":core:agent"))
    testImplementation(testFixtures(project(":core:agent")))
    // LogExportFileTest exports a store of its own, in a database in memory (design D32 item 47 of sub-project 5).
    androidTestImplementation(libs.androidx.room.runtime)
    // Plan 8E: the conversions' device test builds 1.1.0's database with Room's helper, from :core:privacy's schemas.
    androidTestImplementation(libs.androidx.room.testing)
    // sub-project 5C: dependencies
    implementation(project(":core:perception"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.startup.runtime)
    implementation(libs.kotlinx.coroutines.android)
    // The conversation screen parses the model's Markdown with JetBrains' parser and draws it itself (spec 22.2.5; plan 8B).
    implementation(libs.jetbrains.markdown)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // The settings' Compose tests that need no device, such as the model picker's, run on Robolectric (plan 2026-12-26).
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    // The update's stand-in for GitHub (D57).
    testImplementation(libs.okhttp.mockwebserver3)
    testImplementation(libs.androidx.test.ext.junit)
    // As for the device tests below: the Espresso that Compose's test library brings fails on Android 17.
    testImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    // Compose's test library brings Espresso 3.5, which fails on Android 17: it looks for InputManager.getInstance().
    androidTestImplementation(libs.androidx.test.espresso.core)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    // The Copilot stand-in of the debug hook provider-standin (design D20 of sub-project 4); release builds lack it.
    debugImplementation(libs.okhttp.mockwebserver3)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.okhttp.mockwebserver3)
    // ModelDownloadDeviceTest packs a .tar.bz2 archive for its local server (release plan).
    androidTestImplementation(libs.commons.compress)
    // Spike S8: Kestrel's OCR will use onnxruntime-android beside sherpa-onnx's own ONNX Runtime (design spec, section 19).
    androidTestImplementation(libs.onnxruntime.android)
    // SystemUiFilterTest builds observations with plan 5A's ObservationBuilder (design D9 of sub-project 5).
    androidTestImplementation(project(":core:agent"))
}

androidComponents {
    onVariants { variant ->
        // Kestrel's licence, the third-party notices and the licence texts in `licences`, which the About page shows
        // (design spec, section 15).
        val licences = tasks.register<CopyAssetsTask>("${variant.name}LicenceAssets") {
            val root = rootProject.layout.projectDirectory
            files.from(root.file("LICENSE"), root.file("THIRD_PARTY_NOTICES.md"), root.dir("licences").asFileTree)
            folder.set("licences")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(licences, CopyAssetsTask::outputDirectory)
        // The provider catalog and its overrides, which AppGraph merges on first use (design spec, section 10.2).
        val catalog = tasks.register<CopyAssetsTask>("${variant.name}CatalogAssets") {
            val root = rootProject.layout.projectDirectory
            files.from(root.file("catalog/providers.json"), root.file("catalog/overrides.json"))
            folder.set("catalog")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(catalog, CopyAssetsTask::outputDirectory)
        // The build's traits, one per line, as build/traits.txt beside the debug build's build/commit.txt (plan 8F, review
        // round 2, C1): strict-legacy-reads says that this build reads the old routines' keys only strictly, which
        // scripts\install.ps1 reads from an installed APK with unzip, without starting it (Get-InstalledBuildTraits).
        val traits = tasks.register<CopyAssetsTask>("${variant.name}TraitsAsset") {
            files.from(layout.projectDirectory.file("traits.txt"))
            folder.set("build")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(traits, CopyAssetsTask::outputDirectory)
        // ScreenManifestTest reads the variant's merged manifest (design 12.2 of sub-project 7).
        val mergedManifest = objects.newInstance<MergedManifestArgument>()
        mergedManifest.manifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
        val unitTest = "test${variant.name.replaceFirstChar(Char::titlecase)}UnitTest"
        tasks.withType<Test>().configureEach {
            if (name == unitTest) jvmArgumentProviders.add(mergedManifest)
        }
    }
    // The debug build's commit and whether its worktree had changes, which the debug hook `state` answers (review I2 of plan 6B).
    onVariants(selector().withBuildType("debug")) { variant ->
        val commit = tasks.register<BuildCommitTask>("${variant.name}BuildCommit") {
            repository.set(rootProject.layout.projectDirectory)
        }
        variant.sources.assets?.addGeneratedSourceDirectory(commit, BuildCommitTask::outputDirectory)
        // The registry of the test AVDs, by which the evaluation's sessions tell a test AVD from a phone whose clock they
        // close (plan 9C, decision 14; EvaluationClockProtection).
        val testAvds = tasks.register<CopyAssetsTask>("${variant.name}TestAvdsAsset") {
            files.from(rootProject.layout.projectDirectory.file("scripts/lib/test-avds.json"))
            folder.set("testavds")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(testAvds, CopyAssetsTask::outputDirectory)
    }
}

// The instrumented tests drive the fixture screens of :testapp, so it is installed first. They also turn on
// Kestrel's accessibility service, so they run after the other modules' device tests instead of alongside them.
tasks.matching { it.name == "connectedDebugAndroidTest" }.configureEach {
    dependsOn(":testapp:installDebug")
    mustRunAfter(":core:privacy:connectedDebugAndroidTest", ":core:voice:connectedDebugAndroidTest", ":core:datatools:connectedDebugAndroidTest")
}

// EvaluationClockProtectionTest reads the registry of the test AVDs, which the debug build carries as an asset.
tasks.withType<Test>().configureEach {
    inputs.file("../scripts/lib/test-avds.json").withPathSensitivity(PathSensitivity.NONE).withPropertyName("testAvds")
    // ReleaseTest reads the names under which the release's workflow publishes the APKs.
    inputs.file("../.github/workflows/release.yml").withPathSensitivity(PathSensitivity.NONE).withPropertyName("releaseWorkflow")
}
