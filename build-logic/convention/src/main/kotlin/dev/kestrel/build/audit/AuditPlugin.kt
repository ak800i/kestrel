package dev.kestrel.build.audit

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.ApplicationVariant
import com.android.build.api.variant.ScopedArtifacts
import dev.kestrel.build.KestrelAbis
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.RegularFile
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskProvider
import org.gradle.language.base.plugins.LifecycleBasePlugin

/**
 * Registers `kestrelAudit` and the checks it runs (design spec, section 13.2), for every build variant,
 * and makes `check` run it. Exceptions live in `audit/rules.txt`, each with a written justification.
 * The audit also checks that release builds contain no test hooks (section 16.1) and no class compiled from a debug source
 * set of any module ([DebugClasses]; plan 8E), and that their native libraries carry no debug information and no path of
 * the build machine (section 17). For every variant of the app, it checks each of its APKs (the universal APK and, in a
 * release, the APK of each ABI of [KestrelAbis.RELEASE_SPLITS]): the native-library scan and the ABI check read every APK,
 * and the release's other checks read the merged manifest and the classes from which every one of its APKs is made. Those are
 * the classes before R8 shrinks them, so a debug class counts also when R8 would remove it.
 */
class AuditPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val rules = project.rootProject.layout.projectDirectory.file("audit/rules.txt")
        val audit = project.tasks.register("kestrelAudit") {
            group = "verification"
            description = "Runs Kestrel's privacy audit for this module."
        }
        project.plugins.withType(LifecycleBasePlugin::class.java) {
            project.tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME) { dependsOn(audit) }
        }
        project.pluginManager.withPlugin("com.android.application") {
            configureAndroid(project, rules, audit, isApplication = true)
            // The model download's hosts (release plan): once for the app, because every variant ships the same manifest.
            val modelHosts = project.tasks.register("kestrelCheckModelHosts", CheckModelHostsTask::class.java) {
                rulesFile.set(rules)
                manifestFile.set(project.rootProject.layout.projectDirectory.file("models/manifest.json"))
                report.set(project.layout.buildDirectory.file("reports/kestrel-audit/model-hosts.txt"))
            }
            audit.configure { dependsOn(modelHosts) }
        }
        project.pluginManager.withPlugin("com.android.library") {
            configureAndroid(project, rules, audit, isApplication = false)
        }
        project.pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
            val classes = project.extensions.getByType(SourceSetContainer::class.java).getByName("main").output.classesDirs
            val scan = project.tasks.register("kestrelScanNetworkApis", ScanNetworkApisTask::class.java) {
                extraClassDirectories.from(classes)
                rulesFile.set(rules)
                modulePath.set(project.path)
                report.set(project.layout.buildDirectory.file("reports/kestrel-audit/network-apis.txt"))
            }
            audit.configure { dependsOn(scan) }
        }
    }

    private fun configureAndroid(project: Project, rules: RegularFile, audit: TaskProvider<Task>, isApplication: Boolean) {
        val components = project.extensions.getByType(AndroidComponentsExtension::class.java)
        // Debug builds are what the scripts install, so they are audited too.
        components.onVariants(components.selector().all()) { variant ->
            val suffix = variant.name.replaceFirstChar { it.uppercase() }
            val reports = project.layout.buildDirectory.dir("reports/kestrel-audit")
            val scan = project.tasks.register("kestrelScanNetworkApis$suffix", ScanNetworkApisTask::class.java) {
                rulesFile.set(rules)
                modulePath.set(project.path)
                report.set(reports.map { it.file("network-apis-${variant.name}.txt") })
            }
            variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT)
                .use(scan)
                .toGet(ScopedArtifact.CLASSES, ScanNetworkApisTask::classJars, ScanNetworkApisTask::classDirectories)
            audit.configure { dependsOn(scan) }
            if (isApplication) {
                val dependencies = project.tasks.register("kestrelCheckDependencies$suffix", CheckDependenciesTask::class.java) {
                    rootComponent.set(variant.runtimeConfiguration.incoming.resolutionResult.rootComponent)
                    rulesFile.set(rules)
                    report.set(reports.map { it.file("dependencies-${variant.name}.txt") })
                }
                val native = project.tasks.register("kestrelScanNativeLibs$suffix", ScanNativeLibsTask::class.java) {
                    apkDirectory.set(variant.artifacts.get(SingleArtifact.APK))
                    builtArtifactsLoader.set(variant.artifacts.getBuiltArtifactsLoader())
                    release.set(variant.buildType == "release")
                    releaseBuildPaths.add(project.rootDir.absolutePath)
                    releaseBuildPaths.add(components.sdkComponents.sdkDirectory.map { it.asFile.absolutePath })
                    rulesFile.set(rules)
                    report.set(reports.map { it.file("native-libs-${variant.name}.txt") })
                }
                // Which APKs the variant has, which ABIs each one's libraries are for, and their one versionCode (KestrelAbis).
                val abis = project.tasks.register("kestrelCheckApkAbis$suffix", CheckApkAbisTask::class.java) {
                    apkDirectory.set(variant.artifacts.get(SingleArtifact.APK))
                    builtArtifactsLoader.set(variant.artifacts.getBuiltArtifactsLoader())
                    splits.set(KestrelAbis.splits(variant.buildType))
                    supported.set(KestrelAbis.SUPPORTED)
                    report.set(reports.map { it.file("apk-abis-${variant.name}.txt") })
                }
                audit.configure { dependsOn(dependencies, native, abis) }
                if (variant.buildType == "release") {
                    val manifestCheck = project.tasks.register("kestrelCheckManifest$suffix", CheckManifestTask::class.java) {
                        manifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
                        applicationId.set((variant as ApplicationVariant).applicationId)
                        report.set(reports.map { it.file("manifest-${variant.name}.txt") })
                    }
                    val debugClasses = project.tasks.register("kestrelCheckDebugClasses$suffix", CheckDebugClassesTask::class.java) {
                        // Every module's debug and main source roots (plan 8E): a class of a debug source set of any module,
                        // such as :core:privacy's SessionStore, must not reach a release build by any dependency.
                        project.rootProject.allprojects.forEach { module ->
                            debugSourceRoots.from(module.file("src/debug/kotlin"), module.file("src/debug/java"))
                            mainSourceRoots.from(module.file("src/main/kotlin"), module.file("src/main/java"))
                        }
                        report.set(reports.map { it.file("debug-classes-${variant.name}.txt") })
                    }
                    variant.artifacts.forScope(ScopedArtifacts.Scope.ALL)
                        .use(debugClasses)
                        .toGet(ScopedArtifact.CLASSES, CheckDebugClassesTask::classJars, CheckDebugClassesTask::classDirectories)
                    audit.configure { dependsOn(manifestCheck, debugClasses) }
                }
            }
        }
    }
}
