package dev.kestrel.build.lint

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * ktlint as the gate runs it: the version that the catalog pins, in a JVM of its own, with the repository's own
 * `.editorconfig`, which each test copies above its files (docs/building.md, "The Kotlin linter").
 */
class KtlintTaskTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val ktlintClasspath = System.getProperty("kestrel.ktlintClasspath").split(File.pathSeparator).map(::File)
    private val rules by lazy { File("../../.editorconfig").copyTo(File(temporary.root, ".editorconfig")) }

    private fun KtlintTask.readsFrom(project: Project, vararg files: File) {
        source.from(*files)
        editorConfig.set(rules)
        ktlintClasspath.from(this@KtlintTaskTest.ktlintClasspath)
        report.set(project.layout.buildDirectory.file("reports/ktlint/$name.txt"))
    }

    private fun kotlinFile(name: String, text: String): File =
        File(temporary.newFolder(), name).apply { writeText(text) }

    /** Checks [files] as `ktlintCheck` does: the task's failure, or null when they follow Kestrel's style. */
    private fun check(vararg files: File): GradleException? {
        val project = ProjectBuilder.builder().withProjectDir(temporary.newFolder()).build()
        val task = project.tasks.register("ktlintCheck", KtlintCheckTask::class.java) { readsFrom(project, *files) }.get()
        return try {
            task.check()
            null
        } catch (e: GradleException) {
            e
        }
    }

    // Packed arguments, an expression body on the next line, a when without blank lines, several statements on one line,
    // several supertypes on the class's line, an annotation on an enum entry's line, a composable whose name starts with
    // a capital and a line longer than any limit: each is how Kestrel's code is written.
    private val kestrelStyle =
        """
        |package dev.kestrel.sample
        |
        |import dev.kestrel.sample.ui.Composable
        |import java.io.File
        |import kotlin.math.max
        |
        |enum class Kind(val wire: String) {
        |    @Deprecated("old") ONE("one"),
        |    TWO("two"),
        |}
        |
        |@Composable
        |fun SampleRow(label: String) {
        |    println(label)
        |}
        |
        |class Both : Runnable, AutoCloseable {
        |    override fun run() = Unit
        |
        |    override fun close() = Unit
        |}
        |
        |class Sample(private val values: List<Int>) {
        |    private val names = setOf(
        |        "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        |        "eleven", "twelve",
        |    )
        |
        |    fun total(): Int =
        |        values.sum() + max(1, names.size)
        |
        |    fun describe(kind: Kind): String = when (kind) {
        |        Kind.ONE ->
        |            "one"
        |        Kind.TWO -> "two"
        |    }
        |
        |    fun lines(file: File): List<String> {
        |        val seen = mutableListOf<String>()
        |        file.forEachLine { seen += it; println(it) }
        |        return seen
        |    }
        |
        |    fun sentence() = "A sentence that is much longer than any line length limit would allow, and it stays on one line, because Kestrel's code has no such limit."
        |}
        |
        """.trimMargin()

    @Test
    fun kestrelsOwnConventionsPassTheCheck() {
        assertNull(check(kotlinFile("Kestrel.kt", kestrelStyle))?.message)
    }

    @Test
    fun aBadlyFormattedFileAmongOthersFailsTheCheckWithEachViolation() {
        val bad = kotlinFile(
            "Bad.kt",
            "package dev.kestrel.sample\n\nimport kotlin.math.max\nimport java.io.*\n\nclass Bad {\n" +
                "  fun total(a: Int,b: Int): Int {\n        return max(a,b)+1 \n    }\n\n\n" +
                "    fun call() = listOf(\n        1,\n        2\n    )\n}",
        )

        val message = check(kotlinFile("Kestrel.kt", kestrelStyle), bad, kotlinFile("Other.kt", kestrelStyle))?.message.orEmpty()

        for (rule in listOf(
            "standard:no-wildcard-imports", "standard:import-ordering", "standard:indent", "standard:comma-spacing",
            "standard:op-spacing", "standard:no-trailing-spaces", "standard:no-consecutive-blank-lines",
            "standard:trailing-comma-on-call-site", "standard:final-newline",
        )) {
            assertTrue("$rule in:\n$message", message.contains("($rule)"))
        }
        assertTrue(message, message.contains("Bad.kt:4:1: Wildcard import"))
        assertFalse(message, message.contains("Kestrel.kt") || message.contains("Other.kt"))
    }

    @Test
    fun formatCorrectsAFileToKestrelsStyle() {
        val file = kotlinFile(
            "Messy.kt",
            "package dev.kestrel.sample\n\nimport kotlin.math.max\nimport java.io.File\n\nclass Messy {\n" +
                "  fun total(a: Int,b: Int): Int {\n        val sum = max(a,b)+1 \n        return sum\n    }\n\n\n" +
                "    fun call() = listOf(\n        File(\"a\"),\n        File(\"b\")\n    )\n}",
        )
        val project = ProjectBuilder.builder().withProjectDir(temporary.newFolder()).build()
        val task = project.tasks.register("ktlintFormat", KtlintFormatTask::class.java) { readsFrom(project, file) }.get()

        task.format()

        assertEquals(
            "package dev.kestrel.sample\n\nimport java.io.File\nimport kotlin.math.max\n\nclass Messy {\n" +
                "    fun total(a: Int, b: Int): Int {\n        val sum = max(a, b) + 1\n        return sum\n    }\n\n" +
                "    fun call() = listOf(\n        File(\"a\"),\n        File(\"b\"),\n    )\n}\n",
            file.readText(),
        )
    }

    @Test
    fun theModuleCheckLintsEverySourceSetAndTheBuildScript() {
        val project = ProjectBuilder.builder().withProjectDir(temporary.newFolder("module")).build()
        val linted = listOf(
            "src/main/kotlin/A.kt", "src/test/kotlin/B.kt", "src/androidTest/kotlin/C.kt", "src/testFixtures/kotlin/D.kt",
            "src/debug/kotlin/E.kt", "src/testDebug/kotlin/F.kt", "src/main/kotlin/scripts/G.kts", "build.gradle.kts",
        )
        val notLinted = listOf("build/generated/H.kt", "src/main/java/I.java", "src/main/res/values/strings.xml", "docs/J.kt")
        for (path in linted + notLinted) File(project.projectDir, path).apply { parentFile.mkdirs() }.writeText("\n")

        project.pluginManager.apply(KtlintPlugin::class.java)

        val check = project.tasks.getByName("ktlintCheck") as KtlintCheckTask
        assertEquals(linted.map { File(project.projectDir, it) }.toSet(), check.source.files)
        assertEquals(check.source.files, (project.tasks.getByName("ktlintFormat") as KtlintFormatTask).source.files)
        assertTrue(project.tasks.getByName("check").taskDependencies.getDependencies(null).contains(check))
    }
}
