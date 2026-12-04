package dev.kestrel.build.lint

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SkipWhenEmpty
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.process.ExecOperations
import java.io.ByteArrayInputStream
import java.io.File
import javax.inject.Inject

/**
 * Runs ktlint, Kestrel's Kotlin linter, over [source] with the rules of the repository's `.editorconfig`
 * (docs/building.md, "The Kotlin linter"). ktlint runs in a JVM of its own, from [ktlintClasspath], so that the Kotlin
 * compiler inside it never meets the build's own. The files reach it on its standard input, because a module's list of
 * paths is longer than a Windows command line may be.
 */
abstract class KtlintTask : DefaultTask() {
    @get:InputFiles
    @get:SkipWhenEmpty
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val source: ConfigurableFileCollection

    /**
     * The rules: the repository's `.editorconfig`, which ktlint finds by itself on the way from each file up to the
     * repository's root. It is an input, so that a change of the rules runs the check again.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val editorConfig: RegularFileProperty

    @get:Classpath
    abstract val ktlintClasspath: ConfigurableFileCollection

    /** Where ktlint lists the violations that it found, or for [KtlintFormatTask] those that it could not correct. */
    @get:Internal
    abstract val report: RegularFileProperty

    @get:Inject
    protected abstract val execOperations: ExecOperations

    /** Runs ktlint with [options] over [source]; fails with ktlint's report when it found a violation. */
    protected fun runKtlint(vararg options: String) {
        val reportFile = report.get().asFile
        reportFile.parentFile.mkdirs()
        reportFile.delete()
        // ktlint splits its standard input at the delimiter that --patterns-from-stdin= names, NUL when it is empty, which
        // no path contains. With its default delimiter it read a "\n"-separated list on Windows as one pattern.
        val paths = source.files.sorted().joinToString("\u0000") { it.absolutePath.replace(File.separatorChar, '/') }
        val result = execOperations.javaexec {
            classpath = ktlintClasspath
            mainClass.set(MAIN_CLASS)
            args(
                "--reporter=plain,output=${reportFile.absolutePath}",
                "--log-level=error",
                *options,
                "--patterns-from-stdin=",
            )
            standardInput = ByteArrayInputStream(paths.toByteArray(Charsets.UTF_8))
            isIgnoreExitValue = true
        }
        if (result.exitValue == 0) return
        val violations = if (reportFile.isFile) reportFile.readText().trim() else ""
        if (violations.isEmpty()) {
            throw GradleException("ktlint stopped with exit code ${result.exitValue} and no report; its own output is above.")
        }
        throw GradleException(
            "ktlint found violations of Kestrel's Kotlin style (report: $reportFile). scripts\\gradle.ps1 ktlintFormat " +
                "corrects most of them; docs/building.md names the rules.\n$violations",
        )
    }

    private companion object {
        const val MAIN_CLASS = "com.pinterest.ktlint.Main"
    }
}

/** Checks the Kotlin sources against Kestrel's style; `check` runs it in every module. */
@CacheableTask
abstract class KtlintCheckTask : KtlintTask() {
    @get:OutputFile
    abstract override val report: RegularFileProperty

    @TaskAction
    fun check() = runKtlint()
}

/** Corrects the Kotlin sources in place, and fails with the violations that ktlint cannot correct by itself. */
@UntrackedTask(because = "It rewrites its own inputs, the Kotlin sources, in place.")
abstract class KtlintFormatTask : KtlintTask() {
    @TaskAction
    fun format() = runKtlint("--format")
}
