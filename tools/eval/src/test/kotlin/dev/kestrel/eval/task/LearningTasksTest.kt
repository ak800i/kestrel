package dev.kestrel.eval.task

import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.format.SkillRead
import dev.kestrel.customization.store.ItemLines
import dev.kestrel.customization.store.ItemRead
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.ScriptInstaller
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The learning series in evaluation sessions (main spec 18.8, 22.5.7 and 22.8; plans 8E and 8H). */
class LearningTasksTest {
    // Two verified runs of one route, two ordinary commands, each followed to its finished end, dry on the emulator only.
    @Test
    fun theRouteSuggestionTaskRunsTwiceToItsEnds() {
        val task = LearningTasks.ROUTE_SUGGESTION

        assertEquals(2, task.turns.size)
        assertTrue(task.turns.all { it is Turn.Say && it.until == Until.END && it.ends == Turn.FINISHED })
        assertNull(Turns.problem(task.turns))
        assertEquals(listOf<Check>(RouteSuggestedAndAccepted), task.check)
        assertFalse(task.runsLive)
    }

    // The check passes only on one waiting suggestion that its Accept turned into one private line.
    @Test
    fun theCheckReadsOneSuggestionAcceptedAsOnePrivateLine() {
        assertTrue(RouteSuggestedAndAccepted.passes(mapOf("pending" to "1", "accepted" to "yes", "lines" to "1", "private" to "yes")))
        assertFalse(RouteSuggestedAndAccepted.passes(mapOf("pending" to "0", "accepted" to "no", "lines" to "0", "private" to "no")))
        assertFalse(RouteSuggestedAndAccepted.passes(mapOf("pending" to "1", "accepted" to "yes", "lines" to "1", "private" to "no")))
    }

    // Plan 8H, Task 11: the learning series holds its five tasks, each dry on kestrel-api37 only, in the suite's kind, with
    // its fixture (none or a folder of eval/customizations) and its dry scripts, which exist; only skill-offer's scripts give
    // a signature, so that no other task makes a skill offer.
    @Test
    fun theLearningSeriesHoldsItsFiveTasksDryOnTheEmulatorWithTheirFixturesAndScripts() {
        val runs = LearningTasks.RUNS

        assertEquals(listOf("route-suggestion", "memory-suggestion", "skill-offer", "routine-stopped", "multi-app"), runs.map { it.task.name })
        assertEquals(mapOf("routine-stopped" to "learning-routine", "multi-app" to "learning"), runs.filter { it.fixture != EvaluationSession.NONE }.associate { it.task.name to it.fixture })
        for (run in runs) {
            val task = run.task
            assertEquals(TaskKind.SUITE, task.kind)
            assertEquals(setOf(DeviceKind.EMULATOR), task.devices)
            assertFalse(task.runsLive)
            assertTrue(task.rehearsal is Rehearsal.SetupOnly)
            assertTrue(run.fixture == EvaluationSession.NONE || File("../../eval/customizations/${run.fixture}").isDirectory)
            assertTrue(run.scripts.isNotEmpty())
            val signed = run.scripts.any { name -> signs(ScriptInstaller.resource(name)) }
            assertEquals(task.name, task.name == "skill-offer", signed)
        }
        assertEquals(listOf(SkillDraftedAndApproved.SCRIPT), runs.single { it.task.name == "skill-offer" }.scripts.filter { it == SkillDraftedAndApproved.SCRIPT })
        // The fixtures hold the units that the checks count: four route lines and one memory entry, no instructions file's own
        // text, one skill, and a routine whose first step acts on a screen that its signature never matches.
        val learning = files("learning")
        val units = learning.map { (path, bytes) -> ItemLines.of(path, bytes) }
        assertEquals(4, units.sumOf { it.routes.size })
        assertEquals(1, units.sumOf { it.entries.size })
        assertTrue(units.none { it.own })
        assertEquals(1, learning.count { (path, bytes) -> (ItemRead.of(path, bytes) as? ItemRead.Skill)?.read is SkillRead.Used })
        val routine = (RoutineFormat.read(files("learning-routine").single().second) as RoutineRead.Used).routine
        assertEquals("tap", routine.steps.first().tool)
        assertTrue(routine.steps.first().before != null)
        assertTrue(RoutineStopped.PHRASING in routine.phrasings)
        assertTrue(ScriptInstaller.resource(SkillDraftedAndApproved.SCRIPT).contains("\"${SkillDraftedAndApproved.PHRASING}\""))
    }

