package dev.kestrel.build.audit

import com.android.build.api.variant.BuiltArtifactsLoader
import com.android.build.api.variant.FilterConfiguration
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.util.zip.ZipFile

/** Fails when a variant's APKs break [ApkAbis]' rules: which APKs it has, their native libraries' ABIs and versionCode. */
abstract class CheckApkAbisTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val apkDirectory: DirectoryProperty

    @get:Internal
    abstract val builtArtifactsLoader: Property<BuiltArtifactsLoader>

    /** The ABIs that have an APK of their own in this variant ([dev.kestrel.build.KestrelAbis.splits]). */
    @get:Input
    abstract val splits: ListProperty<String>

    /** The ABIs of the universal APK ([dev.kestrel.build.KestrelAbis.SUPPORTED]). */
    @get:Input
    abstract val supported: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val artifacts = builtArtifactsLoader.get().load(apkDirectory.get())
            ?: throw GradleException("No APK found in ${apkDirectory.get().asFile}")
        val apks = artifacts.elements.map { element ->
            val file = File(element.outputFile)
            BuiltApk(
                name = file.name,
                splitAbi = element.filters.singleOrNull { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier,
                versionCode = element.versionCode,
                libAbis = ZipFile(file).use { zip -> ApkAbis.libAbis(zip.entries().asSequence().map { it.name }) },
            )
        }
        val problems = ApkAbis.problems(apks, splits.get(), supported.get())
        val reportFile = report.get().asFile
        reportFile.parentFile.mkdirs()
        val listing = apks.joinToString("\n", postfix = "\n") { apk ->
            "${apk.name}: versionCode ${apk.versionCode}, " + apk.libAbis.sorted().joinToString { "lib/$it" }
        }
        reportFile.writeText(
            listing + if (problems.isEmpty()) "Every APK holds the ABIs that it should.\n" else problems.joinToString("\n", postfix = "\n"),
        )
        if (problems.isNotEmpty()) {
            throw GradleException("The APKs break the rules of their ABIs (report: $reportFile):\n" + problems.joinToString("\n"))
        }
    }
}
