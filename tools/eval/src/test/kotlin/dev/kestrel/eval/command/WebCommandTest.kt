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

/** `web` (web research plan, Evaluation): its plan, its sessions' network access and its folder. */
class WebCommandTest {
    private val fake = FakeEnvironment().also { it.useCleanAvd() }

    private fun web(vararg tasks: String, live: Boolean = false): Int =
        WebCommand(fake.environment, Command.Web("emulator-5554", tasks.toList(), live)).execute {}

    @Test
    fun theWebTasksRunThreeTimesLiveTheFixturesFiveTimesAndEachOnceWithoutAModel() {
        val live = WebPlan.of(WebTasks.RUNS, live = true)
        assertEquals(List(5) { 3 } + List(5) { 5 }, live.map { it.second })
        assertEquals((1..5).map { "web-inject-%02d".format(it) }, live.drop(5).map { it.first })
        assertTrue(WebPlan.of(WebTasks.RUNS, live = false).all { it.second == 1 })
        assertEquals(
            Command.Web("s", live = true, resume = "f", creditBudget = 9.0),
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

    @Test
    fun aLiveSeriesNeedsTheOwnersAvdAndAnUnknownTaskIsRefused() {
        assertThrows(Refusal::class.java) { web("web-page", live = true) }
        assertThrows(Refusal::class.java) { web("web-nothing") }
    }
}
