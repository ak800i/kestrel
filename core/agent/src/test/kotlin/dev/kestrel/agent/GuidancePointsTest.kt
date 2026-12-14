package dev.kestrel.agent

import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.SteerChannel
import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceBudgets
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.InstructionFile
import dev.kestrel.agent.guidance.TaskScope
import dev.kestrel.agent.loop.RunGuidance
import dev.kestrel.agent.loop.TaskRun
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.agent.testing.FakeApps
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.tools.Tools
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import dev.kestrel.screen.model.ScreenSignature
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The owner's instructions at the later points of a run (spec 22.5.3; D42; plan 8C). */
class GuidancePointsTest {
    private val fail = call("fail", null, null, null, "reason" to "I stop here.")
    private val telegram = FakeGuidance.file("telegram", Applies.Scoped(listOf(GuidanceScope.App("org.telegram.*"))), "Use Saved Messages.\n")
    private val ana = FakeGuidance.file("ana", Applies.Scoped(listOf(GuidanceScope.Contact("Ana Petrović"))), "Ana prefers Viber.\n")
    private val calendar = FakeGuidance.file("calendar", Applies.Scoped(listOf(GuidanceScope.Task(TaskScope.CALENDAR))), "Events go in the Work calendar.\n")
    private val sending = FakeGuidance.file("sending", Applies.Scoped(listOf(GuidanceScope.Task(TaskScope.SEND))), "Sign messages with K.\n")
    private val telegramChat = Screens.app("org.telegram.messenger", "Saved Messages", "Hello")

    private fun entered(vararg files: InstructionFile) = files.joinToString("\n\n") { GuidanceText.file(it.path, it.text) }

    private fun Harness.arrivals() = goal.events.filterIsInstance<TurnEvent.GuidanceArrived>()

    private fun Harness.results() = goal.events.filterIsInstance<TurnEvent.ResultSent>()

    // A file of about 560 tokens with its header: one fits a point of 800, two do not.
    private fun long(name: String, scope: GuidanceScope) = FakeGuidance.file(name, Applies.Scoped(listOf(scope)), "Keep it short. ".repeat(130))

    // Spec 22.5.3: an app reached by a tap gets its guidance in the result of that step, before the model's first choice
    // in it, and only once.
    @Test
    fun anAppReachedByATapGetsItsGuidanceInThatStepsResultOnlyOnce() = runTest {
        val tap = call("tap", "Ana Petrović", null, null, "reason" to "open the chat", "category" to "reading")
        val again = call("tap", "Hello", null, null, "reason" to "read it", "category" to "reading")
        val harness = Harness(Screens.chats(), listOf(tap, again, fail)).apply {
            guidance.files = listOf(telegram)
            screen.onTap("Ana Petrović", telegramChat)
        }

        harness.run("Read my chats")

        assertEquals(listOf(1 to listOf(telegram.reference)), harness.arrivals().map { it.afterStep to it.references })
        val second = harness.requestText(1)
        assertTrue(second.contains("Result (step 1):"))
        assertTrue(second.contains(entered(telegram)))
        assertEquals(1, Regex.escape(entered(telegram)).toRegex().findAll(harness.requestText(2)).count())
    }

    // Spec 22.5.3 (plan 8C) and D54: the guidance that arrived in a step's result never shrinks with the step, so the
    // model keeps it while the step is in the request. The budget is the floor's, which four long pages after step 1 pass,
    // so that a compaction shrinks step 1.
    @Test
    fun guidanceInAStepsResultStaysWhenTheStepShrinks() = runTest {
        val small = ScriptedModel.INFO.copy(
            lightweight = ScriptedModel.INFO.lightweight.copy(contextWindow = FLOOR_WINDOW),
            versatile = ScriptedModel.INFO.versatile.copy(contextWindow = FLOOR_WINDOW),
        )
        val open = call("tap", "Ana Petrović", null, null, "reason" to "open the chat", "category" to "reading")
        val labels = listOf("Hello", "Later", "Then", "Next", "Done")
        val reads = labels.dropLast(1).map { call("tap", it, null, null, "reason" to "read on", "category" to "reading") }
        val harness = Harness(Screens.chats(), listOf(open) + reads + fail, model = small).apply {
            guidance.files = listOf(telegram)
            screen.onTap("Ana Petrović", telegramChat)
            labels.zipWithNext { label, next -> screen.onTap(label, longPage(next)) }
        }

        harness.run("Read my chats")

        val sent = harness.goal.events.filterIsInstance<TurnEvent.RequestSent>()
        val shrunk = sent.first { 1 in it.shrunk }.request - 1
        val text = harness.requestText(shrunk)
        assertTrue(text.contains("Result (step 1):"))
        assertEquals(1, Regex.escape(entered(telegram)).toRegex().findAll(text).count())
    }

