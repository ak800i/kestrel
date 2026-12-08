plugins {
    id("kestrel.android.library")
}

// What every module's device tests share. The convention plugins add it to each module that has device tests
// (syncInstallsAtDeviceTestStart in build-logic's DeviceTests.kt); nothing ships it.
android {
    namespace = "dev.kestrel.devicetest"
}

dependencies {
    // The test AVDs' roles, which TestAvdRole's API names.
    api(project(":testavds"))
    implementation(libs.androidx.test.runner)
    implementation(libs.junit)
}
