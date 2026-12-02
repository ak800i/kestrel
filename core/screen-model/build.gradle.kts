plugins {
    id("kestrel.jvm.library")
    id("org.jetbrains.kotlin.plugin.serialization")
    `java-test-fixtures`
}

dependencies {
    api(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}