    // A Saved Messages page whose first message is [next], then [LONG_PAGE] long ones.
    private fun longPage(next: String) = Screens.app(
        "org.telegram.messenger",
        "Saved Messages",
        next,
        *(1..LONG_PAGE).map { "Message number $it, which is long enough to fill the page" }.toTypedArray(),
    )

    // Spec 22.5.3: a contact found by find_contact gets its guidance in that step's result.
    @Test
    fun aContactThatFindContactFirstNamesGetsItsGuidanceInThatResult() = runTest {
        val find = call("find_contact", null, null, null, "name" to "Ana")
        val harness = Harness(Screens.chats(), listOf(find, fail)).apply {
            guidance.files = listOf(ana)
            data.answer("find_contact", DataResult.Ok(listOf(DataLine("contact 1", listOf(DataField("name", "Ana Petrović"), DataField("phone", "+381 60 000 0000 (mobile)"))))))
        }

        harness.run("Find Ana's number")

        assertEquals(listOf(1), harness.arrivals().map { it.afterStep })
        assertTrue(harness.requestText(1).contains(entered(ana)))
    }

    // Spec 22.5.3: steering that names an app gets its guidance right after the steering message.
    @Test
    fun steeringThatNamesAnAppGetsItsGuidanceRightAfterTheSteeringMessage() = runTest {
        val harness = Harness(Screens.chats(), listOf(fail)).apply {
            guidance.files = listOf(telegram)
            goal.steering += Steer("and do it in Telegram", SteerChannel.TYPED)
        }

        harness.run("Read my chats")

        assertEquals(listOf(0 to listOf(telegram.reference)), harness.arrivals().map { it.afterStep to it.references })
        val first = harness.requestText(0)
        assertTrue(first.indexOf(entered(telegram)) > first.indexOf("and do it in Telegram"))
    }

    // Spec 22.6.2 (plan 8C): steering's message is never left out, so the guidance that came with it stays in the context,
    // also when it came before the first step.
    @Test
    fun guidanceThatCameWithSteeringStaysInTheContext() = runTest {
        val harness = Harness(Screens.chats(), listOf(call("skill", null, null, null, "name" to "telegram"), fail)).apply {
            guidance.files = listOf(telegram)
            goal.steering += Steer("and do it in Telegram", SteerChannel.TYPED)
        }

        harness.run("Read my chats")

        assertEquals(listOf(0), harness.arrivals().map { it.afterStep })
        assertEquals(CallStatus.FAILED, harness.results().first().status)
        assertEquals("Result (step 1): Already in the context.", harness.results().first().line)
    }

    // Spec 22.5.3: an app that is first in front after a pause gets its guidance with the new screen, in a message that
    // stays in the context.
    @Test
    fun anAppFirstInFrontAfterAPauseGetsItsGuidanceWithTheNewScreen() = runTest {
        val harness = Harness(Screens.chats(), listOf(call("say", null, null, null, "text" to "One moment."), call("skill", null, null, null, "name" to "telegram"), fail)).apply {
            guidance.files = listOf(telegram)
            owner.gates += listOf(Gate.GO, Gate.RESUMED)
            owner.onSay = { screen.current = telegramChat }
        }

        harness.run("Read my chats")

        assertEquals(listOf(1 to listOf(telegram.reference)), harness.arrivals().map { it.afterStep to it.references })
        val second = harness.requestText(1)
        assertTrue(second.indexOf(entered(telegram)) > second.indexOf(TaskRun.RESUMED))
        assertEquals("Result (step 2): Already in the context.", harness.results().single { it.tool == "skill" }.line)
    }

