plugins {
    id("kestrel.jvm.library")
    id("org.jetbrains.kotlin.plugin.serialization")
    `java-test-fixtures`
}

// Its test fixtures hold the tests' measure of linear time (`Growth`), which :core:agent's tests use too.
dependencies {
    // The snapshot model and the matcher's folding and phone rules (design D1 of sub-project 5).
    api(project(":core:screen-model"))
    implementation(project(":core:commands"))
    api(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    // Recorded screens of Android's own apps (plan 8C), which the protected rule's tests read.
    testImplementation(testFixtures(project(":core:screen-model")))
}
