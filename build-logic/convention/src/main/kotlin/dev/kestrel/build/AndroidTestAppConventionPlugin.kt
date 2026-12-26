package dev.kestrel.build

import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/** For `:testapp`, the fixture screens of the instrumented tests. It is never shipped, so it is not audited. */
class AndroidTestAppConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        target.applyKestrelApplicationDefaults()
        target.extensions.configure<ApplicationExtension> { applyKestrelAbiFilters() }
    }
}
