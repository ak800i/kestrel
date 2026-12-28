package dev.kestrel.agent.memory

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Harness
import dev.kestrel.agent.Interruption
import dev.kestrel.agent.Screens
import dev.kestrel.agent.TaskCancellation
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.guidance.ReplayOutcome
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.loop.ScreenSteps
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.tools.ActionMapper
import dev.kestrel.agent.tools.Tools
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.SafetySettings
import dev.kestrel.screen.model.ScreenSignature
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How a routine's replay counts for the routine (spec 11.9 and 22.8.2; plan 8H, Task 4, "Changes to the design" 9): every
 * own-step failure site with its step, and every end that is not the routine's own.
 */
class RoutineUseTest {
    private val fail = call("fail", null, null, null, "reason" to "The agent took over.")
    private val chats = Screens.chats("Ana Petrović", "John Smith")
    private val anaChat = Screens.chat("Ana Petrović", "Hi")
    private val typedChat = Screens.chat("Ana Petrović", "Hi", typed = "I'm late")
    private val wait = RoutineStep(Tools.WAIT, arguments = buildJsonObject { put("seconds", 1); put("reason", "let the screen settle") })

    private fun key(screen: ScreenSnapshot, label: String) = screen.elements.first { it.label == label }.key

    private fun arguments(category: String = "reading") = buildJsonObject { put("target", 1); put("reason", "go on"); put("category", category) }

    private fun step(tool: String, on: ScreenSnapshot, label: String, arguments: JsonObject = arguments(), before: ScreenSnapshot? = null, after: ScreenSnapshot? = null) =
        RoutineStep(tool, key = key(on, label), label = label, before = before?.let(ScreenSignature::of), after = after?.let(ScreenSignature::of), arguments = arguments)

    // A routine without slots, with the phrasing [said] of its steps.
    private fun check(vararg steps: RoutineStep) = Routine("Check", listOf(said(steps.toList())), emptyList(), steps.toList())

    private fun said(steps: List<RoutineStep>): String = "now " + steps.filter { it.tool != Tools.WAIT }.joinToString(" and ") { step ->
        when (step.tool) {
            Tools.TAP -> "press ${step.label}"
            Tools.SWIPE -> "swipe left"
            Tools.SET_TIMER -> "start the 3 minute tea timer"
            Tools.OPEN_APP -> "open Viber"
            else -> "go on"
        }
    }

    // A routine that opens [contact]'s chat by its row, whose title after the tap must name the contact.
    private val openChat = Routine(
        "Open chat",
        listOf("open {contact} in testapp now", "testapp chat with {contact} now", "show {contact} in testapp now"),
        listOf(Slot("contact", SlotType.CONTACT)),
        listOf(RoutineStep(Tools.TAP, key = key(chats, "Ana Petrović"), label = "Ana Petrović", className = "android.view.ViewGroup", arguments = arguments(), labelSlot = "contact", titleSlot = "contact")),
    )

    private suspend fun replay(
        routine: Routine,
        first: ScreenSnapshot,
        request: String = said(routine.steps),
        replies: List<JsonObject> = listOf(fail),
        settings: AgentSettings = AgentSettings(safety = SafetySettings(testMode = false), datamarking = false),
        setup: Harness.() -> Unit = {},
    ): Harness {
        val harness = Harness(first, replies, settings = settings).apply {
            guidance.routines = listOf(FakeGuidance.pinned(routine))
            setup()
        }
        runCatching { harness.run(TaskRequest(Harness.ID, request, setOf("Ana Petrović", "John Smith"))) }
        assertEquals(FakeGuidance.pinned(routine).path, harness.guidance.uses.recorded.single().routine!!.path)
        return harness
    }

    private fun Harness.outcome(): ReplayOutcome = guidance.uses.recorded.single().routine!!.outcome

