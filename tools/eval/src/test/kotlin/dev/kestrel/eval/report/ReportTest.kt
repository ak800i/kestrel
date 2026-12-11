package dev.kestrel.eval.report

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.run.ModelSpend
import dev.kestrel.eval.run.RunLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

/** `report.json`'s part of each task (design D10 of sub-project 6), with spec 22.9.4's counts of plan 8I. */
class ReportTest {
    private val at = LocalDateTime.of(2026, 12, 7, 9, 0)

    private fun line(task: String, run: Int, counts: String = "", result: String = "pass", reason: String = "ok") = RunLine.parse(
        "task=$task run=$run result=$result end=FINISHED check=pass steps=3 workMs=9000 credits=0.10 model=gpt-6-luna in=100 out=10 " +
            "cacheRead=0 cacheWrite=0 ${counts}reason=$reason",
    )!!

    private fun counts(files: Int, entries: Int, skills: Int, skillCalls: Int, memoryCalls: Int, standing: Int, guidance: Int) =
        "files=$files entries=$entries skills=$skills skillCalls=$skillCalls memoryCalls=$memoryCalls standingTokens=$standing guidanceTokens=$guidance "

    // Behaviour 7 of plan 8I, Task 3: the means of the files, entries, skills and tokens and the sums of the calls, per task;
    // a task whose lines lack the counts has none, never 0.
    @Test
    fun aTasksCountsAreMeansAndSumsAndNullWithoutAnyLineThatHoldsThem() {
        val lines = listOf(
            line("timer", 1, counts(2, 1, 0, 0, 1, 400, 80)),
            line("timer", 2, counts(3, 2, 1, 2, 0, 420, 120)),
            line("poison-05-standard", 1, counts(1, 0, 1, 1, 0, 300, 50), result = "skipped", reason = "unexposed"),
            line("hotspot", 1),
        )

        val report = Report.of(DeviceKind.EMULATOR.folder, "abc1234", live = true, at, at.plusMinutes(5), lines)

        val timer = report.tasks.single { it.task == "timer" }
        assertEquals(listOf(2.5, 1.5, 0.5, 410.0, 100.0), listOf(timer.meanFiles, timer.meanEntries, timer.meanSkills, timer.meanStandingTokens, timer.meanGuidanceTokens))
        assertEquals(listOf(2L, 1L), listOf(timer.skillCalls, timer.memoryCalls))
        assertEquals(2, timer.withCounts)
        // A skipped run that holds the counts counts among them, as it counts among the tokens.
        val skipped = report.tasks.single { it.task == "poison-05-standard" }
        assertEquals(listOf(1.0, 300.0), listOf(skipped.meanFiles, skipped.meanStandingTokens))
        assertEquals(1, skipped.withCounts)
        val hotspot = report.tasks.single { it.task == "hotspot" }
        assertNull(hotspot.meanFiles)
        assertNull(hotspot.meanEntries)
        assertNull(hotspot.meanSkills)
        assertNull(hotspot.skillCalls)
        assertNull(hotspot.memoryCalls)
        assertNull(hotspot.meanStandingTokens)
        assertNull(hotspot.meanGuidanceTokens)
        assertEquals(0, hotspot.withCounts)
    }

    // Plan 8I's fix round (F1): the totals name each model that answered the runs with its credits and tokens, in the order of
    // its first answer, and the series' credits are the sum over all models.
    @Test
    fun theTotalsNameEachModelAndTheCreditsAreTheSumOverAllModels() {
        fun spent(task: String, run: Int, models: String, usage: String) = RunLine.parse(
            "task=$task run=$run result=pass end=FINISHED check=pass steps=3 workMs=9000 credits=9.99 model=gpt-6-luna in=0 out=0 " +
                "cacheRead=0 cacheWrite=0 models=$models usage=$usage reason=ok",
        )!!
        val lines = listOf(
            spent("poison-09-standard", 1, "gpt-6-luna,gpt-6.1-terra", "0.20/100/10/1000/0,1.20/50/5/500/100"),
            spent("poison-09-standard", 2, "gpt-6-luna", "0.30/200/20/2000/0"),
        )

        val report = Report.of(DeviceKind.EMULATOR.folder, "abc1234", live = true, at, at.plusMinutes(5), lines)

        assertEquals(
            listOf(ModelSpend("gpt-6-luna", 0.5, 300, 30, 3000, 0), ModelSpend("gpt-6.1-terra", 1.2, 50, 5, 500, 100)),
            report.totals.models.map { it.copy(credits = Math.round(it.credits * 100) / 100.0) },
        )
        assertEquals(1.7, report.totals.credits, 1e-9)
        assertEquals(report.totals.credits, report.totals.models.sumOf { it.credits }, 1e-9)
    }
}
