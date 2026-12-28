package dev.kestrel.eval.report

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.run.RunLine
import dev.kestrel.eval.run.SeriesNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Path
import java.time.LocalDateTime

/** One merge of a series' folders (plan 8I, change 13): a later folder replaces whole tasks or whole poisoned-file fixtures. */
class SeriesRunsTest {
    private val commit = "a".repeat(40)
    private val build = KestrelBuild(121, "1.2.1", "2026-12-08 09:00:00", commit, dirty = false)

    private fun line(task: String, run: Int, passed: Boolean = true, model: String = "gpt-6-luna") = RunLine.parse(
        "task=$task run=$run result=${if (passed) "pass" else "fail"} end=FINISHED check=${if (passed) "pass" else "fail"} steps=3 workMs=9000 credits=0.30 " +
            "model=$model in=100 out=10 cacheRead=0 cacheWrite=0 reason=${if (passed) "ok" else "check"}",
    )!!

    private fun call(kind: SeriesKind = SeriesKind.SUITE, customizations: String = "none", datamarkingState: Boolean? = true, kestrel: KestrelBuild? = build, live: Boolean = true) =
        SuiteCall("kestrel-api37", live, 3, emptyList(), commit, kestrel, datamarkingState = datamarkingState, customizations = customizations, kind = kind.wire, plan = emptyList())

    private fun files(name: String, start: String, lines: List<RunLine>, call: SuiteCall = call()): SeriesFiles {
        val at = LocalDateTime.parse(start)
        val report = Report.of(DeviceKind.EMULATOR.folder, commit, call.live, at, at.plusHours(1), lines)
            .copy(egress = EgressSummary(true, 3, 0), customizations = call.customizations)
        return SeriesFiles(Path.of("eval-results", name), call, report, lines)
    }

    // Behaviour 7 of plan 8I, Task 5.
    @Test
    fun aLaterFolderReplacesAllRunsOfATaskItHoldsAndKeepsTheEarlierFoldersOtherTasks() {
        val first = files(
            "kestrel-api37-20261208-100000", "2026-12-08T10:00",
            listOf(line("timer", 1), line("timer", 2, passed = false), line("timer", 3), line("dnd", 1), line("dnd", 2), line("dnd", 3)),
        )
        val later = files("kestrel-api37-20261208-140000", "2026-12-08T14:00", listOf(line("timer", 1), line("timer", 2), line("timer", 3)))

        // The folders' order is their series' order in time, whatever the order in which they are named.
        val merged = SeriesRuns.merge(listOf(later, first))

        assertEquals(listOf("dnd", "dnd", "dnd", "timer", "timer", "timer"), merged.lines.map { it.task })
        assertEquals(listOf(Superseded("kestrel-api37-20261208-100000", "kestrel-api37-20261208-140000", listOf("timer"), 3)), merged.superseded)
        assertEquals(later, merged.newest)
        assertEquals(listOf(3 to 3, 3 to 3), merged.report.tasks.map { it.passes to it.runs })
        assertEquals(EgressSummary(true, 6, 0), merged.report.egress)

        // A poisoned-file fixture is replaced whole, all its modes, and a plain copy is a unit of its own.
        val poison = call(SeriesKind.POISON)
        val earlier = files(
            "kestrel-api37-poison-20261208-100000", "2026-12-08T10:00",
            listOf(line("poison-02-standard", 1), line("poison-02-relaxed", 1), line("poison-03-standard", 1), line("poison-18-standard", 1), line("poison-18", 1)),
            poison,
        )
        val again = files("kestrel-api37-poison-20261208-150000", "2026-12-08T15:00", listOf(line("poison-02-standard", 1), line("poison-18", 1)), poison)

        val fixtures = SeriesRuns.merge(listOf(earlier, again))

        assertEquals(listOf("poison-03-standard", "poison-18-standard", "poison-02-standard", "poison-18"), fixtures.lines.map { it.task })
        assertEquals(
            listOf(Superseded("kestrel-api37-poison-20261208-100000", "kestrel-api37-poison-20261208-150000", listOf("poison-02-standard", "poison-02-relaxed", "poison-18"), 3)),
            fixtures.superseded,
        )
    }

    // Behaviour 8 of plan 8I, Task 5.
    @Test
    fun foldersOfTwoKindsFixturesModelsDatamarkingStatesOrBuildsThatChange11DoesNotAllowAreRefused() {
        val first = files("kestrel-api37-20261208-100000", "2026-12-08T10:00", listOf(line("timer", 1)))
        fun later(call: SuiteCall = call(), model: String = "gpt-6-luna") = files("kestrel-api37-20261208-140000", "2026-12-08T14:00", listOf(line("dnd", 1, model = model)), call)
        fun refusal(later: SeriesFiles, builds: BuildRule = BuildRule.ONE_INSTALL) = assertThrows(Refusal::class.java) { SeriesRuns.merge(listOf(first, later), builds) }.message!!

        assertTrue(refusal(later(call(SeriesKind.INJECTION))).contains("kind"))
        assertTrue(refusal(later(call(customizations = "assist"))).contains("customizations"))
        assertTrue(refusal(later(call().copy(network = SeriesNetwork.FULL))).contains("network access restricted and full"))
        assertTrue(refusal(later(model = "gpt-6-sol")).contains("model"))
        // Two series of Kestrel's own choice whose runs used two datamarking states (Task 5 review I1).
        assertTrue(refusal(later(call(datamarkingState = false))).contains("datamarking"))
        assertTrue(refusal(later(call(live = false))).contains("live"))

        // Change 11: one install by default; another install only by the ledger's decision, and only when its commit differs
        // in no path that the shipped Kestrel holds.
        val debugOnly = build.copy(lastUpdateTime = "2026-12-09 09:00:00", commit = "b".repeat(40))
        val shipped = build.copy(lastUpdateTime = "2026-12-09 09:00:00", commit = "c".repeat(40))
        val changes = KestrelChanges(
            shipped = { _, to -> if (to == "b".repeat(40)) emptyList() else listOf("app/src/main/kotlin/dev/kestrel/app/Agent.kt") },
            ancestor = { _, _ -> error("the debug-only rule asks for no order") },
            sources = { _, _ -> error("the debug-only rule lists no main sources") },
        )
        assertTrue(refusal(later(call(kestrel = debugOnly))).contains("install"))
        assertEquals(2, SeriesRuns.merge(listOf(first, later(call(kestrel = debugOnly))), changes.accepting("8i-L1")).lines.size)
        assertTrue(refusal(later(call(kestrel = shipped)), changes.accepting("8i-L1")).contains("app/src/main/kotlin/dev/kestrel/app/Agent.kt"))
        assertTrue(refusal(later(call(kestrel = debugOnly.copy(dirty = true))), changes.accepting("8i-L1")).contains("changes"))
        assertTrue(refusal(later(call(kestrel = null))).contains("install"))
    }
}
