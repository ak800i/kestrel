plugins {
    id("kestrel.jvm.library")
}

// The roles of the test AVDs (scripts\lib\test-avds.json), which :tools:eval and :devicetest decide by, as the scripts
// do (Test-AvdServesNeed). It is plain Kotlin with no dependency, so that both can share it; nothing ships it.

dependencies {
    testImplementation(libs.junit)
}