    // 11. Every own-step site of the replay counts against the routine at its step; the note that the agent reads names the
    // site.
    @Test
    fun everyOwnStepFailureCountsAgainstTheRoutineAtItsStep() = runTest {
        fun Harness.failedAt(step: Int, total: Int, what: String) {
            assertEquals(what, ReplayOutcome.FailedAtOwnStep(step), outcome())
            assertTrue(what, requestText(0).contains("failed at step $step of $total: $what"))
        }
        replay(check(wait, step(Tools.TAP, chats, "Ana Petrović", before = anaChat)), chats).failedAt(2, 2, "the screen before it was not the recorded one")
        replay(check(wait, step(Tools.TAP, chats, "Ana Petrović").copy(key = "gone")), chats).failedAt(2, 2, "its element was not on the screen")
        val noCategory = buildJsonObject { put("target", 1); put("reason", "go on") }
        replay(check(wait, step(Tools.TAP, chats, "Ana Petrović", noCategory)), chats).failedAt(2, 2, "its arguments did not fit the screen")
        val left = buildJsonObject { put("target", 1); put("direction", "left"); put("reason", "go on"); put("category", "reading") }
        replay(check(wait, step(Tools.SWIPE, chats, "Ana Petrović", left)), chats).failedAt(2, 2, "refused: ${ActionMapper.SWIPE_REFUSAL}")
        val timer = RoutineStep(Tools.SET_TIMER, arguments = buildJsonObject { put("seconds", 180); put("label", "tea") })
        replay(check(wait, timer), chats) { data.answer("set_timer", DataResult.Failed("no clock app")) }.failedAt(2, 2, "failed: no clock app")
        val send = step(Tools.TAP, typedChat, "Send", arguments("sending"))
        val changed = replay(check(wait, send), typedChat) {
            owner.confirms += ConfirmEnd.YES
            owner.onConfirm = { screen.current = Screens.chat("Marko Marković", "Hi", typed = "I'm late") }
        }
        changed.failedAt(2, 2, "check failed: ${ScreenSteps.CHANGED_AFTER}")
        replay(check(wait, step(Tools.TAP, chats, "Ana Petrović", after = anaChat)), chats) { screen.onTap("Ana Petrović", chats) }
            .failedAt(2, 2, "the screen after it was not the recorded one")
        val nothing = chats.copy(windows = emptyList(), elements = emptyList())
        replay(openChat, chats, "Open John in testapp now") { screen.onTap("John Smith", nothing) }.failedAt(1, 1, "no app was in front")
        replay(openChat, chats, "Open John in testapp now") { screen.onTap("John Smith", Screens.chat("Marko Marković", "Hi")) }
            .failedAt(1, 1, "the screen's title was not the one asked for")
    }

    // Spec 11.9 (review of 9e3ee6fb, important 3): a step that brought a screen whose recording kept none, as when Kestrel read
    // the window list between two screens, checks no screen after it. The next step then checks its recorded screen before
    // it, also a step that runs from any screen, and a replay whose last step went unchecked finishes the task but is no
    // successful use of the routine, because nothing checked where it ended.
    @Test
    fun aStepWithoutItsScreenAfterItIsCheckedByTheNextStepsScreenBeforeItAndNeverCountsAsChecked() = runTest {
        val unchecked = step(Tools.TAP, chats, "Ana Petrović", before = chats)
        val onChat = wait.copy(before = ScreenSignature.of(anaChat))

        val good = replay(check(unchecked, onChat), chats) { screen.onTap("Ana Petrović", anaChat) }
        assertEquals(ReplayOutcome.Replayed, good.outcome())

        val wrong = replay(check(unchecked, onChat), chats) { screen.onTap("Ana Petrović", chats) }
        assertEquals(ReplayOutcome.FailedAtOwnStep(2), wrong.outcome())
        assertTrue(wrong.requestText(0).contains("failed at step 2 of 2: the screen before it was not the recorded one"))

        val last = replay(check(wait, unchecked), chats) { screen.onTap("Ana Petrović", anaChat) }
        assertEquals(EndReason.FINISHED, last.reports.single().end)
        assertEquals(RunCourse.REPLAYED, last.guidance.uses.recorded.single().course)
        assertEquals(ReplayOutcome.NotCounted, last.outcome())

        // A later step that checks nothing, a wait without a screen before it, leaves the tap unchecked (recheck, important 2).
        val waitedAfter = replay(check(unchecked, wait), chats) { screen.onTap("Ana Petrović", anaChat) }
        assertEquals(EndReason.FINISHED, waitedAfter.reports.single().end)
        assertEquals(ReplayOutcome.NotCounted, waitedAfter.outcome())
    }

