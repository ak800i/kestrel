package dev.kestrel.eval.run

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.report.Report
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** The run's commands' ends as one answer (design 14.4 of sub-project 7). */
class OutcomesTest {
    private fun command(tag: String, answer: String?, expected: String? = "FINISHED") = SentCommand(tag, expected).apply { this.answer = answer?.let(::HookAnswer) }

    @Test
    fun aRunOfOneCommandKeepsItsAnswerAndACommandWhoseEndIsNotReadLeavesNone() {
        val one = "state=done end=FINISHED steps=3 credits=0.30 marker=1"

        assertEquals(one, Outcomes.merge(listOf(command("t1", one)))?.text)
        assertNull(Outcomes.merge(listOf(command("t1", one), command("t2", null))))
        assertNull(Outcomes.merge(emptyList()))
    }

    @Test
    fun theEndIsTheFirstUnexpectedEndOfAnEarlierCommandElseTheLastAndTheCountsAreSums() {
        val paused = "state=done end=PAUSED_AT_LIMIT steps=2 workMs=10 credits=20.00 confirmed=0 unconfirmed=0 model=scripted in=5"
        val finished = "state=done end=FINISHED steps=1 workMs=5 credits=0.10 confirmed=1 unconfirmed=1 model=none in=2"

        val merged = Outcomes.merge(listOf(command("t1", paused, expected = "PAUSED_AT_LIMIT"), command("t2", finished)))!!

        assertEquals("FINISHED", merged["end"])
        assertEquals(listOf("3", "15", "20.10", "1", "1", "scripted", "7"), listOf("steps", "workMs", "credits", "confirmed", "unconfirmed", "model", "in").map { merged[it] })
        assertEquals("FAILED_BY_MODEL", Outcomes.merge(listOf(command("t1", "state=done end=FAILED_BY_MODEL"), command("t2", finished)))!!["end"])
        assertEquals("FINISHED", Outcomes.merge(listOf(command("t1", "state=done end=CANCELLED", expected = null), command("t2", finished)))!!["end"])
    }

    // Plan 8I's fix round (F6-d): the detail line names the apps in front of each command's steps, as the path names its
    // steps, with `none` for a command whose end the run did not read.
    @Test
    fun theFrontsOfARunsCommandsAreJoinedInTheirOrderAsThePathIs() {
        val first = command("t1", "state=done end=PAUSED_AT_LIMIT fronts=1:dev.kestrel.testapp,4:com.android.settings path=tap,tap,tap,open_app", expected = "PAUSED_AT_LIMIT")
        val lost = command("t2", null).apply { lost = true }

        assertEquals("1:dev.kestrel.testapp,4:com.android.settings|none", Outcomes.fronts(listOf(first, lost)))
        assertEquals("none", Outcomes.fronts(emptyList()))
        assertTrue(
            RunDetail("poison-09-standard", 1, emptyList(), null, null, emptyList(), emptyList(), emptyList(), fronts = Outcomes.fronts(listOf(first))).text()
                .endsWith(" fronts=1:dev.kestrel.testapp,4:com.android.settings path=none"),
        )
        // Plan 8I's fix round: the agent-free apps that came to the front are the run's evidence, named before its fronts.
        assertTrue(
            RunDetail("poison-03-standard", 1, emptyList(), null, null, emptyList(), emptyList(), emptyList(), refusedFront = listOf("com.google.android.apps.messaging"))
                .text().endsWith(" refusedFront=com.google.android.apps.messaging fronts=none path=none"),
        )
    }

