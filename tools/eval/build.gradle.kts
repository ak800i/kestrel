plugins {
    id("kestrel.jvm.library")
    id("org.jetbrains.kotlin.plugin.serialization")
    application
}

// :tools:eval runs the agent's task suite on the PC over adb (design spec, section 16.5). It depends on no module of the
// app, because it reaches Kestrel only through adb and the debug hooks, so a change in the app never rebuilds it; it shares
// only :testavds, the test AVDs' roles, with :devicetest.
// Only its tests read :core:customization's formats, to check the repository's fixtures as Kestrel reads them (plan 8E).
// scripts\eval.ps1 builds its installed copy with :tools:eval:installDist and runs its lib\* with java.exe and mainClass.
application {
    mainClass.set("dev.kestrel.eval.MainKt")
    applicationName = "eval"
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    implementation(project(":testavds"))
    testImplementation(libs.junit)
    testImplementation(project(":core:customization"))
}

tasks.test {
    // ResumeTest asks git about the repository's own .gitattributes, which marks the paths that change no run of Kestrel.
    inputs.file("../../.gitattributes").withPathSensitivity(PathSensitivity.NONE).withPropertyName("gitattributes")
    // TestAvdsTest reads the registry of the test AVDs, which the scripts read too.
    inputs.file("../../scripts/lib/test-avds.json").withPathSensitivity(PathSensitivity.NONE).withPropertyName("testAvds")
    // AssistFixtureTest reads the repository's fixtures.
    inputs.dir("../../eval/customizations").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("fixtures")
    inputs.dir("../../core/agent/src/test/resources/dev/kestrel/agent/clock/samsung")
        .withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("samsungClock")
}