    // 12. Every other end of a replay counts nothing, and the agent's later finish leaves the routine's outcome as it was.
    @Test
    fun everyOtherEndOfAReplayCountsNothing() = runTest {
        val tapAna = step(Tools.TAP, chats, "Ana Petrović")
        val finish = call("finish", null, null, null, "summary" to "Opened.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Ana Petrović"))))
        val paused = replay(check(tapAna), chats, replies = listOf(finish)) { owner.gates += Gate.RESUMED }
        assertEquals("a pause", ReplayOutcome.NotCounted, paused.outcome())
        assertTrue(paused.requestText(0).contains("failed at step 1 of 1: the task was paused"))
        assertEquals("the agent's finish after it", RunCourse.VERIFIED, paused.guidance.uses.recorded.single().course)

        val viber = AgentSettings(safety = SafetySettings(testMode = false), agentFree = AgentFreeApps(added = setOf("com.viber.voip")), datamarking = false)
        val open = RoutineStep(Tools.OPEN_APP, arguments = buildJsonObject { put("name", "Viber"); put("reason", "open it") })
        val agentFree = replay(check(open), chats, settings = viber)
        assertEquals("a safety rule's refusal", ReplayOutcome.NotCounted, agentFree.outcome())
        assertTrue(agentFree.requestText(0).contains("failed at step 1 of 1: refused: "))

        val timer = RoutineStep(Tools.SET_TIMER, arguments = buildJsonObject { put("seconds", 180); put("label", "tea") })
        val refused = replay(check(timer), chats) { data.answer("set_timer", DataResult.NeedsPermission(listOf("android.permission.SET_ALARM"))) }
        assertEquals("a permission that Android refused", ReplayOutcome.NotCounted, refused.outcome())
        assertTrue(refused.requestText(0).contains("failed at step 1 of 1: permission refused"))

        val send = step(Tools.TAP, typedChat, "Send", arguments("sending"))
        val testMode = AgentSettings(safety = SafetySettings(testMode = true), datamarking = false)
        val blocked = replay(check(send), typedChat, settings = testMode)
        assertEquals(EndReason.TEST_MODE, blocked.reports.single().end)
        assertEquals("test mode's block", ReplayOutcome.NotCounted, blocked.outcome())

        val declined = replay(check(send), typedChat)
        assertEquals(EndReason.DECLINED, declined.reports.single().end)
        assertEquals("a declined confirmation", ReplayOutcome.NotCounted, declined.outcome())

        var snapshots = 0
        val touched = replay(check(tapAna), chats) {
            screen.onSnapshot = { if (++snapshots == 2) throw TaskCancellation(EndReason.INTERRUPTED, Interruption.TOUCH) }
        }
        assertEquals(EndReason.INTERRUPTED, touched.reports.single().end)
        assertEquals("a touch", ReplayOutcome.NotCounted, touched.outcome())
        assertTrue(touched.model.requests.isEmpty())
    }

    private val timer = RoutineStep(Tools.SET_TIMER, arguments = buildJsonObject { put("seconds", 180); put("label", "tea") })

    // Review of 1.4.0's Task 3: the round's settings bound a routine as they bound the model. With "Use data tools" off, a
    // routine with a data tool runs no step, is not counted as failing, and Kestrel says why the agent takes over.
    @Test
    fun aRoutineWithAToolThatTheOwnerTurnedOffRunsNoStepAndIsHandedOverWithAWord() = runTest {
        val screenOnly = AgentSettings(safety = SafetySettings(testMode = false), datamarking = false, dataTools = false)
        val tap = step(Tools.TAP, chats, "Ana Petrović", before = chats, after = chats)

        val off = replay(check(tap, timer), chats, settings = screenOnly)
        assertEquals(ReplayOutcome.NotCounted, off.outcome())
        assertTrue(off.data.calls.isEmpty() && off.screen.actions.isEmpty())
        assertTrue(off.requestText(0).contains("failed at step 2 of 2: the owner's settings turn its tool off, so none of its steps ran"))
        assertEquals(listOf("Your saved routine needs a tool that you turned off in Kestrel's settings, so I'll do it step by step."), off.owner.said)

        val on = replay(check(tap, timer), chats) { data.answer("set_timer", DataResult.Ok(emptyList())) }
        assertEquals(ReplayOutcome.Replayed, on.outcome())
        assertEquals(listOf("set_timer"), on.data.calls)
        val screenRoutine = replay(check(wait, tap), chats, settings = screenOnly)
        assertEquals("a routine of screen steps alone", 1, screenRoutine.screen.actions.size)
    }

    @Test
    fun aRoutineWithAWebToolRunsNothingWhileNetworkAccessIsRestricted() = runTest {
        val fetch = RoutineStep(Tools.WEB_FETCH, arguments = buildJsonObject { put("address", "https://kestrel.example/") })

        val replayed = replay(check(wait, fetch), chats) { data.answer("web_fetch", DataResult.Ok(emptyList())) }

        assertEquals(ReplayOutcome.NotCounted, replayed.outcome())
        assertTrue(replayed.data.calls.isEmpty())
    }
}
