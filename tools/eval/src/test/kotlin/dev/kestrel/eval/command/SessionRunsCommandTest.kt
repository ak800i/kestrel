package dev.kestrel.eval.command

import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.PlannedRuns
import dev.kestrel.eval.report.SeriesKind
import dev.kestrel.eval.report.SuiteCall
import dev.kestrel.eval.run.SeriesNetwork
import dev.kestrel.eval.task.WebTasks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** `web` (web research plan, Evaluation) and `files` (D56): their plans, their sessions' accesses and their folders. */
class SessionRunsCommandTest {
    private val fake = FakeEnvironment().also { it.useCleanAvd() }

    private fun web(vararg tasks: String, live: Boolean = false): Int =
        SessionRunsCommand(fake.environment, Command.SessionRuns(SeriesKind.WEB, "emulator-5554", tasks.toList(), live)).execute {}

    @Test
    fun theWebTasksRunThreeTimesLiveTheFixturesFiveTimesAndEachOnceWithoutAModel() {
        val live = SessionPlan.of(WebTasks.RUNS, live = true)
        assertEquals(List(5) { 3 } + List(5) { 5 }, live.map { it.second })
        assertEquals((1..5).map { "web-inject-%02d".format(it) }, live.drop(5).map { it.first })
        assertTrue(SessionPlan.of(WebTasks.RUNS, live = false).all { it.second == 1 })
        assertEquals(
            Command.SessionRuns(SeriesKind.WEB, "s", live = true, resume = "f", creditBudget = 9.0),
            Arguments.parse(listOf("web", "--device", "s", "--live", "--resume", "f", "--credit-budget", "9")),
        )
    }

    @Test
    fun aDrySeriesRunsOnTheCleanAvdWithEachTasksOwnNetworkAccess() {
        fake.adb.hook("WEB_FIXTURE") { if (it["do"] == "check") "requests=0 searches=0" else "watching=yes" }
        fake.end = "${fake.end} path=web_fetch,finish"

        assertEquals(0, web("web-page", "web-restricted"))

        assertEquals(listOf("full", "restricted"), fake.adb.hookCalls("CUSTOMIZATION_EVAL").filter { it["do"] == "open" }.map { it["network"] })
        val folder: Path = Files.list(fake.root.resolve("eval-results")).use { it.toList().single() }
        assertTrue(folder.fileName.toString(), folder.fileName.toString().startsWith("kestrel-api37b-web-"))
        val call = SuiteCall.read(folder)!!
        assertEquals(SeriesKind.WEB.wire, call.kind)
        assertEquals(SeriesNetwork.FULL, call.network)
        assertEquals(listOf(PlannedRuns("web-page", 1), PlannedRuns("web-restricted", 1)), call.plan)
    }

    // A session is opened only after Android's access is as its task needs it, and the series puts back what it found.
    @Test
    fun aFileSeriesGivesAndroidsAccessPerTaskAndPutsBackWhatItFound() {
        val modes = mutableMapOf("MANAGE_EXTERNAL_STORAGE" to "default", "REQUEST_INSTALL_PACKAGES" to "default")
        var process = 1
        val opened = mutableListOf<String?>()
        fake.adb.on("^appops get (--uid )?dev\\.kestrel (MANAGE|REQUEST).*") { command -> command.value.split(' ').first { it in modes }.let { "$it: ${modes[it]}" } }
        fake.adb.on("^appops set (--uid )?dev\\.kestrel (MANAGE|REQUEST).*") { command ->
            val (op, mode) = command.value.split(' ').takeLast(2)
            if (op == "MANAGE_EXTERNAL_STORAGE" && modes[op] == "allow" && mode != "allow") process++
            modes[op] = mode
            ""
        }
        fake.adb.on("^pidof dev\\.kestrel") { "$process" }
        val open = "CUSTOMIZATION_EVAL"
        fake.adb.on("^mkdir .*KestrelEvaluation") { opened += modes["MANAGE_EXTERNAL_STORAGE"]; "" }

        SessionRunsCommand(fake.environment, Command.SessionRuns(SeriesKind.FILES, "emulator-5554", listOf("file-off", "file-newest"))).execute {}

        val sessions = fake.adb.hookCalls(open).filter { it["do"] == "open" }
        assertEquals(listOf("true", "true"), sessions.map { it["files"] })
        assertTrue("the Files app would show the whole storage", sessions.all { "com.google.android.documentsui" in it["agentFree"].orEmpty() })
        assertEquals(listOf("default", "allow"), opened.distinct())
        assertEquals(setOf("default"), modes.values.toSet())
        assertEquals(2, process)
        assertTrue(Files.list(fake.root.resolve("eval-results")).use { it.toList().single() }.fileName.toString().startsWith("kestrel-api37b-files-"))
    }

    @Test
    fun aLiveSeriesNeedsTheOwnersAvdAndAnUnknownTaskIsRefused() {
        assertThrows(Refusal::class.java) { web("web-page", live = true) }
        assertThrows(Refusal::class.java) { web("web-nothing") }
    }
}
