package dev.kestrel.build.lint

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.language.base.plugins.LifecycleBasePlugin

/** The Kotlin files that the module's ktlint tasks read, besides those that [KtlintPlugin] finds by itself. */
abstract class KtlintExtension {
    abstract val source: ConfigurableFileCollection
}

/**
 * Lints the module's Kotlin with ktlint (docs/building.md, "The Kotlin linter"): `ktlintCheck`, which `check` runs, and
 * `ktlintFormat`, which corrects the files in place. They read every `.kt` and `.kts` file under the module's `src` folder,
 * whichever source set holds it (main, test, androidTest, testFixtures, debug and the others), the module's build
 * script, and what [KtlintExtension.source] adds. The convention plugins apply it to every module.
 */
class KtlintPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        with(project) {
            pluginManager.apply(LifecycleBasePlugin::class.java)
            val extension = extensions.create("ktlint", KtlintExtension::class.java)
            extension.source.from(
                fileTree("src") { include("**/*.kt", "**/*.kts") },
                fileTree(projectDir) { include("*.gradle.kts") },
            )
            val ktlint = configurations.dependencyScope("ktlint")
            // Read from the version catalog only when Gradle resolves the classpath.
            dependencies.addProvider(ktlint.name, provider { ktlintCli() }.flatMap { it })
            val classpath = configurations.resolvable("ktlintClasspath") {
                extendsFrom(ktlint.get())
                attributes {
                    attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
                    attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
                    attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements::class.java, LibraryElements.JAR))
                    attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class.java, Bundling.EXTERNAL))
                    attribute(
                        TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
                        objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM),
                    )
                }
            }
            val rules = rootProject.layout.projectDirectory.file(".editorconfig")
            val reports = layout.buildDirectory.dir("reports/ktlint")
            tasks.withType(KtlintTask::class.java).configureEach {
                source.from(extension.source)
                editorConfig.set(rules)
                ktlintClasspath.from(classpath)
            }
            val check = tasks.register("ktlintCheck", KtlintCheckTask::class.java) {
                group = LifecycleBasePlugin.VERIFICATION_GROUP
                description = "Checks the module's Kotlin against Kestrel's style with ktlint."
                report.set(reports.map { it.file("ktlint.txt") })
            }
            tasks.register("ktlintFormat", KtlintFormatTask::class.java) {
                group = "formatting"
                description = "Corrects the module's Kotlin to Kestrel's style with ktlint."
                report.set(reports.map { it.file("ktlint-format.txt") })
            }
            tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME) { dependsOn(check) }
        }
    }

    // The version that gradle/libs.versions.toml pins, which every build of the repository reads as `libs`.
    private fun Project.ktlintCli() =
        extensions.getByType(VersionCatalogsExtension::class.java).named("libs").findLibrary("ktlint-cli").get()
}