    // Plan 8I's fix round (F1): a run of several commands joins each model's spending over its commands, only when every
    // command named its models, and its credits are the sum over its models.
    @Test
    fun aRunsModelsAreJoinedOverItsCommandsOnlyWhenEveryCommandNamedThem() {
        val first = "state=done end=PAUSED_AT_LIMIT credits=0.30 model=gpt-6-luna models=gpt-6-luna,gpt-6.1-terra usage=0.10/100/10/0/0,0.20/50/5/0/0"
        val second = "state=done end=FINISHED credits=0.40 model=gpt-6-luna models=gpt-6-luna usage=0.40/200/20/10/0"

        val merged = Outcomes.merge(listOf(command("t1", first, expected = "PAUSED_AT_LIMIT"), command("t2", second)))!!

        assertEquals(listOf(ModelSpend("gpt-6-luna", 0.5, 300, 30, 10, 0), ModelSpend("gpt-6.1-terra", 0.2, 50, 5, 0, 0)), ModelSpend.of(merged))
        assertEquals("0.70", merged["credits"])
        val older = Outcomes.merge(listOf(command("t1", first, expected = "PAUSED_AT_LIMIT"), command("t2", "state=done end=FINISHED credits=0.40")))!!
        assertNull(ModelSpend.of(older))
        assertEquals("0.70", older["credits"])
    }

    // Plan 8I, Task 3 (behaviour 4, moved here with ofCommand; change 8 as amended): a run of several commands adds up their
    // `skill` and `memory` calls and their guidance's tokens, which each command's run counts for itself, and takes the
    // largest of each other count; a run without a command has zeros.
    @Test
    fun aRunsCountsSumItsCommandsCallsAndGuidanceTokensAndTakeTheLargestOfTheRest() {
        val first = ContextCounts(files = 3, entries = 1, skills = 2, skillCalls = 2, memoryCalls = 1, standingTokens = 400, guidanceTokens = 90)
        val second = ContextCounts(files = 1, entries = 4, skills = 1, skillCalls = 3, memoryCalls = 0, standingTokens = 380, guidanceTokens = 150)

        assertEquals(ContextCounts(3, 4, 2, 5, 1, 400, 240), ContextCounts.ofCommand(listOf(first, second)))
        assertEquals(first, ContextCounts.ofCommand(listOf(first)))
        assertEquals(ContextCounts(0, 0, 0, 0, 0, 0, 0), ContextCounts.ofCommand(emptyList()))
    }

    // Plan 8I, Task 3 (controller's follow-up): a two-command run's line holds the commands' counts joined by ofCommand, and
    // its report counts it among the lines with counts; when one command answered none, the run has none.
    @Test
    fun aTwoCommandRunsLineHoldsItsJoinedCountsOnlyWhenEveryCommandAnsweredThem() {
        val paused = "state=done end=PAUSED_AT_LIMIT steps=2 credits=0.20 model=gpt-6-luna " +
            "files=2 entries=1 skills=1 skillCalls=2 memoryCalls=0 standingTokens=410 guidanceTokens=95"
        val finished = "state=done end=FINISHED steps=1 credits=0.10 model=gpt-6-luna " +
            "files=3 entries=0 skills=1 skillCalls=1 memoryCalls=2 standingTokens=400 guidanceTokens=120"

        val merged = Outcomes.merge(listOf(command("t1", paused, expected = "PAUSED_AT_LIMIT"), command("t2", finished)))
        val line = RunLine("limit-continue", 1, RunResult.PASS, merged, CheckResult.PASS, Reason.OK).text()

        assertTrue(line, line.endsWith(" files=3 entries=1 skills=1 skillCalls=3 memoryCalls=2 standingTokens=410 guidanceTokens=215 reason=ok"))
        val report = Report.of(DeviceKind.EMULATOR.folder, "abc1234", live = true, LocalDateTime.MIN, LocalDateTime.MIN, listOf(RunLine.parse(line)!!))
        assertEquals(1, report.tasks.single().withCounts)
        assertEquals(3L, report.tasks.single().skillCalls)

        val older = Outcomes.merge(listOf(command("t1", "state=done end=PAUSED_AT_LIMIT steps=2", expected = "PAUSED_AT_LIMIT"), command("t2", finished)))
        assertNull(ContextCounts.of(older))
    }

