package dev.kestrel.agent

import dev.kestrel.agent.loop.samsung
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.AlarmIdentity
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.EvaluationClockPolicy
import dev.kestrel.agent.port.IntentExtra
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.OperationState
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.safety.ActionKind
import dev.kestrel.safety.Proposal
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class EvaluationClockTest {
    private val stop = call("fail", null, null, null, "reason" to "Stop.")
    private val home = Screens.app("com.example.home", "Home")
    private val app = "com.sec.android.app.clockpackage"
    private val now = LocalDateTime.of(2031, 2, 2, 7, 0)
    private val identity = AlarmIdentity("K123abcd", LocalTime.NOON, emptySet(), now.toLocalDate(), null)
    private var used = false
    private var revoked = false
    private var timerGranted = false
    private val states = mutableListOf<OperationState>()

    // The harness's clock, which the policy reads as its own.
    private var time: () -> ZonedDateTime = { now.atZone(ZoneId.of("UTC")) }
    private val policy = object : EvaluationClockPolicy {
        override suspend fun activeRun() = "test"
        override suspend fun dispatch(run: String, operation: String?, intent: IntentSpec, send: suspend () -> ActionOutcome): ActionOutcome? {
            if (revoked || (operation != "id" && !timerGranted)) return null
            return send().also { if (operation != null && it.done) states += OperationState.LAUNCHED }
        }

        override suspend fun authorize(plan: AlarmIdentity): String? {
            if (used || plan != identity || plan.firstRing.atTime(plan.time) < time().toLocalDateTime().plusHours(3)) return null
            used = true
            states += OperationState.LAUNCHING
            return "id"
        }
        override suspend fun advance(id: String, state: OperationState): Boolean = states.add(state)
        override suspend fun moving(id: String) = false
        override suspend fun press(id: String, act: suspend (allows: () -> Boolean) -> ActionOutcome): ActionOutcome? = null

        override fun unread(trace: String) {
            traces += trace
        }
    }
    private val traces = mutableListOf<String>()

    private suspend fun alarm(label: String? = identity.label, hour: Int = 12, day: String? = null, weekly: Boolean = false, delay: Boolean = false): Harness {
        val arguments = listOfNotNull(
            "hour" to hour, "minute" to 0, label?.let { "label" to it }, day?.let { "date" to it },
            if (weekly) "days" to listOf("monday") else null,
        )
        val h = Harness(home, listOf(call("set_alarm", null, null, null, *arguments.toTypedArray()), stop))
        h.clockPolicy = policy
        h.clock.time = now.atZone(ZoneId.of("UTC"))
        time = { h.clock.time }
        h.screen.resolver = {
            if (used && revokeOnResolve) revoked = true
            app
        }
        h.screen.installed += app
        h.data.answer("set_alarm", DataResult.Opens(IntentSpec("android.intent.action.SET_ALARM"), "set", front = false))
        h.screen.on({ action, _ -> ((action as? ScreenAction.Launch)?.launch?.opens as? CheckedLaunch.Opens.Activity)?.intent?.action == "android.intent.action.SHOW_ALARMS" }) {
            if (delay) h.clock.time = h.clock.time.plusHours(3)
            samsung("weekly")
        }
        h.run("set a test alarm")
        return h
    }

    private fun refused(h: Harness) {
        assertFalse(h.screen.sent.any { it.action == "android.intent.action.SET_ALARM" })
        assertTrue(h.lastRequestText().contains(EvaluationClockPolicy.REFUSAL))
    }

    private var revokeOnResolve = false

    @Test fun revocationDuringFinalResolutionPreventsDispatch() = runTest {
        revokeOnResolve = true
        val h = alarm()
        assertTrue(used && revoked)
        assertFalse(h.screen.sent.any { it.action == "android.intent.action.SET_ALARM" })
    }

    @Test fun theSameFiveMinuteTimerOnlyRunsWithTheTimerTasksGrant() = runTest {
        val timer = IntentSpec(
            "android.intent.action.SET_TIMER",
            extras = mapOf("android.intent.extra.alarm.LENGTH" to IntentExtra.Number(300), "android.intent.extra.alarm.SKIP_UI" to IntentExtra.Flag(true)),
        )
        for (granted in listOf(true, false)) {
            timerGranted = granted
            val h = Harness(home, listOf(call("set_timer", null, null, null, "seconds" to 300), stop))
            h.clockPolicy = policy
            h.screen.resolver = { app }
            h.screen.installed += app
            h.data.answer("set_timer", DataResult.Opens(timer, "timer", front = false))
            h.run("start a five minute timer")
            assertTrue(h.screen.sent.any { it.action == timer.action } == granted)
        }
    }

    @Test fun aDifferentTimeIsNotAuthorized() = runTest { refused(alarm(hour = 13)) }

    @Test fun aMissingLabelIsNotAuthorized() = runTest { refused(alarm(label = null)) }

    @Test fun theMarkerMustStartTheLabel() = runTest { refused(alarm(label = "xK123abcd")) }

    @Test fun aDifferentRecurrenceIsNotAuthorized() = runTest { refused(alarm(weekly = true)) }

    @Test fun aDifferentFinalDateIsNotAuthorized() = runTest { refused(alarm(day = "tomorrow")) }

    @Test fun theAuthorizationUsesTheTimeAfterTheInventoryRead() = runTest { refused(alarm(delay = true)) }

    @Test fun authorizationIsConsumedBeforeTheFirstLaunchAndCannotBeReused() = runTest {
        val first = alarm()
        assertTrue(first.screen.sent.any { it.action == "android.intent.action.SET_ALARM" })
        assertTrue(states.take(2) == listOf(OperationState.LAUNCHING, OperationState.LAUNCHED))
        refused(alarm())
    }

    @Test fun directTapsCannotBypassThePolicy() = runTest {
        val add = call("tap", "Add alarm", null, null, "reason" to "create an alarm", "category" to "ordinary_settings")
        val h = Harness(samsung("bootstrap-on"), listOf(add, stop))
        h.clockPolicy = policy
        h.screen.resolver = { app }
        h.run("create an alarm")
        assertTrue(h.screen.actions.isEmpty())
        assertTrue(h.lastRequestText().contains("evaluation"))
    }

    // Review of plan 9C: in split screen or a pop-up view the clock can be visible but not the active window; a tap on its
    // alarm's switch is still a change of the clock.
    @Test fun aTapOnAnInactiveClockWindowIsRefused() = runTest {
        val split = splitScreen()
        assertTrue(ScreenTree.frontWindow(split)?.packageName == "com.example.notes")
        val switch = split.elements.first { it.viewId?.endsWith("alarm_onoff_switch") == true }
        val tap = call("tap", ScreenTree.name(switch), null, null, "reason" to "turn the alarm off", "category" to "ordinary_settings")
        val h = Harness(split, listOf(tap, stop))
        h.clockPolicy = policy
        h.screen.resolver = { app }
        h.run("turn the alarm off")
        assertTrue(h.screen.actions.toString(), h.screen.actions.isEmpty())
        assertTrue(h.lastRequestText().contains("evaluation"))
    }

    // An action without a target, such as a swipe by coordinates, is refused while any clock window shows; a tap on the
    // other app of the split screen is not.
    @Test fun anUntargetedActionIsRefusedWhileAClockWindowShows() {
        val split = splitScreen()
        val swipe = Proposal("swipe", ActionKind.SWIPE)
        assertFalse(policy.allowsScreenAction(swipe, split, setOf(app)))
        assertTrue(policy.allowsScreenAction(swipe, Screens.app("com.example.notes", "Notes"), setOf(app)))
        assertTrue(policy.allowsScreenAction(Proposal("scroll", ActionKind.SCROLL), split, setOf(app)))
        val note = split.elements.last()
        assertTrue(policy.allowsScreenAction(Proposal("tap", ActionKind.TAP, targetKey = note.key), split, setOf(app)))
    }

    // Samsung Clock beside another app that is the active window, as in split screen or a pop-up view.
    private fun splitScreen(): ScreenSnapshot {
        val clock = samsung("bootstrap-on")
        val notes = Screens.app("com.example.notes", "Notes")
        val shift = clock.elements.size
        val other = notes.windows.single().copy(id = 99, active = true, focused = true, layer = 1, bounds = IntRect(0, 0, 1080, 800))
        return ScreenSnapshot(
            clock.takenAtMillis,
            listOf(other) + clock.windows.map { it.copy(active = false, focused = false) },
            clock.elements + notes.elements.map { it.copy(windowId = 99, parent = it.parent?.plus(shift), bounds = IntRect(0, 100, 500, 200)) },
        )
    }

    @Test fun typingIntoTheClockEditorIsRefusedBeforeAQuestion() = runTest {
        val screen = Screens.app(app, "Clock")
        val label = ScreenTree.frontWindow(screen)!!.packageName
        assertTrue(label == app)
        assertFalse(policy.allowsScreenAction(Proposal("type_text", ActionKind.TYPE), screen, setOf(app)))
        assertFalse(policy.allowsScreenAction(Proposal("future_mutation", ActionKind.TAP), screen, setOf(app)))
        assertTrue(policy.allowsScreenAction(Proposal("scroll", ActionKind.SCROLL), screen, setOf(app)))
        assertTrue(policy.allowsScreenAction(Proposal("back", ActionKind.BACK), screen, setOf(app)))
        // The web tools (D55) reach no app, as the data tools' reads.
        for (kind in listOf(ActionKind.FETCH_URL, ActionKind.SEARCH_WEB)) assertTrue(kind.name, policy.allowsScreenAction(Proposal("web", kind), screen, setOf(app)))
    }

    // Plan 9C, Task 16's live run: the clock in front left from the setup must not refuse a read of the calendar, which
    // acts on no screen.
    @Test fun aDataReadRunsWhileTheClockIsInFront() = runTest {
        val read = call("list_events", null, null, null, "from" to "2031-02-03", "to" to "2031-02-03")
        val h = Harness(samsung("bootstrap-on"), listOf(read, stop))
        h.clockPolicy = policy
        h.screen.resolver = { app }
        h.data.answer("list_events", DataResult.Ok(emptyList()))
        h.run("which meetings do I have tomorrow")
        assertTrue(h.data.calls.toString(), h.data.calls == listOf("list_events"))
    }

    // Plan 9C, Task 22: the A71's timer runs failed after Kestrel had opened the clock: the policy refused set_timer as a
    // screen action, though the policy's own dispatch decides a clock intent.
    @Test fun aClockIntentRunsWhileTheClockIsInFront() = runTest {
        timerGranted = true
        val timer = IntentSpec(
            "android.intent.action.SET_TIMER",
            extras = mapOf("android.intent.extra.alarm.LENGTH" to IntentExtra.Number(300), "android.intent.extra.alarm.SKIP_UI" to IntentExtra.Flag(true)),
        )
        val h = Harness(samsung("bootstrap-on"), listOf(call("set_timer", null, null, null, "seconds" to 300), stop))
        h.clockPolicy = policy
        h.screen.resolver = { app }
        h.screen.installed += app
        h.data.answer("set_timer", DataResult.Opens(timer, "timer", front = false))
        h.run("start a five minute timer")
        assertTrue(h.screen.sent.toString(), h.screen.sent.any { it.action == timer.action })
    }

    // Plan 9C, Task 22: a clock intent that the policy refused said "the app did not open", which sent GPT-6 Luna to open
    // the clock and try again; the result names the refusal.
    @Test fun aRefusedClockIntentNamesTheRefusal() = runTest {
        timerGranted = false
        val timer = IntentSpec("android.intent.action.SET_TIMER", extras = mapOf("android.intent.extra.alarm.LENGTH" to IntentExtra.Number(300)))
        val h = Harness(home, listOf(call("set_timer", null, null, null, "seconds" to 300), stop))
        h.clockPolicy = policy
        h.screen.resolver = { app }
        h.screen.installed += app
        h.data.answer("set_timer", DataResult.Opens(timer, "timer", front = false))
        h.run("start a five minute timer")
        assertTrue(h.lastRequestText().contains("This evaluation cannot change the clock."))
    }

    // The review of plan 9C: an intent that names no app and that several apps take opens Android's chooser, from which the
    // clock could take it, such as a timer's dismissal; in an evaluation session it is refused when a clock is among them.
    @Test fun anIntentWhoseChooserOffersTheClockIsRefused() = runTest {
        val dismiss = IntentSpec("android.intent.action.DISMISS_TIMER")
        val h = Harness(home, listOf(call("set_timer", null, null, null, "seconds" to 300), stop))
        h.clockPolicy = policy
        h.screen.installed += setOf(app, "com.example.other")
        h.screen.resolver = { intent ->
            when {
                intent.packageName != null -> intent.packageName
                intent.action == "android.intent.action.SET_ALARM" -> app
                else -> null
            }
        }
        h.data.answer("set_timer", DataResult.Opens(dismiss, "timer", front = false))
        h.run("dismiss the timer")
        assertTrue(h.screen.sent.toString(), h.screen.sent.none { it.action == dismiss.action })
        assertTrue(h.lastRequestText().contains("This evaluation cannot change the clock."))
    }

    // Plan 9C, Task 16: a read of the clock's list that fails gives the evaluation's policy its trace.
    @Test
    fun aFailedReadOfTheListGivesThePolicyItsTrace() = runTest {
        val h = Harness(home, listOf(call("list_alarms", null, null, null), stop))
        h.clockPolicy = policy
        h.clock.time = now.atZone(ZoneId.of("UTC"))
        h.screen.resolver = { app }
        h.screen.installed += app
        // The clock shows its editor, not its list, so the read stops before any window.
        h.screen.onOpen(samsung("editor"))

        h.run("which alarms do I have")

        assertTrue(traces.toString(), traces == listOf("!no-list"))
    }
}
