package dev.kestrel.agent.testing

import dev.kestrel.agent.Harness
import dev.kestrel.agent.Screens
import dev.kestrel.agent.loop.Escalation
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.tools.Tools
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Plan 9A, Task 7, behaviour 10: the controller replays a device's recorded steps with this code on its side.
class ProgressReplayTest {
    // A loop's transcript, as the controller has a device's, replays to the verdicts of the loop's own Progress: the run
    // switched models right after the step at which the replay counts three steps without progress.
    @Test
    fun aReplayOfALoopsTranscriptGivesTheVerdictsOfTheLoopsOwnProgress() = runTest {
        fun tap(meeting: String) = call("tap", meeting, null, null, "reason" to "read it", "category" to "reading")
        val back = call("back", null, null, null, "reason" to "back to the day")
        val replies = listOf(tap("Meeting A"), back, tap("Meeting B"), back, tap("Meeting A"), back)
        val harness = Harness(Screens.day(), replies + call("fail", null, null, null, "reason" to "Stop.")).apply { Screens.meetings(screen) }
        harness.run("Read my two meetings")
        val input = harness.goal.events.filterIsInstance<TurnEvent.RunInput>().single()
        val observations = harness.goal.events.filterIsInstance<TurnEvent.ResultSent>().filter { it.body != null }
        assertEquals(listOf(1, 2, 1, 3, 1, 2, 1), listOf(input.appScreen) + observations.map { it.appScreen })
        val steps = observations.map { ReplayStep(it.tool, ReplayKind.ANOTHER_SCREEN, appScreen = it.appScreen) }

        val verdicts = ProgressReplay.replay(listOf(requireNotNull(input.appScreen)), steps)

        assertEquals(listOf(true, false, true, false, false, false), verdicts.map { it.newFingerprint })
        assertEquals(List(6) { true }, verdicts.map { it.progressToday })
        assertEquals(listOf(true, false, true, false, false, false), verdicts.map { it.progressNew })
        assertEquals(listOf(0, 1, 0, 1, 2, 3), verdicts.map { it.withoutProgressInARow })
        assertEquals(harness.model.roles.indexOf(ModelRole.VERSATILE), verdicts.indexOfFirst { it.withoutProgressInARow == Escalation.STUCK_STEPS } + 1)
    }

    // Today's rule took a change elsewhere for progress once per tool, target and screen, and the new rule never takes a
    // scroll's; both take a scroll that moved its target, and a data result that the tool has not given before.
    @Test
    fun aReplayGivesTodaysRuleAndTheNewOneSideBySide() {
        fun scroll(kind: ReplayKind, appScreen: Int) = ReplayStep(Tools.SCROLL, kind, appScreen, target = "items", screen = "Notes")
        val events = { text: String -> ReplayStep(Tools.LIST_EVENTS, ReplayKind.DATA, data = text) }

        val verdicts = ProgressReplay.replay(
            listOf(1),
            listOf(
                scroll(ReplayKind.CHANGED_ELSEWHERE, 2),
                scroll(ReplayKind.CHANGED_ELSEWHERE, 3),
                scroll(ReplayKind.TARGET_CHANGED, 4),
                events("Two events."),
                events("Two events."),
            ),
        )

        assertEquals(
            listOf(
                ReplayVerdict(newFingerprint = true, progressToday = true, progressNew = false, targetMoved = false, withoutProgressInARow = 1),
                ReplayVerdict(newFingerprint = true, progressToday = false, progressNew = false, targetMoved = false, withoutProgressInARow = 2),
                ReplayVerdict(newFingerprint = true, progressToday = true, progressNew = true, targetMoved = true, withoutProgressInARow = 0),
                ReplayVerdict(newFingerprint = false, progressToday = true, progressNew = true, targetMoved = false, withoutProgressInARow = 0),
                ReplayVerdict(newFingerprint = false, progressToday = false, progressNew = false, targetMoved = false, withoutProgressInARow = 1),
            ),
            verdicts,
        )
    }

    // The raw evidence holds the owner's data; what the replay prints holds booleans, counts and tool names only.
    @Test
    fun whatTheReplayPrintsHoldsNoTextOfTheSteps() {
        val secret = "Dentist with Ana Petrović"
        val step = ReplayStep(Tools.TAP, ReplayKind.ANOTHER_SCREEN, appScreen = 2, data = secret, target = secret, screen = secret)

        val verdicts = ProgressReplay.replay(listOf(1), listOf(step))

        assertEquals(1, verdicts.size)
        assertTrue(verdicts.single().toString(), Regex("ReplayVerdict\\((\\w+=(true|false|\\d+), )*\\w+=(true|false|\\d+)\\)").matches(verdicts.single().toString()))
        assertFalse(step.toString(), step.toString().contains("Ana") || step.toString().contains("Dentist"))
    }
}