    // Spec 22.5.3: the first call of a tool kind whose guidance the run has not shown does not run; its result is the
    // guidance, and the model calls again with it in view; the call is neither progress nor a step without progress.
    @Test
    fun theFirstCallOfAToolKindWithGuidanceIsNotRunAndItsResultIsTheGuidance() = runTest {
        val list = call("list_events", null, null, null, "from" to "2026-12-01", "to" to "2026-12-02")
        val harness = Harness(Screens.chats(), listOf(list, fail)).apply {
            guidance.files = listOf(calendar)
            data.answer("list_events", DataResult.Ok(emptyList(), note = "No events"))
        }

        harness.run("What's on my calendar tomorrow?")

        assertEquals(listOf("list_events"), harness.data.calls)
        val results = harness.results()
        assertEquals(listOf(CallStatus.NOT_RUN, CallStatus.DONE), results.take(2).map { it.status })
        assertTrue(results.first().line!!.startsWith("Result (step 1): Not run yet: first read the owner's instructions for calendar.\n" + entered(calendar)))
        assertEquals(listOf(1), harness.arrivals().map { it.afterStep })
        assertTrue(harness.requestText(1).contains(entered(calendar)))
    }

    // "Changes to the design": a tap that sends is a kind too, so that the owner's instructions for sending come first.
    @Test
    fun theGateAlsoComesBeforeATapThatSends() = runTest {
        val send = call("tap", "Send", null, null, "reason" to "send it", "category" to "sending")
        val harness = Harness(Screens.chat("Ana Petrović", "Hi", typed = "On my way"), listOf(send, fail)).apply { guidance.files = listOf(sending) }

        harness.run("Read my chats")

        assertEquals(1, harness.owner.confirmations.size)
        assertEquals(CallStatus.NOT_RUN, harness.results().first().status)
        assertTrue(harness.requestText(1).contains(entered(sending)))
    }

    // Spec 22.5.3: the gate reads the category that the safety check rates, not the one that the model declares, so a tap
    // on Send declared as reading is held until the owner's instructions for sending were shown, before its question; the
    // held reply keeps its note in the path, as every reply does.
    @Test
    fun theGateHoldsATapThatTheSafetyCheckRatesAsSendingWhateverTheModelDeclared() = runTest {
        val send = call("tap", "Send", null, null, "reason" to "read it", "category" to "reading")
        val harness = Harness(Screens.chat("Ana Petrović", "Hi", typed = "On my way"), listOf(send, fail)).apply { guidance.files = listOf(sending) }

        val report = harness.run("Read my chats")

        val held = harness.results().first()
        assertEquals(CallStatus.NOT_RUN, held.status)
        assertEquals("Result (step 1): " + GuidanceText.notYet(TaskScope.SEND) + "\n" + entered(sending), held.line)
        assertTrue(harness.screen.actions.isEmpty())
        assertEquals(1, harness.owner.confirmations.size)
        assertTrue(harness.requestText(1).contains(entered(sending)))
        assertEquals(report.steps, report.path.size)
        assertEquals(EndReason.DECLINED, report.end)
    }

    // The gate holds only the model's calls: a routine's replay is the owner's recorded steps, which no model chose, so a
    // step of it that sends is not held, and the run's guidance for sending is not used up by it.
    @Test
    fun aRoutinesReplayIsNotHeldByTheGate() = runTest {
        val chat = Screens.chat("Ana Petrović", "Hi", typed = "On my way")
        val button = chat.elements.first { it.label == "Send" }
        val routine = Routine(
            name = "Send the draft",
            phrasings = listOf("send the draft", "send my draft", "send the draft now"),
            slots = emptyList(),
            steps = listOf(
                RoutineStep(
                    Tools.TAP, key = button.key, label = button.label, className = button.className, category = "sending",
                    before = ScreenSignature.of(chat),
                    arguments = buildJsonObject { put("target", 1); put("reason", "send it"); put("category", "sending") },
                ),
            ),
        )
        val harness = Harness(chat, listOf(fail)).apply {
            guidance.files = listOf(sending)
            guidance.routines += FakeGuidance.pinned(routine)
            owner.confirms += ConfirmEnd.YES
        }

        val report = harness.run("Send the draft")

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(1, harness.screen.actions.size)
        assertEquals(1, harness.owner.confirmations.size)
        assertFalse(harness.results().any { it.status == CallStatus.NOT_RUN })
        assertTrue(harness.arrivals().isEmpty())
    }

