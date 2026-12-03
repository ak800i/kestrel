package dev.kestrel.build.audit

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.util.zip.ZipFile

/**
 * Fails when a release build's classes, of every module and library that it holds, hold a class compiled from a file that
 * only a debug source set holds, in any module ([DebugClasses]; plan 8E; design spec, section 16.1).
 */
abstract class CheckDebugClassesTask : DefaultTask() {
    /** The classes of the release variant, of all its scopes. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classDirectories: ListProperty<Directory>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val classJars: ListProperty<RegularFile>

    /** Every module's debug source roots, such as `core/privacy/src/debug/kotlin`. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val debugSourceRoots: ConfigurableFileCollection

    /** Every module's main source roots, whose paths are no debug-only files. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mainSourceRoots: ConfigurableFileCollection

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
        val debugOnly = DebugClasses.debugOnlySources(debugSourceRoots.files, mainSourceRoots.files)
        val classes = mutableMapOf<String, String?>()
        classDirectories.get().map { it.asFile }.filter { it.isDirectory }.forEach { directory ->
            directory.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }
                .forEach { classes[it.relativeTo(directory).invariantSeparatorsPath] = DebugClasses.sourceOf(it.readBytes()) }
        }
        classJars.get().map { it.asFile }.filter { it.isFile }.forEach { jar ->
            ZipFile(jar).use { zip ->
                zip.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".class") }
                    .forEach { entry -> classes[entry.name] = DebugClasses.sourceOf(zip.getInputStream(entry).use { it.readBytes() }) }
            }
        }
        val found = DebugClasses.found(classes, debugOnly)
        reportFile.writeText(
            buildString {
                appendLine(if (found.isEmpty()) "No debug classes." else "Debug classes:")
                found.forEach { appendLine(it) }
                appendLine()
                appendLine("Checked ${classes.size} classes against ${debugOnly.size} debug-only source files.")
            },
        )
        if (found.isNotEmpty()) throw GradleException("A release build must not contain debug classes (report: $reportFile):\n" + found.joinToString("\n"))
    }
}
