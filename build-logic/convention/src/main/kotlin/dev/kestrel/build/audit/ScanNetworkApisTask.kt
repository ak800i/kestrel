package dev.kestrel.build.audit

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.util.zip.ZipFile

/**
 * Fails when compiled project code uses network APIs, the tags of the model download and the update (release plan; D57) or a WebView, outside the
 * exceptions in `audit/rules.txt`, or Android's install sessions or the screen's picture,
 * which have none (design spec, section 13.2).
 */
abstract class ScanNetworkApisTask : DefaultTask() {
    /** Android modules: the classes that AGP compiled for the variant. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classDirectories: ListProperty<Directory>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val classJars: ListProperty<RegularFile>

    /** Plain Kotlin modules: the class folders of the main source set. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val extraClassDirectories: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val rulesFile: RegularFileProperty

    /** The Gradle path of the scanned module, such as `:core:privacy`: an exception in the rules applies to one module only. */
    @get:Input
    abstract val modulePath: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    init {
        classDirectories.convention(emptyList())
        classJars.convention(emptyList())
    }

    @TaskAction
    fun scan() {
        val reportFile = report.get().asFile
        reportFile.parentFile.mkdirs()
        val rules = AuditRules.parse(rulesFile.get().asFile.readText())
        val module = modulePath.get()
        val apis = Check(NetworkApiScanner()) { rules.isNetworkClassExcepted(module, it) }
        val restricted = mapOf(
            "The model download's tag" to Check(RequestTagRules.MODEL_DOWNLOAD.scanner()) { rules.isModelDownloadTagExcepted(module, it) },
            "The update's tag" to Check(RequestTagRules.UPDATE.scanner()) { rules.isUpdateTagExcepted(module, it) },
            "A WebView" to Check(WebViewRules.scanner()) { rules.isWebViewExcepted(module, it) },
            "An install session" to Check(InstallSessionRules.scanner()) { false },
            "The screen's picture" to Check(ScreenPictureRules.scanner()) { false },
        )
        fun scan(bytes: ByteArray) {
            apis.scan(bytes)
            restricted.values.forEach { it.scan(bytes) }
        }
        val directories = classDirectories.get().map { it.asFile } + extraClassDirectories.files
        directories.filter { it.isDirectory }.forEach { directory ->
            directory.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".class") }
                .forEach { scan(it.readBytes()) }
        }
        classJars.get().map { it.asFile }.filter { it.isFile }.forEach { jar ->
            ZipFile(jar).use { zip ->
                zip.entries().asSequence()
                    .filter { !it.isDirectory && it.name.endsWith(".class") }
                    .forEach { entry -> scan(zip.getInputStream(entry).use { it.readBytes() }) }
            }
        }
        reportFile.writeText(
            buildString {
                appendLine(if (apis.violations.isEmpty()) "No network API use outside the exceptions." else "Violations:")
                apis.violations.forEach { appendLine(it.toString()) }
                fun section(title: String, findings: List<NetworkFinding>) {
                    if (findings.isEmpty()) return
                    appendLine()
                    appendLine(title)
                    findings.forEach { appendLine(it.toString()) }
                }
                section("Allowed by audit/rules.txt:", apis.excepted)
                restricted.forEach { (what, check) ->
                    section("$what is used outside the exceptions:", check.violations)
                    section("$what, allowed by audit/rules.txt:", check.excepted)
                }
            },
        )
        val failures = buildList {
            if (apis.violations.isNotEmpty()) {
                add("Network APIs are used outside the network gateway (report: $reportFile):\n" + apis.violations.joinToString("\n"))
            }
            restricted.forEach { (what, check) ->
                if (check.violations.isNotEmpty()) {
                    add(
                        "$what is used outside the classes that audit/rules.txt allows (report: $reportFile):\n" +
                            check.violations.joinToString("\n"),
                    )
                }
            }
        }
        if (failures.isNotEmpty()) throw GradleException(failures.joinToString("\n"))
    }
}

/** The findings of one [scanner], split by whether a rule of `audit/rules.txt` names their class. */
private class Check(private val scanner: NetworkApiScanner, private val isExcepted: (String) -> Boolean) {
    val violations = mutableListOf<NetworkFinding>()
    val excepted = mutableListOf<NetworkFinding>()

    fun scan(classBytes: ByteArray) {
        for (finding in scanner.scan(classBytes)) {
            val findings = if (isExcepted(finding.className)) excepted else violations
            if (finding !in findings) findings += finding
        }
    }
}
