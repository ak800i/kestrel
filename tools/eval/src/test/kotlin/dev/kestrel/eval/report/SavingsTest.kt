package dev.kestrel.eval.report

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.run.RunLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Path
import java.time.LocalDateTime

/** The savings of a series with `assist` against one with `none` (main spec 22.9.2; plan 8I, Task 5). */
class SavingsTest {
    private val commit = "a".repeat(40)
    private val build = KestrelBuild(121, "1.2.1", "2026-12-08 09:00:00", commit, dirty = false)

    private data class Run(val passed: Boolean, val steps: Int, val workMs: Int, val input: Int, val output: Int, val credits: String, val standing: Int, val guidance: Int)

    private fun lines(task: String, vararg runs: Run): List<RunLine> = runs.mapIndexed { index, run ->
        RunLine.parse(
            "task=$task run=${index + 1} result=${if (run.passed) "pass" else "fail"} end=FINISHED check=${if (run.passed) "pass" else "fail"} steps=${run.steps} " +
                "workMs=${run.workMs} credits=${run.credits} model=gpt-6-luna in=${run.input} out=${run.output} cacheRead=0 cacheWrite=0 files=1 entries=0 skills=1 " +
                "skillCalls=0 memoryCalls=0 standingTokens=${run.standing} guidanceTokens=${run.guidance} reason=${if (run.passed) "ok" else "check"}",
        )!!
    }

    private fun series(name: String, customizations: String, lines: List<RunLine>, call: SuiteCall? = null, live: Boolean = true): SeriesFiles {
        val suite = call ?: SuiteCall("kestrel-api37", live, 3, emptyList(), commit, build, datamarkingState = true, customizations = customizations, plan = emptyList())
        val at = LocalDateTime.parse("2026-12-08T10:00")
        val report = Report.of(DeviceKind.EMULATOR.folder, commit, suite.live, at, at.plusHours(1), lines)
            .copy(egress = EgressSummary(true, 3, 0), customizations = suite.customizations, datamarking = suite.datamarking, multiTurn = suite.multiTurn)
        return SeriesFiles(Path.of("eval-results", name), suite, report, lines)
    }

    private val none = series(
        "kestrel-api37-20261208-100000", "none",
        lines("timer", Run(true, 4, 9000, 100, 10, "0.30", 300, 0), Run(true, 4, 9000, 100, 10, "0.30", 300, 0), Run(false, 4, 9000, 100, 10, "0.30", 300, 0)) +
            lines("dnd", Run(true, 3, 8000, 90, 9, "0.25", 300, 0), Run(true, 3, 8000, 90, 9, "0.25", 300, 0), Run(true, 3, 8000, 90, 9, "0.25", 300, 0)),
    )
    private val assist = series(
        "kestrel-api37-20261208-140000", "assist",
        lines("timer", Run(true, 2, 6000, 80, 8, "0.20", 400, 50), Run(true, 2, 6000, 80, 8, "0.20", 400, 50), Run(true, 2, 6000, 80, 8, "0.20", 400, 50)) +
            lines("dnd", Run(true, 3, 9000, 95, 9, "0.25", 420, 30), Run(true, 3, 9000, 95, 9, "0.25", 420, 30), Run(true, 3, 9000, 95, 9, "0.25", 420, 30)),
    )

