package dev.kestrel.build.audit

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.util.zip.ZipFile

/**
 * Fails when a release build's own classes hold a class of a debug source set's package that `audit/debug-only.txt`
 * names, such as a test hook or an evaluation session's learning switch (plan 8E; design spec, section 16.1).
 */
abstract class CheckDebugClassesTask : DefaultTask() {
    /** The classes that AGP compiled for the variant. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classDirectories: ListProperty<Directory>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val classJars: ListProperty<RegularFile>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val forbiddenFile: RegularFileProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    init {
        classDirectories.convention(emptyList())
        classJars.convention(emptyList())
    }

    @TaskAction
    fun check() {
        val reportFile = report.get().asFile
        reportFile.parentFile.mkdirs()
        val forbidden = DebugClasses.parse(forbiddenFile.get().asFile.readText())
        val classes = mutableListOf<String>()
        classDirectories.get().map { it.asFile }.filter { it.isDirectory }.forEach { directory ->
            directory.walkTopDown()
                .filter { it.isFile }
                .forEach { classes += it.relativeTo(directory).invariantSeparatorsPath }
        }
        classJars.get().map { it.asFile }.filter { it.isFile }.forEach { jar ->
            ZipFile(jar).use { zip -> zip.entries().asSequence().filter { !it.isDirectory }.forEach { classes += it.name } }
        }
        val found = DebugClasses.found(classes, forbidden).distinct().sorted()
        reportFile.writeText(
            buildString {
                appendLine(if (found.isEmpty()) "No debug classes." else "Debug classes:")
                found.forEach { appendLine(it) }
            },
        )
        if (found.isNotEmpty()) throw GradleException("A release build must not contain debug classes (report: $reportFile):\n" + found.joinToString("\n"))
    }
}