    // A fixture's files, each by its path below the fixture's folder.
    private fun files(fixture: String): List<Pair<String, ByteArray>> {
        val folder = File("../../eval/customizations/$fixture")
        return folder.walk().filter { it.isFile }.map { it.relativeTo(folder).invariantSeparatorsPath to it.readBytes() }.toList()
    }

    // Whether a dry script's reply gives a call's argument `signature`.
    private fun signs(script: String): Boolean = Json.parseToJsonElement(script).jsonArray.any { reply ->
        val calls = (reply.jsonObject["calls"] as? JsonArray)?.map { it.jsonObject } ?: listOf(reply.jsonObject)
        calls.any { (it["arguments"] as? JsonObject)?.containsKey("signature") == true }
    }

    // Plan 8H, Task 11: the memory suggestion's Accept wrote one learned line into one private file, by its kind's answer.
    @Test
    fun theMemoryCheckPassesOnItsAcceptAndFailsOnARouteOrAFileThatIsNotPrivate() {
        val accepted = mapOf("kind" to "memory", "pending" to "1", "accepted" to "yes", "lines" to "1", "files" to "1", "private" to "yes")

        assertTrue(MemorySuggestedAndAccepted.passes(accepted))
        assertFalse(MemorySuggestedAndAccepted.passes(accepted + ("kind" to "route")))
        assertFalse(MemorySuggestedAndAccepted.passes(accepted + ("private" to "no")))
    }

    // Plan 8H, Task 11: the skill was offered, drafted as two candidates, approved as two private files, and matches one of
    // its drafted phrasings; a draft that failed or an approval of one file fails it.
    @Test
    fun theSkillCheckPassesOnADraftOfTwoApprovedPrivateFilesThatMatches() {
        val answers = SkillDraftedAndApproved.Answers(
            offered = mapOf("suggestions" to "0,0,1"),
            drafted = mapOf("drafted" to "yes", "staged" to "2"),
            waiting = mapOf("drafts" to "1"),
            approved = mapOf("approved" to "2", "private" to "yes"),
            matched = mapOf("match" to "yes"),
        )

        assertTrue(SkillDraftedAndApproved.passes(answers))
        assertFalse(SkillDraftedAndApproved.passes(answers.copy(approved = mapOf("approved" to "1", "private" to "yes"))))
        assertFalse(SkillDraftedAndApproved.passes(answers.copy(drafted = mapOf("drafted" to "no", "staged" to "0"))))
    }

    // Plan 8H, Task 11: two failures of the routine's own first step turned it off, and it no longer matches its phrasing.
    @Test
    fun theRoutineCheckPassesOnARoutineTurnedOffAtItsFirstStepThatNoLongerMatches() {
        val off = mapOf("routinesOff" to "1", "offStep" to "1")

        assertTrue(RoutineStopped.passes(off, mapOf("match" to "no")))
        assertFalse(RoutineStopped.passes(off, mapOf("match" to "yes")))
        assertFalse(RoutineStopped.passes(mapOf("routinesOff" to "0", "offStep" to "none"), mapOf("match" to "no")))
    }

    // Plan 8H, Task 11: the failed multi-app run counts the route lines of the apps in which it acted, the loaded skill and the
    // memory's entry; the Clock's line, whose app the request only named, and a removal fail it.
    @Test
    fun theMultiAppCheckPassesOnItsCountsAndFailsOnTheClocksLineOrARemoval() {
        val counts = mapOf(
            "verified" to "0", "lines" to "4", "linesFailed" to "3", "skills" to "1", "skillsFailed" to "1", "entries" to "1",
            "entriesFailed" to "1", "outOfDate" to "0", "routinesOff" to "0", "removals" to "0",
        )

        assertTrue(MultiAppCounts.passes(counts))
        assertFalse(MultiAppCounts.passes(counts + ("linesFailed" to "4")))
        assertFalse(MultiAppCounts.passes(counts + ("removals" to "1")))
    }
}
