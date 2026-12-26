package dev.kestrel.build

import com.android.build.api.dsl.LibraryExtension
import dev.kestrel.build.audit.AuditPlugin
import dev.kestrel.build.lint.KtlintPlugin
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/** For the Android modules under `core/` and `:devicetest`. It also applies the privacy audit and the Kotlin linter. */
class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.library")
            extensions.configure<LibraryExtension> {
                applyKestrelAndroidDefaults()
                applyKestrelAbiFilters()
            }
            checkBuildsDeviceTests()
            syncInstallsAtDeviceTestStart()
            pluginManager.apply(AuditPlugin::class.java)
            pluginManager.apply(KtlintPlugin::class.java)
        }
    }
}