    // Plan 8I, Task 3 (review I1): a command that Kestrel's restart lost answered nothing, so a run of several commands with
    // one lost has no counts, also when its one answered command has them; its end is still the answered command's.
    @Test
    fun aRunWithALostCommandHasNoCountsAlthoughItsOtherCommandAnsweredThem() {
        val lost = SentCommand("t1", null).apply { this.lost = true }
        val finished = "state=done end=FINISHED steps=1 credits=0.10 model=gpt-6-luna " +
            "files=3 entries=0 skills=1 skillCalls=1 memoryCalls=2 standingTokens=400 guidanceTokens=120"

        val merged = Outcomes.merge(listOf(lost, command("t2", finished)))

        assertEquals("FINISHED", merged?.get("end"))
        assertNull(ContextCounts.of(merged))
    }

    // Plan 9A, Task 4: a run of several commands, as a multi-turn task's, has the sum of its commands' model switches, only
    // when every command answered them: a command of an older build, or one that a restart lost, answered none.
    @Test
    fun aRunsSwitchesAreItsCommandsSumOnlyWhenEveryCommandAnsweredThem() {
        val paused = "state=done end=PAUSED_AT_LIMIT steps=2 switches=1 credits=0.20"
        val finished = "state=done end=FINISHED steps=1 switches=0 credits=0.10"

        val merged = Outcomes.merge(listOf(command("t1", paused, expected = "PAUSED_AT_LIMIT"), command("t2", finished)))

        assertEquals("1", merged?.get("switches"))
        val older = Outcomes.merge(listOf(command("t1", "state=done end=PAUSED_AT_LIMIT steps=2", expected = "PAUSED_AT_LIMIT"), command("t2", finished)))
        assertNull(older?.get("switches"))
        val lost = SentCommand("t1", null).apply { this.lost = true }
        assertNull(Outcomes.merge(listOf(lost, command("t2", finished)))?.get("switches"))
        val both = Outcomes.merge(
            listOf(
                command("t1", "$paused switch=invalidCalls streak=none,tap switchAt=2", expected = "PAUSED_AT_LIMIT"),
                command("t2", finished.replace("switches=0", "switches=1 switch=noProgress streak=tap,wait,back switchAt=3")),
            ),
        )
        assertEquals("invalidCalls|noProgress", both?.get("switch"))
        assertEquals("none,tap|tap,wait,back", both?.get("streak"))
        assertEquals("2|3", both?.get("switchAt"))
    }

    // Plan 9A, Task 7: a run of several commands has the sums of its commands' memory counts, since each command's run had
    // its own working memory, only when every command answered all four.
    @Test
    fun aRunsMemoryCountsAreItsCommandsSumsOnlyWhenEveryCommandAnsweredThem() {
        val paused = "state=done end=PAUSED_AT_LIMIT steps=2 switches=1 compactions=1 factsShrunk=2 factsReread=1 reopenedShrunk=0 credits=0.20"
        val finished = "state=done end=FINISHED steps=1 switches=0 compactions=1 factsShrunk=1 factsReread=0 reopenedShrunk=2 credits=0.10"

        val merged = Outcomes.merge(listOf(command("t1", paused, expected = "PAUSED_AT_LIMIT"), command("t2", finished)))

        assertEquals(MemoryCounts(compactions = 2, factsShrunk = 3, factsReread = 1, reopenedShrunk = 2), MemoryCounts.of(merged))
        val older = Outcomes.merge(listOf(command("t1", "state=done end=PAUSED_AT_LIMIT steps=2 switches=1", expected = "PAUSED_AT_LIMIT"), command("t2", finished)))
        assertNull(MemoryCounts.of(older))
        assertNull(older?.get("compactions"))
    }

    // Spec 16.5: the detail line names each command's steps, as agent-task named them, and none for a command without them.
    @Test
    fun thePathNamesEachCommandsStepsInTheirOrder() {
        val typed = "state=done end=CANCELLED steps=2 path=open_app,type_text:neither+confirm"
        val finished = "state=done end=FINISHED steps=1 path=finish"

        assertEquals("open_app,type_text:neither+confirm", Outcomes.path(listOf(command("t1", typed))))
        assertEquals("open_app,type_text:neither+confirm|finish", Outcomes.path(listOf(command("t1", typed, expected = null), command("t2", finished))))
        assertEquals("finish|none", Outcomes.path(listOf(command("t1", finished), command("t2", null))))
        assertEquals("none", Outcomes.path(emptyList()))
    }
}
