package dev.kestrel.build.audit

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Fails when a release build's merged manifest declares a test hook (design spec, section 16.1) lets the hidden page
 * reader reach the network by itself (section 13.2), or lets Kestrel install an app without the owner's tap (D56).
 */
abstract class CheckManifestTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val manifest: RegularFileProperty

    @get:Input
    abstract val applicationId: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val text = manifest.get().asFile.readText()
        val problems = findTestHooks(text, applicationId.get()).map { "Test hook: $it" } + findPageReaderProblems(text, applicationId.get()) +
            findSilentInstallPermissions(text).map { "Installs without the owner: $it" }
        val reportFile = report.get().asFile
        reportFile.parentFile.mkdirs()
        reportFile.writeText(if (problems.isEmpty()) "No test hooks, no silent installs, and the page reader has no network.\n" else problems.joinToString("\n", postfix = "\n"))
        if (problems.isNotEmpty()) {
            throw GradleException("A release build's manifest breaks the audit's rules (report: $reportFile):\n" + problems.joinToString("\n"))
        }
    }
}
