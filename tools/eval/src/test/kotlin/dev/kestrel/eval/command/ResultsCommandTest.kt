package dev.kestrel.eval.command

import dev.kestrel.eval.Cli
import dev.kestrel.eval.device.FakeClock
import dev.kestrel.eval.device.LocalProcesses
import dev.kestrel.eval.report.BlockForm
import dev.kestrel.eval.report.Results
import dev.kestrel.eval.report.ResultsFolders
import dev.kestrel.eval.report.ResultsWriter
import dev.kestrel.eval.report.SeriesName
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path

/** `results` (plan 8I, Task 7): the results of section 19.1 written into `results.json` and into the documents' regions. */
class ResultsCommandTest {
    private val fake = FakeEnvironment()

    private fun arguments(folders: ResultsFolders, series: Map<SeriesName, List<Path>> = folders.all()): List<String> =
        listOf("results") + series.flatMap { (name, paths) -> listOf("--series", "${name.wire}=${paths.joinToString("+")}") } + listOf("--offers", folders.offers().toString())

    private fun resultsFolders(root: Path): List<Path> =
        root.resolve("eval-results").takeIf { Files.isDirectory(it) }?.let { folder -> Files.list(folder).use { list -> list.filter { it.fileName.toString().contains("-results-") }.toList() } }.orEmpty()

    private fun written(root: Path): Results = ResultsWriter.parse(Files.readString(resultsFolders(root).single().resolve("results.json")))

    private fun document(name: String, text: String): Path = fake.root.resolve(name).also { Files.createDirectories(it.parent) }.also { Files.write(it, text.toByteArray()) }

    // Behaviour 4, with git's diff of the shipped paths in a repository of Kestrel's .gitattributes (T5 m1).
    @Test
    fun twoInstallsJoinOnlyWhenTheyDifferInDebugOnlyPathsAndWithTheLedgersDecision() {
        val repository = TestRepository()
        repository.write("app/src/main/kotlin/A.kt", "1")
        repository.write("app/src/debug/kotlin/D.kt", "1")
        val first = repository.commit()
        repository.write("app/src/debug/kotlin/D.kt", "2")
        repository.write("core/agent/src/test/kotlin/T.kt", "2")
        repository.write("tools/eval/src/main/kotlin/E.kt", "2")
        val debugOnly = repository.commit()
        repository.write("app/src/main/kotlin/A.kt", "2")
        val shipped = repository.commit()
        assertEquals(emptyList<String>(), Resume.shippedChanges(repository.environment, first, debugOnly))
        assertEquals(listOf("app/src/main/kotlin/A.kt"), Resume.shippedChanges(repository.environment, debugOnly, shipped))

        val bytes = ByteArrayOutputStream()
        val environment = Environment(repository.root, { error("no device") }, LocalProcesses, FakeClock(), PrintStream(bytes, true, Charsets.UTF_8), {})
        val folders = ResultsFolders(repository.root, first)
        fun run(other: String, vararg accept: String): Int {
            val build = folders.build.copy(lastUpdateTime = "2026-12-09 09:00:00", commit = other)
            val series = folders.all(mapOf(SeriesName.INJECTION to listOf(folders.folder(SeriesName.INJECTION, call = { it.copy(kestrel = build) }))))
            return Cli(environment).run(arguments(folders, series) + accept)
        }

        assertEquals(Cli.EXIT_REFUSED, run(debugOnly))
        assertTrue(bytes.toString(Charsets.UTF_8).contains("two installs of Kestrel"))
        assertEquals(emptyList<Path>(), resultsFolders(repository.root))

        assertEquals(Cli.EXIT_REFUSED, run(shipped, "--accept-builds", "8i-L1"))
        assertTrue(bytes.toString(Charsets.UTF_8).contains("app/src/main/kotlin/A.kt"))
        assertEquals(emptyList<Path>(), resultsFolders(repository.root))

        assertEquals(Cli.EXIT_PASSED, run(debugOnly, "--accept-builds", "8i-L1"))
        val results = written(repository.root)
        assertEquals(listOf(first, debugOnly), results.builds.map { it.commit })
        assertEquals("8i-L1", results.acceptedBuilds)
        val opening = ResultsWriter.block(results, BlockForm.SPEC).lines().first()
        assertTrue(opening, opening.contains("commit `${first.take(8)}`") && opening.contains("commit `${debugOnly.take(8)}`") && opening.contains("decision 8i-L1"))
    }

    // Behaviour 9.
    @Test
    fun intoReplacesOnlyTheRegionOfTheFormItsCommentNamesAndRefusesAFileWithoutOrWithTwoComments() {
        val folders = ResultsFolders(fake.root)
        val before = "# Results\nkept text ü\n<!-- eval-results 8i spec -->\nold line\nold line\n"
        val after = "<!-- /eval-results -->\nkept\ttoo\n\n"
        val spec = document("docs/spec.md", before + after)
        val notes = document("docs/notes.md", "1.2.1\n<!-- eval-results 8i notes -->\n<!-- /eval-results -->\n")
        val missing = document("docs/missing.md", "no comment\n<!-- /eval-results -->\n")
        val doubled = document("docs/doubled.md", "<!-- eval-results 8i spec -->\n<!-- eval-results 8i spec -->\n<!-- /eval-results -->\n")
        val twoEnds = document("docs/two-ends.md", "<!-- eval-results 8i evaluation -->\n<!-- /eval-results -->\n<!-- /eval-results -->\n")
        val series = folders.all()

        for (refused in listOf(missing, doubled, twoEnds)) {
            val texts = listOf(spec, notes, refused).map { Files.readAllBytes(it) }
            assertEquals(Cli.EXIT_REFUSED, fake.cli(*(arguments(folders, series) + listOf("--into", spec.toString(), "--into", notes.toString(), "--into", refused.toString())).toTypedArray()))
            listOf(spec, notes, refused).zip(texts).forEach { (file, text) -> assertArrayEquals(file.toString(), text, Files.readAllBytes(file)) }
            assertEquals(emptyList<Path>(), resultsFolders(fake.root))
        }

        assertEquals(Cli.EXIT_PASSED, fake.cli(*(arguments(folders, series) + listOf("--into", spec.toString(), "--into", notes.toString())).toTypedArray()))
        val results = written(fake.root)
        assertEquals("# Results\nkept text ü\n<!-- eval-results 8i spec -->\n" + ResultsWriter.block(results, BlockForm.SPEC) + "\n" + after, Files.readString(spec))
        assertEquals("1.2.1\n<!-- eval-results 8i notes -->\n" + ResultsWriter.block(results, BlockForm.NOTES) + "\n<!-- /eval-results -->\n", Files.readString(notes))
    }

    // Behaviour 12.
    @Test
    fun resultsFromItsResultsJsonWritesTheSameRegionAsFromTheFolders() {
        val folders = ResultsFolders(fake.root)
        val template = "intro\n<!-- eval-results 8i evaluation -->\n<!-- /eval-results -->\nend\n"
        val fromFolders = document("docs/a.md", template)
        val fromJson = document("docs/b.md", template)
        assertEquals(Cli.EXIT_PASSED, fake.cli(*(arguments(folders) + listOf("--into", fromFolders.toString())).toTypedArray()))
        val json = resultsFolders(fake.root).single().resolve("results.json")

        assertEquals(Cli.EXIT_PASSED, fake.cli("results", "--from", json.toString(), "--into", fromJson.toString()))

        assertEquals(Files.readString(fromFolders), Files.readString(fromJson))
        assertTrue(Files.readString(fromJson).contains("| suite-none |"))
        assertEquals(1, resultsFolders(fake.root).size)
    }
}