    // Spec 22.5.1: a point holds 800 tokens and a run 3,000; what does not fit is left out whole and named.
    @Test
    fun guidanceAtPointsKeepsThePointsAndTheRunsBudgets() {
        val first = long("first", GuidanceScope.App("a.one"))
        val second = long("second", GuidanceScope.App("a.one"))
        val third = long("third", GuidanceScope.App("a.two"))
        val guidance = RunGuidance(listOf(first, second, third), emptyList(), GuidanceBudgets.DEFAULT.copy(run = 1_100), Redactor(Vault()), emptyList<LauncherApp>(), null)

        val one = guidance.afterStep("a.one", null)!!
        val two = guidance.afterStep("a.two", null)!!

        assertEquals(entered(first) + "\n" + GuidanceText.leftOut(listOf("second")), one.text.text)
        assertEquals(listOf(first.reference), one.references)
        assertEquals(GuidanceText.leftOut(listOf("third")), two.text.text)
        assertEquals(emptyList<Any>(), two.references)
        assertNull(guidance.afterStep("a.one", null))
    }

    // Spec 22.5.3: each point adds only what is new: an app whose guidance the run's start had gets nothing when it comes
    // in front, not even the line of a file that the start left out; another app gets its own.
    @Test
    fun anAppThatTheStartHadGetsNothingAgainWhenItComesInFront() {
        val first = long("first", GuidanceScope.App("org.telegram.messenger"))
        val second = long("second", GuidanceScope.App("org.telegram.messenger"))
        val viber = long("viber", GuidanceScope.App("com.viber.voip"))
        val guidance = RunGuidance(listOf(first, second, viber), emptyList(), GuidanceBudgets.DEFAULT.copy(scoped = 800), Redactor(Vault()), FakeApps.DEFAULT, null)

        val start = guidance.atStart("Send it on Telegram", null, emptySet())!!

        assertEquals(listOf(first.reference), start.references)
        assertNull(guidance.afterStep("org.telegram.messenger", null))
        assertEquals(listOf(viber.reference), guidance.afterStep("com.viber.voip", null)!!.references)
    }

    // Spec 22.5.3: a kind that the allowance held at the start, or that steering added, has had its guidance: its first
    // call is not held, and steering that names it again adds nothing; a kind that steering adds gets its own.
    @Test
    fun aKindThatTheRunHasHadIsNeitherGatedNorAddedAgain() {
        val first = long("first", GuidanceScope.Task(TaskScope.SEND))
        val second = long("second", GuidanceScope.Task(TaskScope.SEND))
        val events = long("events", GuidanceScope.Task(TaskScope.CALENDAR))
        val guidance = RunGuidance(listOf(first, second, events), emptyList(), GuidanceBudgets.DEFAULT.copy(scoped = 800), Redactor(Vault()), emptyList<LauncherApp>(), null)

        val start = guidance.atStart("Read my chats", null, setOf(TaskScope.SEND))!!

        assertEquals(listOf(first.reference), start.references)
        assertNull(guidance.beforeCall(TaskScope.SEND))
        assertNull(guidance.steered("and send it", setOf(TaskScope.SEND)))
        assertEquals(listOf(events.reference), guidance.steered("and check the events", setOf(TaskScope.SEND, TaskScope.CALENDAR))!!.references)
        assertNull(guidance.beforeCall(TaskScope.CALENDAR))
    }

    // Spec 22.6.2 (review minor 2): a file that arrived at a later point is in the context only while a step that holds it
    // is in the request, so that skill loads it again once a compaction left that step out.
    @Test
    fun anArrivalIsInTheContextOnlyWhileItsStepIsInTheRequest() {
        val file = FakeGuidance.file("first", Applies.Scoped(listOf(GuidanceScope.App("a.one"))), "Keep it short.")
        val guidance = RunGuidance(listOf(file), emptyList(), GuidanceBudgets.DEFAULT, Redactor(Vault()), emptyList<LauncherApp>(), null)

        guidance.arrived(guidance.afterStep("a.one", null)!!, step = 3)

        assertTrue(guidance.inContext(RunGuidance.Named.Instructions(file)) { it == 3 })
        assertFalse(guidance.inContext(RunGuidance.Named.Instructions(file)) { false })
    }

    private companion object {
        // A window whose quarter is below the floor (the fixed part, two full observations and the reply), so that the
        // budget is the floor's.
        const val FLOOR_WINDOW = 32_000
        const val LONG_PAGE = 120
    }
}