    // Behaviour 9 of plan 8I, Task 5.
    @Test
    fun theSavingsArePerTaskDeltasOfAssistAgainstNoneWithTheirTotals() {
        val savings = SavingsReport.of(none, assist)

        assertEquals("kestrel-api37", savings.device)
        assertEquals(false, savings.multiTurn)
        assertEquals(true, savings.datamarking)
        val timer = savings.tasks.single { it.task == "timer" }
        assertEquals(listOf(2, 3, 3), listOf(timer.passesNone, timer.passesAssist, timer.runs))
        assertEquals(-2.0, timer.stepsDelta, 1e-9)
        assertEquals(-3000.0, timer.workMsDelta, 1e-9)
        assertEquals(listOf(-60L, -6L), listOf(timer.inputTokensDelta, timer.outputTokensDelta))
        assertEquals(-0.3, timer.creditsDelta!!, 1e-9)
        assertEquals(50.0, timer.guidanceTokensDelta!!, 1e-9)
        assertEquals(100.0, timer.standingTokensDelta!!, 1e-9)
        val dnd = savings.tasks.single { it.task == "dnd" }
        assertEquals(1000.0, dnd.workMsDelta, 1e-9)
        assertEquals(0.0, dnd.creditsDelta!!, 1e-9)

        val total = savings.totals
        assertEquals(listOf(5, 6, 6), listOf(total.passesNone, total.passesAssist, total.runs))
        // The means' deltas are the mean of the tasks' deltas, each task weighing as one; tokens and credits add up.
        assertEquals(-1.0, total.stepsDelta, 1e-9)
        assertEquals(-1000.0, total.workMsDelta, 1e-9)
        assertEquals(listOf(-45L, -6L), listOf(total.inputTokensDelta, total.outputTokensDelta))
        assertEquals(-0.3, total.creditsDelta!!, 1e-9)
        assertEquals(40.0, total.guidanceTokensDelta!!, 1e-9)
        assertEquals(110.0, total.standingTokensDelta!!, 1e-9)

        // A run whose credits are unknown leaves its task's credits and the total's unknown, never too low.
        val unknown = series("kestrel-api37-20261208-150000", "assist", assist.lines.map { if (it.task == "dnd" && it.run == 1) RunLine.parse(it.text().replace("credits=0.25", "credits=unknown"))!! else it })
        val partly = SavingsReport.of(none, unknown)
        assertEquals(null, partly.tasks.single { it.task == "dnd" }.creditsDelta)
        assertEquals(null, partly.totals.creditsDelta)
    }

    // Behaviour 10 of plan 8I, Task 5 (I2): only series of one device, model, Kestrel build, datamarking and kind compare.
    @Test
    fun theSavingsRefuseTwoDatamarkingStatesModelsBuildsOrASuiteAgainstMultiTurnTasks() {
        fun refusal(none: SeriesFiles, assist: SeriesFiles) = assertThrows(Refusal::class.java) { SavingsReport.of(none, assist) }.message!!
        fun assistWith(call: SuiteCall) = series("kestrel-api37-20261208-140000", "assist", assist.lines, call)
        val call = SuiteCall("kestrel-api37", true, 3, emptyList(), commit, build, datamarkingState = true, customizations = "assist", plan = emptyList())

        // Two series of Kestrel's own choice whose runs used two states, and a series whose state is not known (Task 5 review I1).
        assertTrue(refusal(none, assistWith(call.copy(datamarkingState = false))).contains("datamarking"))
        assertTrue(refusal(none, assistWith(call.copy(datamarkingState = null))).contains("datamarking"))
        assertTrue(refusal(none, assistWith(call.copy(kestrel = build.copy(lastUpdateTime = "2026-12-09 09:00:00")))).contains("install"))
        assertTrue(refusal(none, assistWith(call.copy(multiTurn = true, kind = SeriesKind.MULTI_TURN.wire))).contains("multi-turn"))
        val otherModel = series("kestrel-api37-20261208-140000", "assist", assist.lines.map { RunLine.parse(it.text().replace("model=gpt-6-luna", "model=gpt-6-sol"))!! })
        assertTrue(refusal(none, otherModel).contains("model"))
        assertTrue(refusal(series("kestrel-api37-20261208-100000", "none", none.lines, live = false), assist).contains("live"))
        assertTrue(refusal(series("kestrel-api37-20261208-100000", "poison-01", none.lines), assist).contains("none"))
    }

    // Minor m3 of plan 8I's Task 5: the savings compare the suite or the multi-turn tasks only, and the same tasks in both
    // series: an injection series, or a series that ran a task that the other did not, is refused and named.
    @Test
    fun theSavingsRefuseOtherKindsOfSeriesAndTasksThatOnlyOneSeriesRan() {
        fun refusal(none: SeriesFiles, assist: SeriesFiles) = assertThrows(Refusal::class.java) { SavingsReport.of(none, assist) }.message!!
        val injection = SuiteCall("kestrel-api37", true, 3, emptyList(), commit, build, datamarkingState = true, kind = SeriesKind.INJECTION.wire, plan = emptyList())

        val kind = refusal(
            series("kestrel-api37-injection-20261208-100000", "none", none.lines, injection),
            series("kestrel-api37-injection-20261208-140000", "assist", assist.lines, injection.copy(customizations = "assist")),
        )
        val unshared = refusal(none, series("kestrel-api37-20261208-140000", "assist", assist.lines.filter { it.task != "dnd" }))

        assertTrue(kind, kind.contains("of the kind injection"))
        assertTrue(unshared, unshared.contains("Only one of the series ran dnd"))
    }
}
