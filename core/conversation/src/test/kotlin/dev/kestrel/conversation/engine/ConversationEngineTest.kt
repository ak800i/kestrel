package dev.kestrel.conversation.engine

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Interruption
import dev.kestrel.agent.OwnerLines
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.UseRecordings
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.ChecklistItem
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.goal.HistoryQuery
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemoryRefusal
import dev.kestrel.agent.guidance.MemorySource
import dev.kestrel.agent.guidance.MemoryTexts
import dev.kestrel.agent.guidance.PinnedSkill
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.SkillDrafts
import dev.kestrel.agent.port.AccessKind
import dev.kestrel.agent.port.Arrival
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.HandOverEnd
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.PermissionEnd
import dev.kestrel.agent.testing.FakeLog
import dev.kestrel.agent.testing.FakeWatch
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.channel.ChannelOutput
import dev.kestrel.conversation.channel.DialogueEvent
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.context.SteeringMessage
import dev.kestrel.conversation.goal.GoalRunner
import dev.kestrel.conversation.goal.RoundGuidance
import dev.kestrel.conversation.goal.RoundSetup
import dev.kestrel.conversation.goal.ScreenTurn
import dev.kestrel.conversation.local.LocalRequests
import dev.kestrel.conversation.local.RequestUpdates
import dev.kestrel.conversation.machine.ConversationEvent
import dev.kestrel.conversation.machine.ConversationState
import dev.kestrel.conversation.machine.GoalRules
import dev.kestrel.conversation.machine.HoldReason
import dev.kestrel.conversation.machine.MachineStep
import dev.kestrel.conversation.machine.QuietClock
import dev.kestrel.conversation.machine.Timer
import dev.kestrel.conversation.model.ChannelAnswer
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.ConversationSettings
import dev.kestrel.conversation.model.ConversationSnapshot
import dev.kestrel.conversation.model.GoalHold
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.GoalState
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.model.OwnerInput
import dev.kestrel.conversation.model.PendingSteer
import dev.kestrel.conversation.model.PhoneSignal
import dev.kestrel.conversation.model.ProcessEnd
import dev.kestrel.conversation.model.RecordLine
import dev.kestrel.conversation.model.TaskOutcome
import dev.kestrel.conversation.store.ArchivedConversationStore
import dev.kestrel.conversation.store.ConversationStore
import dev.kestrel.conversation.store.HistorySearch
import dev.kestrel.conversation.testing.FakeChannel
import dev.kestrel.conversation.testing.FakeGoalEnvironment
import dev.kestrel.conversation.testing.FakeScreenTurn
import dev.kestrel.conversation.testing.ManualConversationClock
import dev.kestrel.conversation.testing.MemoryArchive
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.KestrelLineKind
import dev.kestrel.conversation.transcript.PendingEvent
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.conversation.transcript.TranscriptQueue
import dev.kestrel.conversation.transcript.TranscriptStore
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.Category
import dev.kestrel.safety.HandOverKind
import dev.kestrel.screen.model.WindowKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/** Whole conversations on the JVM (design 15.1 of sub-project 7), with the scripted model, fake channels and the in-memory archive. */
class ConversationEngineTest {
    private val voice = FakeChannel(InputChannel.VOICE)
    private val text = FakeChannel(InputChannel.TEXT)
    private val archive = MemoryArchive()
    private val scope = TestScope()
    private val store = ArchivedConversationStore(archive, scope.backgroundScope) {}
    private val transcript = TranscriptStore(archive.transcript)
    private val settings = MutableStateFlow(ConversationSettings())
    private val testMode = MutableStateFlow(false)
    private val kestrelOn = MutableStateFlow(true)
    private val clock = ManualConversationClock({ scope.testScheduler.currentTime })
    private val failures = mutableListOf<Throwable>()
    private var inputs = 0L

    private val sms = DataResult.Ok(listOf(DataLine("sms 1", listOf(DataField("from", "Mila"), DataField("body", "Ambar at 8")))))
    private val listSms = ScriptedModel.call("list_sms", null, null, null, "limit" to 1)
    private val fail = ScriptedModel.call("fail", null, null, null, "reason" to "Stop.")

    private fun finish(step: Int) = ScriptedModel.call("finish", null, null, null, "summary" to "Mila wrote: Ambar at 8.", "evidence" to listOf(mapOf("step" to step)))

    private fun say(words: String) = ScriptedModel.call("say", null, null, null, "text" to words)

    private fun environment(vararg replies: JsonObject) = FakeGoalEnvironment(replies.toList()).apply { data.answer("list_sms", sms) }

    private fun TestScope.engine(
        environment: FakeGoalEnvironment,
        store: ConversationStore = this@ConversationEngineTest.store,
        onStep: (ConversationEvent, ConversationState, MachineStep) -> Unit = { _, _, _ -> },
        report: (String, Throwable) -> Unit = { _, error -> throw error },
        screen: ScreenTurn = FakeScreenTurn { false },
        timers: TimerSource = TimerSource.REAL,
        alarm: WakeAlarm = WakeAlarm.NONE,
        engineScope: CoroutineScope = backgroundScope,
        mayTalk: () -> Boolean = { true },
    ): ConversationEngine {
        val search = HistorySearch(store, { settings.value.keptDays }, clock)
        val goals = GoalRunner(environment, screen, search, clock, { _, error -> throw error }, SkillDrafts(backgroundScope, { FakeLog() }, {}) { _, error -> throw error }, UseRecordings(Dispatchers.Unconfined))
        val updates = object : RequestUpdates {
            override suspend fun check(): String = "Up to date."

            override suspend fun update(agrees: suspend (String) -> Boolean): String = "Up to date."
        }
        val local = LocalRequests({ environment.guidance.writes }, store, search, goals::saveRoutine, clock, updates) { _, error -> throw error }
        val engine = ConversationEngine(
            engineScope, store, transcript, goals, local, mapOf(InputChannel.VOICE to voice, InputChannel.TEXT to text), { PermissionEnd.GRANTED },
            settings, testMode, kestrelOn, clock, report, onStep = onStep, timers = timers, alarm = alarm, mayTalk = mayTalk,
        )
        // The phone is unlocked with no call, as plan 7D's PhoneSignals says when it starts. The engine handles the signal
        // right after restore(), so the owner is there: a restored goal asks "Continue the task?" and final replies are given.
        engine.signal(PhoneSignal.UNLOCKED)
        return engine
    }

    private fun input(channel: InputChannel, intent: InputIntent) = OwnerInput(++inputs, channel, intent, 0)

    private fun typed(words: String) = input(InputChannel.TEXT, InputIntent.Command(words))

    private fun spoken(words: String) = input(InputChannel.VOICE, InputIntent.Command(words))

    private fun ChatRequest.text(): String = (
        listOf(context.orEmpty()) + messages.mapNotNull { message ->
            when (message) {
                is ChatMessage.ToolResult -> message.text
                is ChatMessage.User -> message.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
                is ChatMessage.Assistant -> null
            }
        }
        ).joinToString("\n")

    @Test
    fun aTypedCommandRunsAGoalAndItsReplyEndsTheCommand() = scope.runTest {
        val engine = engine(environment(listSms, finish(1)))
        assertEquals(RestoreResult.NOTHING, engine.restore())

        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        val view = engine.view.value
        val record = view.records.single()
        assertEquals("Read my latest SMS", record.request)
        assertEquals(EndReason.FINISHED, record.end)
        assertEquals(1, record.data.size)
        val outcome = engine.outcome(1)!!
        val reply = FakeGoalEnvironment.sentenceOf(outcome.report)
        assertEquals(ChannelOutput.Report(1, reply, TaskOutcome.DONE), text.shown.last())
        // Spec 8.4: the phone talks back to a typed request too, unless the owner turned that off.
        assertEquals(listOf(ChannelOutput.Said(reply, typedCopy = true)), voice.shown)
        assertNull(view.goal)
        assertTrue(view.quiet is QuietClock.Running)
    }

    private fun waitFor(seconds: Int) = ScriptedModel.call("wait_for_time", null, null, null, "seconds" to seconds)

    // The phone's clocks go on by [millis] for the run and for the conversation.
    private fun TestScope.pass(environment: FakeGoalEnvironment, millis: Long, asleep: Boolean = false) {
        environment.clock.elapsed += millis
        environment.clock.time = environment.clock.time.plusNanos(millis * 1_000_000)
        if (asleep) clock.sleep(millis) else advanceTimeBy(millis)
        runCurrent()
    }

    // Main spec 11.7: the model asks once, and until the time comes the owner has his phone: his touch interrupts nothing and
    // the round holds no screen turn, so that his instant commands work.
    @Test
    fun aGoalWaitsForATimeWithoutTheModelWhileTheOwnerUsesHisPhone() = scope.runTest {
        val environment = environment(waitFor(300), fail)
        val turn = FakeScreenTurn { false }
        val engine = engine(environment, screen = turn)
        engine.restore()
        engine.submit(typed("Wait 5 minutes and check again"))
        runCurrent()

        assertEquals(GoalPhase.WAITING to "Waiting until 10:25", engine.view.value.goal to engine.view.value.waiting)
        assertFalse(turn.holds)
        environment.touches.emit(Unit)
        pass(environment, 299_999)
        assertEquals(GoalPhase.WAITING, engine.view.value.goal)
        assertEquals(1, environment.model.requests.size)

        pass(environment, 1)
        assertNull(engine.view.value.goal)
        assertNull(engine.view.value.waiting)
        assertEquals(2, environment.model.requests.size)
        // Its record holds the wait as one line, which the transcript shows at its place.
        assertEquals(listOf(LineKind.NOTE to "Waited until 10:25"), engine.view.value.records.single().lines.map { it.kind to it.text })
    }

    @Test
    fun hisWordsDuringAWaitReachTheRunAtOnce() = scope.runTest {
        val environment = environment(waitFor(300), fail)
        val engine = engine(environment)
        engine.restore()
        engine.submit(typed("Wait 5 minutes and check again"))
        runCurrent()

        engine.submit(spoken("Never mind the wait"))
        runCurrent()

        assertTrue(ConversationTexts.GOT_IT in voice.texts())
        val request = environment.model.requests.last().text()
        assertTrue(request, "the owner spoke during the wait, which had 300 seconds left" in request && "Never mind the wait" in request)
    }

    // A coroutine's delay stands still while the phone sleeps, so an alarm wakes Kestrel for the time that he named; the phone
    // is locked then, so the task goes on with the unlock, by itself, and says how late it is.
    @Test
    fun aSleepingPhoneIsWokenForTheWaitsEndAndTheTaskGoesOnAfterTheUnlock() = scope.runTest {
        val alarms = mutableListOf<Pair<Long, () -> Unit>>()
        var takenBack = 0
        val environment = environment(waitFor(300), fail)
        val engine = engine(
            environment,
            alarm = { at, wake ->
                alarms += at to wake
                { takenBack++ }
            },
        )
        engine.restore()
        engine.submit(spoken("Wait 5 minutes and check again"))
        runCurrent()
        assertEquals(listOf(clock.sinceBootMillis() + 300_000), alarms.map { it.first })
        engine.signal(PhoneSignal.LOCKED)
        runCurrent()
        val before = voice.shown.size

        pass(environment, 300_000, asleep = true)
        assertEquals("nothing woke Kestrel yet", before, voice.shown.size)
        alarms.single().second()
        runCurrent()
        assertEquals(ChannelOutput.WhileLocked(outcome = null), voice.shown.last())
        assertEquals(1, takenBack)

        pass(environment, 120_000, asleep = true)
        engine.signal(PhoneSignal.UNLOCKED)
        runCurrent()
        assertTrue(voice.texts().toString(), "It's 10:27, 2 minutes late. I'm going on." in voice.texts())
        assertEquals(2, environment.model.requests.size)
    }

    @Test
    fun stopDuringAWaitEndsTheTaskAtOnceAndTakesItsAlarmBack() = scope.runTest {
        var pending = 0
        val environment = environment(waitFor(300))
        val engine = engine(
            environment,
            alarm = { _, _ ->
                pending++
                { pending-- }
            },
        )
        engine.restore()
        engine.submit(typed("Wait 5 minutes and check again"))
        runCurrent()
        assertEquals(1, pending)

        engine.submit(input(InputChannel.TEXT, InputIntent.Stop))
        runCurrent()

        assertNull(engine.view.value.goal)
        assertEquals(EndReason.CANCELLED, engine.view.value.records.single().end)
        assertEquals("the phone sleeps on", 0, pending)
        pass(environment, 300_000)
        assertEquals(1, environment.model.requests.size)
    }

    // Main spec 11.7: the process ended during the wait; after "continue" the run knows when the wait was to end.
    @Test
    fun aRestartDuringAWaitKeepsItsEnd() = scope.runTest {
        val engine = engine(environment(waitFor(300)))
        engine.restore()
        engine.submit(typed("Wait 5 minutes and check again"))
        runCurrent()

        val next = environment(fail).apply { clock.time = clock.time.plusMinutes(3) }
        val restarted = engine(next, ArchivedConversationStore(archive, backgroundScope) {})
        assertEquals(RestoreResult.GOAL_HELD, restarted.restore())
        restarted.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()

        val request = next.model.requests.single().text()
        assertTrue(request, "The goal was waiting until 10:25, which is 120 seconds away; wait for the rest first." in request)
    }

    private val watchPage = ScriptedModel.call("wait_for_screen", null, null, null, "condition" to "appears", "text" to "Ready")

    @Test
    fun aScreenWatchKeepsItsTurnUntilATouchInterruptsItWithoutCountingTheWaitAsWork() = scope.runTest {
        val environment = environment(watchPage)
        val turn = FakeScreenTurn()
        val engine = engine(environment, screen = turn)
        engine.restore()
        engine.submit(typed("Wait until the page is ready"))
        runCurrent()
        pass(environment, 30_000)

        assertTrue(environment.screen.watching)
        assertTrue("an instant command must not take the watcher's turn", turn.holds)
        environment.touches.emit(Unit)
        runCurrent()
        assertFalse(turn.holds)
        assertFalse(environment.screen.watching)
        assertEquals(GoalHold.TOUCH, engine.view.value.hold)
        assertEquals(0L, engine.outcome(1)!!.report.workMillis)
    }

    @Test
    fun steeringDuringAScreenWaitLeavesThePhoneWithTheOwnerWhileTheModelAnswers() = scope.runTest {
        val environment = environment(watchPage, listSms, finish(2))
        val reply = CompletableDeferred<Unit>()
        environment.beforeCall = { if (it == 2) reply.await() }
        val engine = engine(environment)
        engine.restore()
        engine.submit(spoken("Wait until the page is ready"))
        runCurrent()
        assertTrue(environment.screen.watching)
        engine.submit(spoken("Just read my latest SMS instead"))
        runCurrent()
        assertFalse(environment.screen.watching)
        environment.touches.emit(Unit)
        runCurrent()
        assertEquals(GoalPhase.ACTING, engine.view.value.goal)
        reply.complete(Unit)
        runCurrent()
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
    }

    @Test
    fun anInterruptedScreenWatchPreventsRecordingTheRestAsARoutine() = scope.runTest {
        val environment = offering(watchPage)
        val engine = engine(environment)
        engine.restore()
        engine.submit(typed("Wait until ready, then open it"))
        runCurrent()
        assertTrue(environment.screen.watching)
        engine.touched()
        runCurrent()
        engine.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()
        val report = engine.outcome(engine.view.value.command)!!.report
        assertEquals(EndReason.FINISHED, report.end)
        assertNull("the tap depended on the interrupted screen wait", report.recording)
        assertTrue(environment.guidance.learning.offered.isEmpty())
    }

    @Test
    fun aRestartDuringAScreenWatchPreventsASkillOfferFromTheRestOfTheGoal() = scope.runTest {
        val first = engine(environment(watchPage))
        first.restore()
        first.submit(typed("Wait until ready, then open it"))
        runCurrent()
        assertEquals(GoalPhase.WAITING, first.view.value.goal)
        val next = offering()
        val restored = engine(next, ArchivedConversationStore(archive, backgroundScope) {})
        assertEquals(RestoreResult.GOAL_HELD, restored.restore())
        restored.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()
        assertEquals(EndReason.FINISHED, restored.view.value.records.single().end)
        assertTrue("a later round must not offer the tap as a skill", next.guidance.learning.offered.isEmpty())
        assertNull(restored.outcome(restored.view.value.command)!!.report.recording)
    }

    private val waitForMila = ScriptedModel.call("wait_for_notification", null, null, null, "from" to "Mila")
    private val milaWrote = DataLine("notification", listOf(DataField("title", "Mila"), DataField("message", "Mila: Ambar at 8")))

    // Main spec 11.7: "when Mila writes, tell me". The message ends the wait, and he may touch his phone while Kestrel tells him.
    @Test
    fun aMessageEndsTheWaitAndHisTouchesDoNotInterruptWhatKestrelTellsHim() = scope.runTest {
        val watch = FakeWatch()
        val environment = environment(waitForMila, finish(1)).apply { data.answer("wait_for_notification", DataResult.Watches(watch)) }
        environment.afterCall = { if (it == 2) environment.touches.tryEmit(Unit) }
        val engine = engine(environment)
        engine.restore()
        engine.submit(spoken("When Mila writes, tell me"))
        runCurrent()
        assertEquals(GoalPhase.WAITING to "Waiting for a message from Mila, until 11:20 at most", engine.view.value.goal to engine.view.value.waiting)
        pass(environment, 60_000)
        assertEquals(1, environment.model.requests.size)

        watch.come.complete(Arrival(milaWrote, environment.clock.elapsed))
        runCurrent()

        val record = engine.view.value.records.single()
        assertEquals(EndReason.FINISHED, record.end)
        assertEquals(LineKind.NOTE to "Waited for a message from Mila", record.lines.first().let { it.kind to it.text })
        assertTrue(watch.closed)
    }

    @Test
    fun aMessageOnALockedPhoneIsToldAfterTheUnlock() = scope.runTest {
        val watch = FakeWatch()
        val environment = environment(waitForMila, finish(1)).apply { data.answer("wait_for_notification", DataResult.Watches(watch)) }
        val engine = engine(environment)
        engine.restore()
        engine.submit(spoken("When Mila writes, tell me"))
        runCurrent()
        engine.signal(PhoneSignal.LOCKED)
        runCurrent()

        watch.come.complete(Arrival(milaWrote, environment.clock.elapsed))
        runCurrent()
        assertEquals(ChannelOutput.WhileLocked(outcome = null), voice.shown.last())
        assertEquals("the model is not asked on a locked phone", 1, environment.model.requests.size)

        engine.signal(PhoneSignal.UNLOCKED)
        runCurrent()
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
    }

    @Test
    fun aRestartDuringAWaitForAMessageTellsTheRunToLookForIt() = scope.runTest {
        val engine = engine(environment(waitForMila).apply { data.answer("wait_for_notification", DataResult.Watches(FakeWatch())) })
        engine.restore()
        engine.submit(typed("When Mila writes, tell me"))
        runCurrent()

        val next = environment(fail)
        val restarted = engine(next, ArchivedConversationStore(archive, backgroundScope) {})
        assertEquals(RestoreResult.GOAL_HELD, restarted.restore())
        restarted.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()

        assertTrue("look with list_notifications first" in next.model.requests.single().text())
    }

    private val his = ScreenBuilder.screen("com.example.game", "Game") { text("Level 3", 300) }
    private val hisTyping = his.copy(windows = his.windows + his.windows.first().copy(id = 77, kind = WindowKind.INPUT_METHOD, packageName = "com.example.keyboard", active = false, focused = false))

    // He is typing as [environment]'s wait ends, a call comes in, and then the keyboard goes.
    private fun TestScope.callWhileHeFinishesTyping(environment: FakeGoalEnvironment, engine: ConversationEngine) {
        advanceTimeBy(5_000)
        runCurrent()
        engine.signal(PhoneSignal.RINGING)
        runCurrent()
        environment.screen.current = his
        advanceTimeBy(20_000)
        runCurrent()
        assertTrue("nothing covers the call", environment.screen.launched.isEmpty() && environment.screen.actions.isEmpty())
        assertFalse(voice.texts().toString(), voice.texts().any { "going on" in it })

        engine.signal(PhoneSignal.CALL_IDLE)
        runCurrent()
        engine.submit(input(InputChannel.VOICE, InputIntent.Continue))
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals("after the call it goes on", 1, environment.screen.launched.size)
    }

    // Main spec 11.7: the minute that he has to finish typing is long enough for a call, which no app of the task's may cover.
    @Test
    fun aCallWhileHeFinishesTypingIsNotCoveredByTheTimedTasksApp() = scope.runTest {
        val environment = environment(waitFor(300), fail)
        val engine = engine(environment)
        engine.restore()
        engine.submit(spoken("Wait 5 minutes and check again"))
        runCurrent()
        environment.screen.current = hisTyping
        pass(environment, 300_000)

        callWhileHeFinishesTyping(environment, engine)
    }

    // The conversation hears of the call only after Kestrel has said that it goes on, just before the task takes the phone.
    @Test
    fun aCallWhileKestrelSaysThatItGoesOnIsNotCovered() = scope.runTest {
        val environment = environment(waitFor(300), fail)
        val engine = engine(environment)
        engine.restore()
        engine.submit(spoken("Wait 5 minutes and check again"))
        runCurrent()
        environment.screen.current = his
        voice.onShow = { if (it is ChannelOutput.Said && "going on" in it.text) engine.signal(PhoneSignal.RINGING) }
        pass(environment, 300_000)

        assertTrue(voice.texts().any { "going on" in it })
        assertTrue("nothing covers the call", environment.screen.launched.isEmpty() && environment.screen.actions.isEmpty())
    }

    @Test
    fun aCallWhileHeFinishesTypingIsNotCoveredAfterAMessageEither() = scope.runTest {
        val watch = FakeWatch()
        val swipe = ScriptedModel.call("swipe", null, null, null, "direction" to "up", "reason" to "Going down", "category" to "reading")
        val environment = environment(waitForMila, swipe, fail).apply { data.answer("wait_for_notification", DataResult.Watches(watch)) }
        val engine = engine(environment)
        engine.restore()
        engine.submit(spoken("When Mila writes, look at the list"))
        runCurrent()
        environment.screen.current = hisTyping
        watch.come.complete(Arrival(milaWrote, environment.clock.elapsed))
        runCurrent()

        callWhileHeFinishesTyping(environment, engine)
    }

    // Spec 8.9: silence after a spoken command would read as "not heard", so Kestrel answers before its model does.
    @Test
    fun aSpokenCommandThatStartsATaskIsAcknowledgedBeforeTheModelAnswersAndATypedOneIsNot() = scope.runTest {
        val environment = environment(listSms, finish(1), listSms, finish(1))
        var before: List<String>? = null
        environment.afterCall = { if (before == null) before = voice.texts() }
        val engine = engine(environment)
        engine.restore()

        engine.submit(spoken("Read my latest SMS"))
        runCurrent()
        assertEquals(listOf(ConversationTexts.ON_IT), before)
        assertEquals(1, voice.texts().count { it == ConversationTexts.ON_IT })

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertFalse(ConversationTexts.ON_IT in text.texts())
        assertEquals(1, voice.texts().count { it == ConversationTexts.ON_IT })
    }

    @Test
    fun aCommandThatCannotStartIsNotAcknowledged() = scope.runTest {
        val environment = environment().apply { refusal = RoundSetup.Refused("No provider profile is set up.", EndReason.NO_PROFILE) }
        val engine = engine(environment)
        engine.restore()

        engine.submit(spoken("Read my latest SMS"))
        runCurrent()

        assertEquals(listOf("No provider profile is set up."), voice.texts())
    }

    // Spec 8.4: the phone's silence, as `:app` reads it, keeps a typed request's reply to the screen; a spoken one is answered.
    @Test
    fun aTypedReplyIsSpokenOnlyWhileKestrelMayTalkAndASpokenOneAlways() = scope.runTest {
        var may = false
        val engine = engine(environment(fail, fail, fail), mayTalk = { may })
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(1, text.shown.size)
        assertTrue(voice.shown.isEmpty())

        may = true
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(1, voice.shown.size)

        may = false
        engine.submit(spoken("Read my latest SMS"))
        runCurrent()
        assertTrue(voice.shown.last() is ChannelOutput.Report)
    }

    private val openApp = ScriptedModel.call("open_app", null, null, null, "name" to "Kestrel fixtures", "reason" to "Opening the fixtures")

    // Spec 8.9: progress is said with "Speak progress" on, while Kestrel may talk, and the bar's view has it in any case.
    @Test
    fun aTasksStepIsInTheViewAndIsSaidOnlyWithSpeakProgressWhileKestrelMayTalk() = scope.runTest {
        var may = true
        val environment = environment(openApp, fail, openApp, fail, openApp, fail)
        val seen = mutableListOf<String?>()
        lateinit var engine: ConversationEngine
        environment.beforeCall = { call -> if (call % 2 == 0) seen += engine.view.value.doing }
        engine = engine(environment, mayTalk = { may })
        engine.restore()
        val shown = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { engine.view.collect { view -> view.doing?.let(shown::add) } }

        engine.submit(typed("Open the fixtures"))
        runCurrent()
        assertEquals("Opening Kestrel fixtures", shown.distinct().single())
        // The next step has begun, which does something else, so the bar no longer shows the last one.
        assertEquals(listOf<String?>(null), seen)
        assertTrue(voice.narrated.isEmpty())
        assertNull(engine.view.value.doing)

        settings.value = ConversationSettings(speakProgress = true)
        runCurrent()
        engine.submit(typed("Open the fixtures"))
        runCurrent()
        assertEquals(listOf("Opening Kestrel fixtures" to true), voice.narrated)

        may = false
        advanceTimeBy(20_000)
        engine.submit(spoken("Open the fixtures"))
        runCurrent()
        assertEquals(1, voice.narrated.size)
    }

    private var narrationsEnded = 0

    // An engine whose task's first step is being said, and whose voice speaks on until its narration is cancelled.
    private suspend fun TestScope.narrating(vararg then: JsonObject): ConversationEngine {
        settings.value = ConversationSettings(speakProgress = true)
        voice.onNarrate = {
            try {
                awaitCancellation()
            } finally {
                narrationsEnded++
            }
        }
        val environment = environment(openApp, *then)
        val asked = CompletableDeferred<Unit>()
        environment.beforeCall = { call -> if (call == 2) asked.await() }
        val engine = engine(environment)
        engine.restore()
        engine.submit(typed("Open the fixtures"))
        runCurrent()
        assertEquals(1, voice.narrated.size)
        assertEquals(0, narrationsEnded)
        next = { asked.complete(Unit) }
        return engine
    }

    private var next: () -> Unit = {}

    // Spec 8.9: progress belongs to a round that acts, so whatever ends or stops the round's acting also ends its words, and a
    // question's spoken copy never waits behind them.
    @Test
    fun aNarrationEndsWithAQuestion() = scope.runTest {
        val question = ScriptedModel.call("ask_user", null, null, null, "question" to "Which one?")
        narrating(question)
        next()
        runCurrent()
        assertEquals(1, narrationsEnded)
        assertEquals("Which one?", (voice.shown.last() as ChannelOutput.Said).text)
    }

    @Test
    fun aNarrationEndsWithAPause() = scope.runTest {
        val engine = narrating(fail)
        engine.signal(PhoneSignal.LOCKED)
        runCurrent()
        assertEquals(1, narrationsEnded)
    }

    @Test
    fun aNarrationEndsWithAStop() = scope.runTest {
        val engine = narrating(fail)
        engine.submit(input(InputChannel.TEXT, InputIntent.Stop))
        runCurrent()
        assertEquals(1, narrationsEnded)
    }

    @Test
    fun aNarrationEndsWithTheTasksReport() = scope.runTest {
        narrating(fail)
        next()
        runCurrent()
        assertEquals(1, narrationsEnded)
        assertTrue(voice.texts().last().startsWith("Ended failed_by_model"))
    }

    // The stop is handled between the step's message and the narration's first run: nothing is said of a task that stopped.
    @Test
    fun aNarrationWhoseTaskStoppedBeforeItBeganIsNeverSaid() = scope.runTest {
        settings.value = ConversationSettings(speakProgress = true)
        val environment = environment(openApp, fail)
        val engine = engine(environment)
        // The first look at the screen after the app opened comes right after the step's message, before the loop runs again.
        environment.screen.onSnapshot = { if (environment.screen.actions.isNotEmpty()) engine.submit(input(InputChannel.TEXT, InputIntent.Stop)) }
        engine.restore()
        engine.submit(typed("Open the fixtures"))
        runCurrent()
        assertTrue(voice.narrated.isEmpty())
    }

    // Spec 8.9: "On it." answers a command whose task works; a stop that came first has ended it.
    @Test
    fun aStoppedCommandIsNotAcknowledged() = scope.runTest {
        lateinit var engine: ConversationEngine
        // The round takes the screen's turn as it starts and again right before its first step's message, so the loop reads the
        // stop before that message.
        var turns = 0
        val turn = FakeScreenTurn {
            if (++turns == 2) engine.submit(input(InputChannel.VOICE, InputIntent.Stop))
            false
        }
        engine = engine(environment(fail), screen = turn)
        engine.restore()

        engine.submit(spoken("Open the fixtures"))
        runCurrent()

        assertFalse(ConversationTexts.ON_IT in voice.texts())
    }

    // Spec 12.4: the voice's own wait for an answer is 15 s, after which silence closes the question, so it must not run while
    // the owner types: "Reply…" or his first words take the question back from the voice, and the card stays.
    @Test
    fun typingTakesAQuestionBackFromTheVoice() = scope.runTest {
        val question = ScriptedModel.call("ask_user", null, null, null, "question" to "Which one?")
        val types = listOf<(ConversationEngine) -> Unit>({ it.replyOpened(it.view.value.question!!) }, { it.composing(true) })
        val engine = engine(environment(question, question, fail))
        engine.restore()
        engine.submit(typed("Ask me"))
        runCurrent()
        for ((index, type) in types.withIndex()) {
            val number = engine.view.value.question!!
            engine.answerAloud(number)
            runCurrent()
            assertEquals(number, voice.asked.last().number)

            type(engine)
            runCurrent()

            assertEquals(index + 1, voice.withdrawn.size)
            assertEquals(number, engine.view.value.question)
            assertTrue(number !in text.withdrawn)
            // Beyond the voice's wait and the card's 2 minutes, he still types.
            advanceTimeBy(GoalRules.QUESTION_MILLIS + 1_000)
            assertEquals(number, engine.view.value.question)
            engine.submit(input(InputChannel.TEXT, InputIntent.Answer(ChannelAnswer.Text("The first"), number)))
            runCurrent()
            engine.composing(false)
        }
    }

    // Spec 22.2.6: the model chosen before the first command is the conversation's: its rounds get it, its view shows it,
    // and it is saved with the conversation.
    @Test
    fun theConversationsModelReachesItsRoundsAndIsSavedWithIt() = scope.runTest {
        val environment = environment(listSms, finish(1))
        val engine = engine(environment)
        engine.restore()
        val pin = ModelChoice.Pinned("profile-1", "gpt-6-luna")

        engine.chooseModel(pin)
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        assertEquals(pin, environment.starts.single().model)
        assertEquals(pin, engine.view.value.model)
        assertEquals(pin, store.open()!!.model)
    }

    // Spec 22.2.6: a pinned model that can no longer be used falls back to Auto, the run's start says so in the transcript,
    // and the conversation's choice is Auto again.
    @Test
    fun aPinnedModelThatFellBackRunsAsAutoAndTheConversationGoesBackToAuto() = scope.runTest {
        val environment = environment(listSms, finish(1)).apply { resolved = RunChoice.FELL_BACK }
        val engine = engine(environment)
        engine.restore()

        engine.chooseModel(ModelChoice.Pinned("profile-1", "gpt-6-luna"))
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        val id = engine.view.value.id!!
        val start = transcript.page(id).first { it.kind == EventKind.RUN_STARTED }
        val started = ((transcript.details(id, start.seq) as EventDetails.Readable).event as TranscriptEvent.Run).event as TurnEvent.RunStarted
        assertEquals(RunChoice.FELL_BACK, started.choice)
        assertEquals(ModelChoice.Auto, engine.view.value.model)
        assertEquals(ModelChoice.Auto, store.open()!!.model)
    }

    @Test
    fun aSecondCommandUsesTheFirstOnesRecord() = scope.runTest {
        val environment = environment(listSms, finish(1), fail)
        val engine = engine(environment)
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        engine.submit(typed("Send it to me in Saved Messages"))
        runCurrent()

        val second = environment.model.requests[2].context.orEmpty()
        assertTrue(second.contains(TaskRequest.CONVERSATION_HEADER))
        assertTrue(second.contains("The owner said: \"Read my latest SMS\""))
        assertEquals(2, engine.view.value.records.size)
        assertEquals(engine.view.value.id, store.open()!!.id)
    }

    @Test
    fun theQuietTimeClosesTheConversationIntoTheStore() = scope.runTest {
        val engine = engine(environment(listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val id = engine.view.value.id!!

        advanceTimeBy(59_000)
        runCurrent()
        assertEquals(id, engine.view.value.id)

        advanceTimeBy(2_000)
        runCurrent()
        assertNull(engine.view.value.id)
        assertEquals(listOf(id), store.list().map { it.id })
        assertNull(store.open())
    }

    @Test
    fun theRestoreReadsWhetherKestrelIsOnBeforeItRestores() = scope.runTest {
        kestrelOn.value = false
        var restoredOn: Boolean? = null
        val engine = engine(environment(), onStep = { event, before, _ -> if (event is ConversationEvent.Restored) restoredOn = before.voiceOn })

        engine.restore()

        assertEquals(false, restoredOn)
    }

    // The record's lines of a conversation's transcript, in their order; Task 6's run events stand between them.
    private suspend fun lines(id: ConversationId) = transcript.page(id).filter { it.kind == EventKind.OWNER_LINE || it.kind == EventKind.KESTREL_LINE }

    // Plan 8A: every line that the open conversation's record gains is stored with the next number as it arrives, before
    // the trace returns to the run: the request first, Kestrel's words while the goal works, and the final answer last.
    @Test
    fun everyLineOfARecordIsStoredInItsOrderBeforeItsTraceReturns() = scope.runTest {
        val environment = environment(say("On it."), listSms, finish(1))
        var whileWorking: List<String>? = null
        environment.afterCall = { calls ->
            if (calls == 2) whileWorking = archive.transcript.rows.map { it.kind }.filter { it == "owner-line" || it == "kestrel-line" }
        }
        val engine = engine(environment)
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        val id = engine.view.value.id!!
        assertEquals(listOf("owner-line", "kestrel-line"), whileWorking)
        val lines = lines(id)
        assertEquals(listOf(EventKind.OWNER_LINE, EventKind.KESTREL_LINE, EventKind.KESTREL_LINE), lines.map { it.kind })
        assertEquals(listOf("Read my latest SMS", "On it."), lines.take(2).map { it.summary!!.text })
        assertEquals(KestrelLineKind.ANSWER, ((transcript.details(id, lines.last().seq) as EventDetails.Readable).event as TranscriptEvent.KestrelLine).line)
        assertEquals(lines.map { it.seq }.sorted(), lines.map { it.seq })
        assertTrue(lines.all { it.command == 1 && it.runId == null })
        assertEquals((1L..transcript.page(id).size).toList(), transcript.page(id).map { it.seq })
    }

    // Spec 22.2.2: a goal's run events are stored between its record's lines, in the order in which they happened: the
    // request, the run's start and input, Kestrel's words between the response and the result of the step that said them,
    // and the final answer after the run's end.
    @Test
    fun aGoalsRunEventsAreStoredBetweenItsRecordsLinesInTheirOrder() = scope.runTest {
        val engine = engine(environment(say("On it."), listSms, finish(1)))
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        val events = transcript.page(engine.view.value.id!!)
        val kinds = events.map { it.kind }
        assertEquals(listOf(EventKind.OWNER_LINE, EventKind.RUN_STARTED, EventKind.RUN_INPUT, EventKind.REQUEST_SENT, EventKind.RESPONSE_RECEIVED), kinds.take(5))
        assertEquals(listOf(EventKind.KESTREL_LINE, EventKind.RESULT_SENT), kinds.subList(5, 7))
        assertEquals(listOf(EventKind.RUN_ENDED, EventKind.KESTREL_LINE), kinds.takeLast(2))
        assertEquals((1L..events.size).toList(), events.map { it.seq })
        assertEquals(1, events.mapNotNull { it.runId }.distinct().size)
    }

    private val route = SuggestionRef.Route("s1", "dev.kestrel.testapp", "Kestrel fixtures", "tap \"Open\"", "- tap \"Open\"")

    // A goal that finishes verified after a tap in the fixtures' app with a route note, whose learning makes [route] its
    // suggestion (plan 8E).
    private fun routed(): FakeGoalEnvironment {
        val start = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { button("Open", 300) }
        val opened = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { text("Opened", 300) }
        val tap = ScriptedModel.call("tap", "Open", null, null, "reason" to "open it", "category" to "reading")
        val done = ScriptedModel.call(
            "finish", null, null, null, "summary" to "Opened.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Opened"))),
            "notes" to listOf(mapOf("app" to "Kestrel fixtures", "note" to "tap \"Open\"")),
        )
        return FakeGoalEnvironment(listOf(tap, done), first = start).apply {
            screen.onTap("Open", opened)
            guidance.learning.suggestions = listOf(route)
        }
    }

    private suspend fun lineOf(id: ConversationId, seq: Long): KestrelLineKind? =
        (((transcript.details(id, seq) as EventDetails.Readable).event) as? TranscriptEvent.KestrelLine)?.line

    // Spec 22.8.1 (plan 8E): the turn ends with its suggestions, after its answer, in the engine's real order of events.
    @Test
    fun aVerifiedTurnsSuggestionsAreStoredAfterItsAnswer() = scope.runTest {
        val engine = engine(routed())
        engine.restore()

        engine.submit(typed("Open it"))
        runCurrent()

        val id = engine.view.value.id!!
        val events = transcript.page(id)
        assertEquals(EventKind.SUGGESTED, events.last().kind)
        assertEquals(listOf("s1"), ((transcript.details(id, events.last().seq) as EventDetails.Readable).event as TranscriptEvent.Suggested).suggestions)
        assertEquals(KestrelLineKind.ANSWER, lineOf(id, events[events.lastIndex - 1].seq))
    }

    // Spec 22.8.1: by voice the report is said before the suggestion's question, and the record keeps that said report as
    // the goal's answer (design D3 of sub-project 5); the suggestions follow it and the question.
    @Test
    fun byVoiceTheSaidReportComesBeforeTheSuggestions() = scope.runTest {
        val engine = engine(routed())
        engine.restore()
        voice.answers += ChannelAnswer.No

        engine.submit(spoken("Open it"))
        runCurrent()

        val id = engine.view.value.id!!
        val events = transcript.page(id)
        val report = voice.texts().first { it != ConversationTexts.ON_IT }
        assertEquals(MemoryTexts.suggestion(route), voice.asked.single().text)
        assertEquals(listOf(EventKind.KESTREL_LINE, EventKind.SUGGESTED), events.takeLast(2).map { it.kind })
        assertEquals(KestrelLineKind.ANSWER, lineOf(id, events[events.lastIndex - 1].seq))
        assertEquals(report, events[events.lastIndex - 1].summary!!.text)
        assertEquals(1, events.count { it.kind == EventKind.SUGGESTED })
    }

    // Spec 22.9.4; plan 8B: a run that the end of Kestrel's process cut keeps its events, and the restore ends it as
    // interrupted with the totals that its events know, before anything else of the new process; the resumed run is a run
    // of its own, a resume after the restart, with its own input, from which its first request is rebuilt.
    @Test
    fun aRunThatTheProcessCutKeepsItsEventsGetsAnInterruptedEndAndTheResumedRunHasItsOwnInput() = scope.runTest {
        val held = CompletableDeferred<Unit>()
        val first = environment(say("On it."), listSms)
        first.beforeCall = { call -> if (call == 2) held.await() }
        val cut = engine(first)
        cut.restore()
        cut.submit(typed("Read my latest SMS"))
        runCurrent()
        val id = cut.view.value.id!!
        val before = transcript.page(id).map { it.kind }

        val next = environment(fail)
        val restarted = engine(next, ArchivedConversationStore(archive, backgroundScope) {})
        assertEquals(RestoreResult.GOAL_HELD, restarted.restore())
        val closed = transcript.page(id)
        assertFalse(EventKind.RUN_ENDED in before)
        assertEquals(before + EventKind.RUN_ENDED, closed.map { it.kind })
        val end = closed.last()
        assertEquals(closed.first { it.kind == EventKind.RUN_STARTED }.runId, end.runId)
        assertEquals(EndReason.INTERRUPTED, end.summary!!.end)
        assertEquals(before.count { it == EventKind.REQUEST_SENT }, end.summary!!.requests)
        assertEquals(1, end.summary!!.steps)
        runCurrent()
        restarted.submit(input(InputChannel.VOICE, InputIntent.Answer(ChannelAnswer.Yes)))
        runCurrent()

        val events = transcript.page(id)
        assertEquals(before + EventKind.RUN_ENDED, events.take(before.size + 1).map { it.kind })
        val starts = events.filter { it.kind == EventKind.RUN_STARTED }
        assertEquals(listOf(RunCause.COMMAND, RunCause.RESUME_RESTART), starts.map { it.summary!!.cause })
        assertEquals(end.runId, starts.first().runId)
        assertFalse(starts.last().runId == end.runId)
        val input = events.last { it.kind == EventKind.RUN_INPUT }
        val runInput = ((transcript.details(id, input.seq) as EventDetails.Readable).event as TranscriptEvent.Run).event as TurnEvent.RunInput
        assertEquals(next.model.requests.first().context, runInput.context)
        assertEquals(next.model.requests.first().messages, runInput.messages)
        assertEquals((1L..events.size).toList(), events.map { it.seq })
    }

    // Spec 22.2.2: the transcript outlives the process, and the next process goes on with the conversation's sequence.
    @Test
    fun theTranscriptOutlivesTheProcessAndTheNextGoesOnWithItsSequence() = scope.runTest {
        val first = engine(environment(listSms, finish(1)))
        first.restore()
        first.submit(typed("Read my latest SMS"))
        runCurrent()
        val id = first.view.value.id!!
        val before = transcript.page(id).map { it.id }

        val second = engine(environment(fail), ArchivedConversationStore(archive, backgroundScope) {})
        assertEquals(RestoreResult.OPEN, second.restore())
        second.submit(typed("And the one before"))
        runCurrent()

        val after = transcript.page(id)
        assertEquals(before, after.take(before.size).map { it.id })
        assertEquals((1L..after.size).toList(), after.map { it.seq })
        assertEquals("And the one before", after.first { it.kind == EventKind.OWNER_LINE && it.command == 2 }.summary!!.text)
    }

    // Spec 22.2.3: a past conversation's events go with it, alone and with "Delete all past conversations"; the open
    // conversation keeps its own.
    @Test
    fun aDeletedPastConversationTakesItsEventsAndTheOpenOneKeepsItsOwn() = scope.runTest {
        val engine = engine(environment(listSms, finish(1), listSms, finish(1), listSms, finish(1)))
        engine.restore()
        val ids = (1..3).map { n ->
            engine.submit(typed("Read my latest SMS, $n"))
            runCurrent()
            val id = engine.view.value.id!!
            if (n < 3) {
                advanceTimeBy(61_000)
                runCurrent()
            }
            id
        }
        assertTrue(ids.all { archive.transcript.of(it.value).isNotEmpty() })

        assertEquals(PastDeletion.DELETED, engine.deletePast(ids[0]))
        assertTrue(archive.transcript.of(ids[0].value).isEmpty())
        assertEquals(PastDeletion.DELETED, engine.deleteAllPast())
        assertTrue(archive.transcript.of(ids[1].value).isEmpty())
        assertTrue(archive.transcript.of(ids[2].value).isNotEmpty())
    }

    // Section 13.5: "delete history" deletes every event with the conversations, and the next command's events start anew.
    @Test
    fun deleteHistoryDeletesEveryEventAndTheNextConversationStartsItsOwnSequence() = scope.runTest {
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        assertEquals(HistoryDeletion.DELETED, engine.deleteHistory())
        runCurrent()
        assertTrue(archive.transcript.rows.isEmpty())

        engine.submit(typed("Read my latest SMS again"))
        runCurrent()
        assertEquals(1L, transcript.page(engine.view.value.id!!).first().seq)
    }

    // Spec 22.2.3: the retention's purge takes a purged conversation's events, and a continued conversation, whose
    // continuation counts as its last change, keeps its own.
    @Test
    fun thePurgeTakesAPurgedConversationsEventsAndAContinuedOneKeepsThem() = scope.runTest {
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)))
        engine.restore()
        val ids = (1..2).map { n ->
            engine.submit(typed("Read my latest SMS, $n"))
            runCurrent()
            val id = engine.view.value.id!!
            advanceTimeBy(61_000)
            runCurrent()
            id
        }
        val day = ArchivedConversationStore.DAY_MILLIS
        val continued = checkNotNull(store.reopen(ids[1], closing = null, nowWall = clock.wallMillis() + 20 * day, testMode = false))
        store.save(continued.copy(open = false))

        assertEquals(1, store.purge(retentionDays = 30, nowWall = clock.wallMillis() + 31 * day))

        assertTrue(archive.transcript.of(ids[0].value).isEmpty())
        assertTrue(archive.transcript.of(ids[1].value).isNotEmpty())
    }

    // Plan 8A: a batch that the store could not write is reported by its class and goes again before the newer events,
    // and the goal goes on.
    @Test
    fun aBatchThatCouldNotBeStoredGoesAgainBeforeTheNewerEventsAndTheGoalGoesOn() = scope.runTest {
        val failures = mutableListOf<Pair<String, Throwable>>()
        archive.transcript.failingAppends = 1
        val engine = engine(environment(say("On it."), listSms, finish(2)), report = { what, error -> failures += what to error })
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        assertEquals(listOf("Storing the transcript"), failures.map { it.first })
        assertTrue(failures.single().second is IOException)
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
        assertEquals(listOf("Read my latest SMS", "On it."), lines(engine.view.value.id!!).take(2).map { it.summary!!.text })
    }

    // Plan 8A: a conversation's events are stored only after a save of it succeeded. While its saves fail, they wait without
    // counting a try, and the next save that succeeds takes them, in their order and with their numbers in one sequence. The
    // end of a batch never saves, so a save that keeps failing is tried once per step and never again on its own: the run
    // ends while its events wait.
    @Test
    fun aFailedSaveKeepsItsEventsForTheNextSaveInTheirOrder() = scope.runTest {
        val reports = mutableListOf<String>()
        val engine = engine(environment(say("On it."), listSms, finish(2)), report = { what, _ -> reports += what })
        engine.restore()
        archive.failures["write"] = IOException("The disk is full")

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val id = engine.view.value.id!!
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
        assertTrue(archive.transcript.rows.isEmpty())
        val tried = reports.size
        runCurrent()
        assertEquals(tried, reports.size)

        archive.failures.clear()
        engine.signal(PhoneSignal.UNLOCKED)
        runCurrent()

        assertTrue(reports.isNotEmpty() && reports.all { it == "Saving the conversation" })
        val stored = transcript.page(id)
        assertEquals((1L..stored.size).toList(), stored.map { it.seq })
        val lines = lines(id)
        assertEquals(listOf("Read my latest SMS", "On it."), lines.take(2).map { it.summary!!.text })
        assertEquals(EventKind.KESTREL_LINE, lines.last().kind)
    }

    // Plan 8A: an event whose appends keep failing is given up after its tries, the goal goes on, the newer events are
    // stored in one sequence, and nothing is tried again.
    @Test
    fun anAppendThatKeepsFailingIsGivenUpAndTheGoalGoesOn() = scope.runTest {
        val reports = mutableListOf<String>()
        archive.transcript.failingAppends = TranscriptQueue.MAX_TRIES
        val engine = engine(environment(say("On it."), listSms, finish(2)), report = { what, _ -> reports += what })
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        val id = engine.view.value.id!!
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
        assertEquals(List(TranscriptQueue.MAX_TRIES) { "Storing the transcript" }, reports)
        val stored = transcript.page(id)
        assertTrue(stored.none { it.kind == EventKind.OWNER_LINE })
        assertEquals((1L..stored.size).toList(), stored.map { it.seq })
        assertEquals(EventKind.KESTREL_LINE, stored.last().kind)
        val appends = archive.transcript.appends.size
        engine.signal(PhoneSignal.UNLOCKED)
        runCurrent()
        assertEquals(appends, archive.transcript.appends.size)
    }

    // Spec 22.2.3: the waiting events of a conversation go with it, whichever deletion took it. Here "delete history" by
    // voice takes the open conversation while its saves fail, so the events of its second command wait for its next save;
    // the next conversation's save ends that wait, the store leaves the deleted conversation's events out without a
    // report, and the new conversation's events are stored from its first line on.
    @Test
    fun theWaitingEventsOfADeletedConversationGoWithItAndNeverCostTheNextOnes() = scope.runTest {
        text.answers += ChannelAnswer.Yes
        val reports = mutableListOf<String>()
        val engine = engine(environment(listSms, finish(1), listSms, finish(1), listSms, finish(1)), report = { what, _ -> reports += what })
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val deleted = engine.view.value.id!!
        archive.failures["write"] = IOException("The disk is full")
        engine.submit(typed("And the one before"))
        runCurrent()
        assertEquals(2, engine.view.value.records.size)

        engine.submit(input(InputChannel.TEXT, InputIntent.DeleteHistory))
        runCurrent()
        assertNull(engine.view.value.id)
        archive.failures.clear()
        val appends = archive.transcript.appends.size
        engine.submit(typed("Read my latest SMS again"))
        runCurrent()

        assertEquals(1, archive.transcript.appends.drop(appends).count { it == deleted.value })
        assertTrue(archive.transcript.of(deleted.value).isEmpty())
        assertTrue(reports.isNotEmpty() && reports.all { it == "Saving the conversation" })
        val first = lines(engine.view.value.id!!).first()
        assertEquals(1L to "Read my latest SMS again", first.seq to first.summary!!.text)
    }

    // Section 13.5: "delete history" takes only the events that waited for the conversations that it deleted; a command
    // after the request opens a conversation whose events are stored from its first line on.
    @Test
    fun deleteHistoryKeepsTheEventsOfTheConversationThatACommandAfterItOpened() = scope.runTest {
        val gated = GatedStore(store)
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)), gated)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        gated.gate = gate

        engine.submit(input(InputChannel.TEXT, InputIntent.NewConversation))
        runCurrent()
        var deletion: HistoryDeletion? = null
        launch { deletion = engine.deleteHistory() }
        runCurrent()
        engine.submit(typed("Read my newest SMS"))
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(HistoryDeletion.DELETED, deletion)
        val kept = store.open()!!
        assertEquals(setOf(kept.id.value), archive.transcript.rows.map { it.conversation }.toSet())
        val first = lines(kept.id).first()
        assertEquals(1L to "Read my newest SMS", first.seq to first.summary!!.text)
    }

    @Test
    fun aRestartWithinTheQuietTimeKeepsTheConversationOpenForTheRest() = scope.runTest {
        val first = engine(environment(listSms, finish(1)))
        first.restore()
        first.submit(typed("Read my latest SMS"))
        runCurrent()
        val id = first.view.value.id
        advanceTimeBy(20_000)

        val second = engine(environment(), ArchivedConversationStore(archive, backgroundScope) {})
        assertEquals(RestoreResult.OPEN, second.restore())
        runCurrent()
        assertEquals(id, second.view.value.id)
        assertEquals(1, second.view.value.records.size)

        advanceTimeBy(41_000)
        runCurrent()
        assertNull(second.view.value.id)
    }

    @Test
    fun aGoalCutByARestartIsHeldAndContinuesFromItsChecklistAfterYes() = scope.runTest {
        val now = ManualConversationClock.BASE
        val checklist = Checklist(listOf(ChecklistItem("c1", "Open Gmail", ItemState.DONE, step = 1), ChecklistItem("c2", "Archive the newsletters", ItemState.TODO)))
        val record = CommandRecord(1, now - 60_000, InputChannel.TEXT, "Archive my newsletters", ledger = listOf("opened Gmail"), checklist = checklist)
        store.save(
            ConversationSnapshot(
                ConversationId("0123456789abcdef0123456789abcdef"), now - 60_000, now - 30_000, open = true, testMode = false,
                records = listOf(record), goal = GoalState(1, GoalPhase.ACTING, now - 30_000), steering = listOf(PendingSteer("only the ones from 2025", InputChannel.TEXT)),
            ),
        )
        val environment = environment(fail)
        val engine = engine(environment, ArchivedConversationStore(archive, backgroundScope) {})

        assertEquals(RestoreResult.GOAL_HELD, engine.restore())
        runCurrent()
        assertEquals(GoalPhase.INTERRUPTED, engine.view.value.goal)
        assertEquals(QuestionKind.CONTINUE_GOAL, voice.asked.single().kind)
        assertEquals(QuestionKind.CONTINUE_GOAL, text.asked.single().kind)

        engine.submit(input(InputChannel.VOICE, InputIntent.Answer(ChannelAnswer.Yes)))
        runCurrent()

        val resumed = environment.model.requests.first().text()
        assertTrue(resumed.contains("You are continuing this goal after a restart of Kestrel."))
        assertTrue(resumed.contains("c2 [todo] \"Archive the newsletters\""))
        assertTrue(resumed.contains("What Kestrel did so far, in its own notes: \"opened Gmail\"\n"))
        assertTrue(resumed.contains("The owner added (typed) before the first step: \"only the ones from 2025\""))
        assertNull(engine.view.value.goal)
    }

    // Review I2 of plan 8H's Task 2: the goal's own steering asked for a memory write in its first round ("and remember that
    // …"), which its record's allowance keeps; a resumed round reads that allowance as the goal's own, never as an earlier
    // command's carry, so its add is the owner's (decision 21).
    @Test
    fun aResumedRoundKeepsTheRememberingThatTheGoalsSteeringAsked() = scope.runTest {
        val now = ManualConversationClock.BASE
        val record = CommandRecord(
            1, now - 60_000, InputChannel.TEXT, "Open Viber",
            lines = listOf(RecordLine(LineKind.OWNER_STEERED, "and remember that mom is Mama", InputChannel.TEXT)),
            allowance = setOf(Category.REMEMBERING.wire),
        )
        store.save(
            ConversationSnapshot(
                ConversationId("0123456789abcdef0123456789abcdef"), now - 60_000, now - 30_000, open = true, testMode = false,
                records = listOf(record), goal = GoalState(1, GoalPhase.ACTING, now - 30_000),
            ),
        )
        val add = ScriptedModel.call("memory", null, null, null, "action" to "add", "entry" to "mom → contact Mama")
        val environment = environment(add, fail).apply { guidance.writes.decide = { MemoryCheck.Refused(MemoryRefusal.SAME) } }
        val engine = engine(environment, ArchivedConversationStore(archive, backgroundScope) {})
        assertEquals(RestoreResult.GOAL_HELD, engine.restore())
        runCurrent()

        engine.submit(input(InputChannel.VOICE, InputIntent.Answer(ChannelAnswer.Yes)))
        runCurrent()

        assertEquals(listOf(MemorySource.OWNER_ASKED), environment.guidance.writes.checks.map { (it as MemoryChange.Add).source })
    }

    // Plan 7B's decision 10 (plan 7F): the engine's channels take each output as the engine emits it, also while an earlier
    // one is still shown, so that a channel can drop the outputs that wait behind one that a stop ended.
    @Test
    fun theChannelsTakeEachOutputAsTheEngineEmitsIt() = scope.runTest {
        val showing = CompletableDeferred<Unit>()
        text.onShow = { showing.await() }
        val engine = engine(environment())
        engine.restore()

        engine.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()
        engine.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()
        assertEquals(2, text.takes)
        assertEquals(1, text.shown.size)

        showing.complete(Unit)
        runCurrent()
        assertEquals(2, text.shown.size)
    }

    // Re-review round 2, R2-1: each round's screen turn names the owner's input that lets it act: the command that started
    // the goal, and the Continue that resumed it after a touch, so that only an instant command that he started before that
    // input is cancelled.
    @Test
    fun aRoundsScreenTurnNamesTheInputThatStartedOrResumedIt() = scope.runTest {
        val speaking = CompletableDeferred<Unit>()
        text.onShow = { if (it == ChannelOutput.Said("On it.")) speaking.await() }
        val afters = mutableListOf<Long?>()
        val engine = engine(environment(say("On it."), listSms, finish(1)), screen = FakeScreenTurn { after -> afters += after; false })
        engine.restore()
        val command = typed("Read my latest SMS")
        engine.submit(command)
        runCurrent()
        assertEquals(command.id, afters.first())

        engine.touched()
        runCurrent()
        afters.clear()
        val continued = input(InputChannel.TEXT, InputIntent.Continue)
        engine.submit(continued)
        runCurrent()

        assertEquals(continued.id, afters.first())
        assertTrue(afters.drop(1).all { it == null })
    }

    // A goal that waited behind the stop of the one before it starts for its own input, which is older than an instant
    // command that the owner started meanwhile, so that command is not cancelled.
    @Test
    fun aGoalFromTheQueueNamesItsOwnInput() = scope.runTest {
        val speaking = CompletableDeferred<Unit>()
        text.onShow = { if (it == ChannelOutput.Said("On it.")) speaking.await() }
        val afters = mutableListOf<Long?>()
        val engine = engine(environment(say("On it."), listSms, finish(1)), screen = FakeScreenTurn { after -> afters += after; false })
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        engine.submit(input(InputChannel.TEXT, InputIntent.Stop))
        val queued = typed("Read it again")
        engine.submit(queued)
        runCurrent()

        assertEquals(listOf(1L, queued.id), afters.filterNotNull())
        assertEquals(2, engine.view.value.records.size)
    }

    // Plan 7F: a yes on the card of "Continue the task?" is the owner's act of the moment of his tap, whose number `:app`
    // takes as the tap reaches Kestrel. An input that he gives after the tap, such as the start of an instant command,
    // before the engine's loop takes the answer, is newer than the round's act, so the round never cancels that command.
    @Test
    fun aYesOnTheCardOfContinueTheGoalNamesTheTapsOwnNumber() = scope.runTest {
        val now = ManualConversationClock.BASE
        val record = CommandRecord(1, now - 60_000, InputChannel.TEXT, "Archive my newsletters", ledger = listOf("opened Gmail"))
        store.save(
            ConversationSnapshot(
                ConversationId("0123456789abcdef0123456789abcdef"), now - 60_000, now - 30_000, open = true, testMode = false,
                records = listOf(record), goal = GoalState(1, GoalPhase.ACTING, now - 30_000),
            ),
        )
        text.answers += ChannelAnswer.Yes
        // The owner's tap takes number 1, and an input that he gives right after it, before the engine's loop takes the
        // answer, such as an instant command's start, takes number 2.
        text.taps = { (++inputs).also { ++inputs } }
        val afters = mutableListOf<Long?>()
        val engine = engine(environment(fail), ArchivedConversationStore(archive, backgroundScope) {}, screen = FakeScreenTurn { after -> afters += after; false })

        assertEquals(RestoreResult.GOAL_HELD, engine.restore())
        runCurrent()

        // The round names the tap's own number, older than the input after it, which it so never lets go; the engine took no
        // number of its own (it would have been 3, newer than that input).
        assertEquals(1L, afters.first())
        assertEquals(2L, inputs)
    }

    @Test
    fun aRestoreAfterTheOwnersStopEndsTheGoalWithItsReportAndAsksNothing() = scope.runTest {
        val now = ManualConversationClock.BASE
        val record = CommandRecord(1, now - 60_000, InputChannel.TEXT, "Archive my newsletters", ledger = listOf("opened Gmail"))
        store.save(
            ConversationSnapshot(
                ConversationId("0123456789abcdef0123456789abcdef"), now - 60_000, now - 30_000, open = true, testMode = false,
                records = listOf(record), goal = GoalState(1, GoalPhase.ACTING, now - 30_000),
            ),
        )
        val environment = environment()
        val engine = engine(environment, ArchivedConversationStore(archive, backgroundScope) {})

        assertEquals(RestoreResult.GOAL_ENDED, engine.restore(ProcessEnd.OwnerStopped(now - 10_000)))
        runCurrent()

        // Plan 7E: no round runs, nothing asks "Continue the task?", and the record ends as "stop" ends it.
        assertNull(engine.view.value.goal)
        assertTrue(voice.asked.isEmpty() && text.asked.isEmpty())
        assertTrue(environment.starts.isEmpty())
        assertEquals(EndReason.CANCELLED, engine.view.value.records.single().end)
    }

    @Test
    fun androidsRefusalOfTheGoalServiceHoldsTheGoalAndContinueResumesIt() = scope.runTest {
        val speaking = CompletableDeferred<Unit>()
        text.onShow = { if (it == ChannelOutput.Said("On it.")) speaking.await() }
        val environment = environment(say("On it."), listSms, finish(1))
        val engine = engine(environment)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(GoalPhase.ACTING, engine.view.value.goal)

        engine.backgroundRefused(checkNotNull(engine.view.value.goalCommand))
        runCurrent()

        // Plan 7E; design 10.6 of sub-project 7: the goal is held as interrupted, and the view names why.
        assertEquals(GoalPhase.INTERRUPTED, engine.view.value.goal)
        assertEquals(GoalHold.BACKGROUND_REFUSED, engine.view.value.hold)
        assertEquals(1, engine.view.value.goalRecord)
        assertEquals(Interruption.BACKGROUND_REFUSED, engine.outcome(1)!!.report.interruption)
        assertTrue(text.texts().last().endsWith(ConversationTexts.held(GoalHold.BACKGROUND_REFUSED)))

        engine.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()
        assertNull(engine.view.value.goal)
        assertNull(engine.view.value.hold)
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
    }

    // Plan 7E: a refusal is the only input that interrupts a handed-over goal. The round that waits in the hand-over is
    // cancelled, the hand-over closes, and the goal is held as refused, not working; Continue resumes it under a new number.
    @Test
    fun androidsRefusalDuringAHandOverClosesItAndHoldsTheGoalUntilContinue() = scope.runTest {
        val environment = FakeGoalEnvironment(listOf(listSms, listSms, finish(1))).apply {
            data.answer("list_sms", DataResult.NeedsAccess(AccessKind.NOTIFICATIONS), sms)
        }
        val dialogue = mutableListOf<DialogueEvent>()
        var machine: ConversationState? = null
        val engine = engine(environment, onStep = { event, _, step ->
            if (event is ConversationEvent.Dialogue) dialogue += event.event
            machine = step.state
        })
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(GoalPhase.HANDED_OVER, engine.view.value.goal)
        assertEquals(HandOverKind.ACCESS, engine.owner.handOverKind)
        val handedOver = dialogue.filterIsInstance<DialogueEvent.HandedOver>().single().number
        val refused = checkNotNull(engine.view.value.goalCommand)

        engine.backgroundRefused(refused)
        runCurrent()

        assertEquals(GoalPhase.INTERRUPTED, engine.view.value.goal)
        assertEquals(GoalHold.BACKGROUND_REFUSED, engine.view.value.hold)
        assertEquals(Interruption.BACKGROUND_REFUSED, engine.outcome(refused)!!.report.interruption)
        assertNull(engine.owner.handOverKind)
        assertEquals(DialogueEvent.HandOverDone(handedOver), dialogue.last { it is DialogueEvent.HandOverDone })
        assertNull(machine!!.goal!!.handOver)
        assertEquals(1, text.handOvers.size)

        // The resumed round waits before its last model call, so that a late refusal of the old number meets a working goal.
        val waiting = CompletableDeferred<Unit>()
        environment.beforeCall = { call -> if (call == 3) waiting.await() }
        engine.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()
        assertEquals(GoalPhase.ACTING, engine.view.value.goal)
        val resumed = checkNotNull(engine.view.value.goalCommand)
        assertNotEquals(refused, resumed)

        engine.backgroundRefused(refused)
        runCurrent()
        assertEquals(GoalPhase.ACTING, engine.view.value.goal)
        assertNull(engine.view.value.hold)
        assertEquals(resumed, engine.view.value.goalCommand)

        waiting.complete(Unit)
        runCurrent()
        assertNull(engine.view.value.goal)
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
    }

    // Plan 8E (review round 3): a goal whose round typed a vault value before Kestrel's process ended is restored with the
    // mark from its record, so that its next round, which finishes verified with a route that would be learned, learns
    // no route; a goal without the mark learns it.
    @Test
    fun aRestoredGoalKeepsTheMarkOfATypedVaultValue() = scope.runTest {
        val now = ManualConversationClock.BASE
        val start = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { button("Open", 300) }
        val opened = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { text("Opened", 300) }
        val tap = ScriptedModel.call("tap", "Open", null, null, "reason" to "open it", "category" to "reading")
        val routed = ScriptedModel.call(
            "finish", null, null, null,
            "summary" to "Opened.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Opened"))),
            "notes" to listOf(mapOf("app" to "Kestrel fixtures", "note" to "tap \"Open\"")),
        )
        for (typed in listOf(true, false)) {
            val id = ConversationId(if (typed) "0123456789abcdef0123456789abcdef" else "fedcba9876543210fedcba9876543210")
            val record = CommandRecord(1, now - 60_000, InputChannel.TEXT, "Read my latest SMS", secretTyped = typed, webUsed = typed)
            // Each round of the loop restores from an archive of its own, as each start of Kestrel reads its one store.
            val own = MemoryArchive()
            ArchivedConversationStore(own, backgroundScope) {}
                .save(ConversationSnapshot(id, now - 60_000, now - 30_000, open = true, testMode = false, records = listOf(record), goal = GoalState(1, GoalPhase.ACTING, now - 30_000)))
            val environment = FakeGoalEnvironment(listOf(tap, routed), first = start).apply { screen.onTap("Open", opened) }
            val engine = engine(environment, ArchivedConversationStore(own, backgroundScope) {})
            assertEquals(RestoreResult.GOAL_HELD, engine.restore())

            engine.submit(input(InputChannel.TEXT, InputIntent.Continue))
            runCurrent()

            assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
            assertEquals(typed, environment.starts.single().goal.secretTyped)
            assertEquals(typed, environment.starts.single().goal.webUsed)
            assertEquals(typed, engine.view.value.records.single().secretTyped)
            assertEquals(typed, environment.guidance.learning.proposed.isEmpty())
        }
    }

    // Plan 7E: a tap on the goal notification can start Kestrel's process; the receiver waits until the conversation is
    // restored, and then reads the restored goal, which the view names by its conversation and its record.
    @Test
    fun awaitRestoredReturnsOnceTheRestoreHasRunWithTheRestoredGoalInTheView() = scope.runTest {
        val now = ManualConversationClock.BASE
        val id = ConversationId("0123456789abcdef0123456789abcdef")
        val record = CommandRecord(1, now - 60_000, InputChannel.TEXT, "Archive my newsletters")
        store.save(ConversationSnapshot(id, now - 60_000, now - 30_000, open = true, testMode = false, records = listOf(record), goal = GoalState(1, GoalPhase.ACTING, now - 30_000)))
        val engine = engine(environment(), ArchivedConversationStore(archive, backgroundScope) {})
        var seen: ConversationView? = null
        launch {
            engine.awaitRestored()
            seen = engine.view.value
        }
        runCurrent()
        assertNull(seen)

        assertEquals(RestoreResult.GOAL_HELD, engine.restore())
        runCurrent()

        assertEquals(id, seen?.id)
        assertEquals(GoalPhase.INTERRUPTED, seen?.goal)
        assertEquals(1, seen?.goalRecord)
    }

    @Test
    fun aTouchInterruptsTheGoalAndContinueResumesItInANewRoundThatCountsOnItsSteps() = scope.runTest {
        val speaking = CompletableDeferred<Unit>()
        text.onShow = { if (it == ChannelOutput.Said("On it.")) speaking.await() }
        val environment = environment(say("On it."), listSms, finish(1))
        val engine = engine(environment)
        val steps = mutableListOf<Int?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { engine.view.collect { steps += it.step } }
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(GoalPhase.ACTING, engine.view.value.goal)

        engine.touched()
        runCurrent()
        assertEquals(GoalPhase.INTERRUPTED, engine.view.value.goal)
        assertTrue(text.texts().last().endsWith(ConversationTexts.GO_ON))

        engine.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()
        assertNull(engine.view.value.goal)
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
        assertTrue(environment.model.requests[1].text().contains("You are continuing this goal after an interruption."))
        // The first round took one step, so the second round's steps show as 2 and 3; no step shows without a working goal.
        assertEquals(listOf(1, 2, 3), steps.filterNotNull().distinct())
        assertNull(engine.view.value.step)
        // The record names the data of the second round's first step as the goal's step 2, as the bar counted it.
        assertEquals(listOf(2), engine.view.value.records.single().data.map { it.step })
    }

    @Test
    fun aSteerThatTheRunTookBeforeAnInterruptionReachesTheResumedRound() = scope.runTest {
        val environment = environment(say("On it."), listSms, listSms, finish(1))
        val engine = engine(environment)
        // The steer comes after the first reply; the step's traces wait for the engine, which takes the steer first, so the run
        // takes it at its next turn; and a touch ends the round right after that turn's reply.
        environment.afterCall = { calls ->
            if (calls == 1) engine.submit(typed("Also check Ana's"))
            if (calls == 2) engine.touched()
        }
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(GoalPhase.INTERRUPTED, engine.view.value.goal)
        assertTrue(environment.model.requests[1].text().contains("\"Also check Ana's\""))

        engine.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()
        assertTrue(environment.model.requests[2].text().contains("The owner added (typed) in an earlier round: \"Also check Ana's\""))
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
    }

    // Two skills that only the owner starts with their `/` (spec 22.6.3; plan 8F), and the header under which a run's
    // context holds the started one's SKILL.md.
    private fun ownersSkill(name: String) =
        PinnedSkill(name, "skills/$name/SKILL.md", "r-$name", "The $name skill.", null, modelInvocable = false, userInvocable = true, body = "Read the newest first.\n", links = emptyList())

    private fun skillHeader(name: String) = GuidanceText.skillHeader(name, null, "skills/$name/SKILL.md")

    // Spec 22.6.3 and 22.5.4 (plan 8F, Task 4; fix 93): a typed `/name task` makes a record that names the started skill,
    // also as the store keeps it, with only the task as its request, because the name is the skill's author's words; the
    // same words spoken start no skill, because by voice there is no slash, and stay whole.
    @Test
    fun aTypedSlashCommandNamesItsSkillInTheRecordAndTheSameWordsSpokenDoNot() = scope.runTest {
        val engine = engine(environment(fail, fail))
        engine.restore()

        engine.submit(typed("/sms-reader Read my latest SMS"))
        runCurrent()
        engine.submit(spoken("/sms-reader Read my latest SMS"))
        runCurrent()

        val records = engine.view.value.records
        assertEquals(listOf("Read my latest SMS", "/sms-reader Read my latest SMS"), records.map { it.request })
        assertEquals(listOf("sms-reader", null), records.map { it.skill })
        assertEquals(listOf("sms-reader", null), store.open()!!.records.map { it.skill })
        assertEquals("Read my latest SMS", store.open()!!.records.first().request)
    }

    // The lines of [request] that carry the owner's words (plan 7A's OwnerLines markers), after their indent.
    private fun ownerLines(request: ChatRequest): List<String> =
        request.text().lines().map { it.trim() }.filter { line -> OwnerLines.MARKERS.any { line.startsWith(it) } }

    // Spec 22.5.4 and 22.3.9 (plan 8F, fix 93): a started skill's name is its author's words, never the owner's: a name
    // that starts with a verb grants nothing to the allowance, and no owner line of the request holds it, also in the next
    // command's records block, where Kestrel's own line names the skill as data; the screens show what he typed.
    @Test
    fun aStartedSkillsNameThatStartsWithSendGrantsNoSendingAndIsNoneOfTheOwnersWords() = scope.runTest {
        val environment = environment(fail, fail).apply { guidance.skills = listOf(ownersSkill("send-codes")) }
        val engine = engine(environment)
        engine.restore()

        engine.submit(typed("/send-codes read my latest SMS"))
        runCurrent()
        engine.submit(typed("show my chats"))
        runCurrent()

        val record = engine.view.value.records.first()
        assertEquals("send-codes" to "read my latest SMS", record.skill to record.request)
        assertEquals("/send-codes read my latest SMS", record.typed())
        assertTrue(record.allowance.toString(), Category.SENDING.wire !in record.allowance)
        val (first, next) = environment.model.requests[0] to environment.model.requests[1]
        assertTrue(first.text().contains(skillHeader("send-codes")))
        assertEquals(listOf("The owner's task: \"read my latest SMS\""), ownerLines(first))
        assertFalse(first.text().contains("send codes", ignoreCase = true))
        assertTrue(next.text().contains("Started with the skill: \"send-codes\""))
        assertEquals(listOf("The owner said: \"read my latest SMS\"", "The owner's new command: \"show my chats\""), ownerLines(next))
    }

    // As above for deleting: `/delete-old-chats show them` grants no deleting.
    @Test
    fun aStartedSkillsNameThatStartsWithDeleteGrantsNoDeletingAndIsNoneOfTheOwnersWords() = scope.runTest {
        val environment = environment(fail).apply { guidance.skills = listOf(ownersSkill("delete-old-chats")) }
        val engine = engine(environment)
        engine.restore()

        engine.submit(typed("/delete-old-chats show them"))
        runCurrent()

        val record = engine.view.value.records.single()
        assertEquals("delete-old-chats" to "show them", record.skill to record.request)
        assertTrue(record.allowance.toString(), Category.DELETING.wire !in record.allowance)
        assertEquals(listOf("The owner's task: \"show them\""), ownerLines(environment.model.requests.single()))
    }

    // Spec 22.6.3 (plan 8F, fix 93): a skill started without a task gets Kestrel's fixed line in place of the owner's
    // words, which are none, and the context's started skill says which one.
    @Test
    fun aSkillStartedWithoutATaskGetsKestrelsFixedLineInPlaceOfTheOwnersWords() = scope.runTest {
        val environment = environment(fail).apply { guidance.skills = listOf(ownersSkill("send-codes")) }
        val engine = engine(environment)
        engine.restore()

        engine.submit(typed("/send-codes"))
        runCurrent()

        val record = engine.view.value.records.single()
        assertEquals("send-codes" to "", record.skill to record.request)
        assertTrue(record.allowance.toString(), record.allowance.isEmpty())
        val request = environment.model.requests.single()
        assertTrue(request.text().contains(skillHeader("send-codes")))
        assertTrue(request.text().lines().any { it == GuidanceText.STARTED_ALONE })
        assertEquals(emptyList<String>(), ownerLines(request))
    }

    // Spec 22.6.3 (plan 8F, fix 93): a typed `/name` that names no skill that the owner may start starts nothing; Kestrel's
    // own line names it as data, and only the words after it are his.
    @Test
    fun aTypedSlashNameOfNoSkillThatHeCanStartIsDataAndOnlyTheWordsAfterItAreHis() = scope.runTest {
        val environment = environment(fail)
        val engine = engine(environment)
        engine.restore()

        engine.submit(typed("/send-all show my chats"))
        runCurrent()

        val request = environment.model.requests.single()
        assertTrue(request.text().lines().any { it == GuidanceText.notStarted("send-all") })
        assertEquals(listOf("The owner's task: \"show my chats\""), ownerLines(request))
        assertTrue(Category.SENDING.wire !in engine.view.value.records.single().allowance)
    }

    // Spec 22.6.3 (plan 8F, gate 94): the record keeps whether its `/` started a skill, from the run's context, so that the
    // next command's records block never calls a `/name` that started nothing a started skill; a started one it does.
    @Test
    fun theNextCommandsRecordsSayWhetherATypedSlashStartedItsSkill() = scope.runTest {
        val environment = environment(fail, fail, fail).apply { guidance.skills = listOf(ownersSkill("send-codes")) }
        val engine = engine(environment)
        engine.restore()

        engine.submit(typed("/send-all show my chats"))
        runCurrent()
        engine.submit(typed("/send-codes read my latest SMS"))
        runCurrent()
        engine.submit(typed("show my chats"))
        runCurrent()

        assertEquals(listOf(false, true, false), store.open()!!.records.map { it.skillStarted })
        val lines = environment.model.requests[2].text().lines().map { it.trim() }
        assertTrue(lines.contains("The owner typed / and the name \"send-all\", which started no skill."))
        assertTrue(lines.contains("Started with the skill: \"send-codes\""))
        assertFalse(lines.any { it.contains("Started with the skill: \"send-all\"") })
    }

    // Spec 22.6.3 and 22.5.2 (plan 8F, Task 4): the record's started skill reaches the command's first round and its
    // resumed round, whose contexts both hold its SKILL.md; a typed `/name …` message while the goal works is steering text,
    // which starts no skill.
    @Test
    fun theRecordsSkillReachesTheFirstAndAResumedRoundAndATypedSlashSteerIsSteeringText() = scope.runTest {
        val environment = environment(say("On it."), listSms, listSms, finish(1)).apply { guidance.skills = listOf(ownersSkill("sms-reader"), ownersSkill("chats")) }
        val engine = engine(environment)
        environment.afterCall = { calls ->
            if (calls == 1) engine.submit(typed("/chats and Ana's"))
            if (calls == 2) engine.touched()
        }
        engine.restore()

        engine.submit(typed("/sms-reader Read my latest SMS"))
        runCurrent()
        assertEquals(GoalPhase.INTERRUPTED, engine.view.value.goal)
        engine.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()

        val record = engine.view.value.records.single()
        assertEquals(EndReason.FINISHED, record.end)
        assertEquals("sms-reader", record.skill)
        assertEquals(listOf("/chats and Ana's"), record.lines.filter { it.kind == LineKind.OWNER_STEERED }.map { it.text })
        val (first, resumed) = environment.model.requests[0] to environment.model.requests[2]
        assertTrue(resumed.text().contains("You are continuing this goal after an interruption."))
        assertTrue(first.text().contains(skillHeader("sms-reader")))
        assertTrue(resumed.text().contains(skillHeader("sms-reader")))
        assertTrue(environment.model.requests.none { it.text().contains(skillHeader("chats")) })
    }

    // A goal whose finish offers to save it as a skill (plan 8H): a finish with its signature came once before; a spoken
    // command's turn asks the offer after its report.
    private fun offering(vararg before: JsonObject): FakeGoalEnvironment {
        val start = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { button("Open", 300) }
        val opened = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { text("Opened", 300) }
        val tap = ScriptedModel.call("tap", "Open", null, null, "reason" to "open it", "category" to "reading")
        val done = ScriptedModel.call(
            "finish", null, null, null,
            "summary" to "Opened.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Opened"))), "signature" to "fixtures.open.button",
        )
        return FakeGoalEnvironment(listOf(*before, tap, done), first = start).apply {
            screen.onTap("Open", opened)
            guidance.routineWrites.signatures["fixtures.open.button"] = 1
            guidance.learning.offer = SuggestionRef.SkillOffer("o1")
        }
    }

    // Spec 22.5.2 (plan 8C): the command's pin goes from its first round into the stored record, a held goal's next round
    // reads it, and the command ends with it once the goal has ended.
    @Test
    fun aHeldGoalsNextRoundReadsItsRecordsPinAndTheGoalsEndEndsIt() = scope.runTest {
        val speaking = CompletableDeferred<Unit>()
        text.onShow = { if (it == ChannelOutput.Said("On it.")) speaking.await() }
        val environment = environment(say("On it."), listSms, finish(1))
        val engine = engine(environment)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        engine.touched()
        runCurrent()
        assertEquals(GoalPhase.INTERRUPTED, engine.view.value.goal)
        assertEquals(environment.pin, store.open()!!.records.single().pin)
        assertEquals(emptyList<GuidancePin>(), environment.ended)

        engine.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()

        assertEquals(listOf(RoundGuidance.PinFirst, RoundGuidance.Pinned(environment.pin)), environment.starts.map { it.guidance })
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
        assertEquals(listOf(environment.pin), environment.ended)
    }

    // A later round that the environment refuses ends the goal, and with it the command and its record's pin.
    @Test
    fun aRefusedLaterRoundEndsTheCommandWithItsRecordsPin() = scope.runTest {
        val speaking = CompletableDeferred<Unit>()
        text.onShow = { if (it == ChannelOutput.Said("On it.")) speaking.await() }
        val environment = environment(say("On it."), listSms, finish(1))
        val engine = engine(environment)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        engine.touched()
        runCurrent()
        environment.refusal = RoundSetup.Refused("I need a model profile first.", EndReason.NO_PROFILE)

        engine.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()

        assertEquals(RoundGuidance.Pinned(environment.pin), environment.starts.last().guidance)
        assertEquals(EndReason.NO_PROFILE, engine.view.value.records.single().end)
        assertEquals(listOf(environment.pin), environment.ended)
    }

    // A touch while the store is slow, so that the round's traces wait, still leaves the first round's pin in the record:
    // the record takes it without a wait, and the held goal's next round reads it rather than pinning again.
    @Test
    fun aTouchWhileTheStoreIsSlowLeavesThePinInTheRecordForTheNextRound() = scope.runTest {
        val gated = GatedStore(store)
        val environment = environment(say("On it."), listSms, finish(1))
        val engine = engine(environment, gated)
        engine.restore()
        val gate = CompletableDeferred<Unit>()
        gated.gate = gate

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        engine.touched()
        runCurrent()
        assertEquals(GoalPhase.INTERRUPTED, engine.view.value.goal)
        assertEquals(environment.pin, engine.view.value.records.single().pin)
        gate.complete(Unit)
        runCurrent()
        assertEquals(environment.pin, store.open()!!.records.single().pin)

        engine.submit(input(InputChannel.TEXT, InputIntent.Continue))
        runCurrent()

        assertEquals(listOf(RoundGuidance.PinFirst, RoundGuidance.Pinned(environment.pin)), environment.starts.map { it.guidance })
        assertEquals(listOf(environment.pin), environment.ended)
    }

    // Spec 22.5.2 (plan 8C): a finished goal's skill offer waits with its command open, and the command ends only once
    // the store holds the conversation without the goal.
    @Test
    fun aFinishedGoalsCommandEndsOnlyOnceTheStoreHoldsTheConversationWithoutIt() = scope.runTest {
        val environment = offering()
        val gated = GatedStore(store)
        val engine = engine(environment, gated)
        engine.restore()
        engine.submit(spoken("Open it"))
        runCurrent()
        assertTrue(voice.asked.isNotEmpty())
        assertNotNull(store.open()!!.goal)
        assertEquals(environment.pin, store.open()!!.records.single().pin)
        assertEquals(emptyList<GuidancePin>(), environment.ended)

        val gate = CompletableDeferred<Unit>()
        gated.gate = gate
        engine.submit(input(InputChannel.VOICE, InputIntent.Answer(ChannelAnswer.No)))
        runCurrent()
        assertNull(engine.view.value.goal)
        assertEquals(emptyList<GuidancePin>(), environment.ended)

        gate.complete(Unit)
        runCurrent()
        assertNull(store.open()!!.goal)
        assertEquals(listOf(environment.pin), environment.ended)
    }

    // Gate 8H-2: from the step that ends a goal until the environment has its command's end, the engine says that a
    // command is ending, also while the environment takes the end, so that a guard of the owner's store waits for the
    // pin's release, which writes the store after the goal has left the view.
    @Test
    fun aCommandIsEndingFromItsGoalsEndUntilTheEnvironmentHasItsEnd() = scope.runTest {
        val environment = offering()
        val gated = GatedStore(store)
        val engine = engine(environment, gated)
        engine.restore()
        engine.submit(spoken("Open it"))
        runCurrent()
        assertFalse(engine.commandsEnding)
        val endingWhileTaken = mutableListOf<Boolean>()
        environment.onEnded = { endingWhileTaken += engine.commandsEnding }

        val gate = CompletableDeferred<Unit>()
        gated.gate = gate
        engine.submit(input(InputChannel.VOICE, InputIntent.Answer(ChannelAnswer.No)))
        runCurrent()
        assertNull(engine.view.value.goal)
        assertTrue(engine.commandsEnding)

        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(true), endingWhileTaken)
        assertFalse(engine.commandsEnding)
    }

    // A restart while the skill offer waits, before the store held the goal's end, resumes the goal with the command's
    // whole pin, which the earlier process never ended; the resumed round pins nothing new.
    @Test
    fun aRestartBeforeTheGoalsEndWasStoredResumesItWithItsWholePin() = scope.runTest {
        val first = offering()
        val cut = engine(first)
        cut.restore()
        cut.submit(spoken("Open it"))
        runCurrent()
        assertNotNull(store.open()!!.goal)

        val next = environment(listSms, finish(1)).apply { pin = GuidancePin(CustomizationContext.Owner, listOf("r-next")) }
        val restarted = engine(next, ArchivedConversationStore(archive, backgroundScope) {})
        assertEquals(RestoreResult.GOAL_HELD, restarted.restore())
        runCurrent()
        restarted.submit(input(InputChannel.VOICE, InputIntent.Answer(ChannelAnswer.Yes)))
        runCurrent()

        assertEquals(RoundGuidance.Pinned(first.pin), next.starts.single().guidance)
        assertEquals(EndReason.FINISHED, restarted.view.value.records.single().end)
        assertEquals(listOf(first.pin), next.ended)
        assertEquals(emptyList<GuidancePin>(), first.ended)
    }

    // Review N2 of plan 8C's Task 8: a command whose end the store did not take, because its save failed, ends when a
    // switch stores its conversation closed, so that its pin never waits for a write that no longer comes.
    @Test
    fun aCommandWhoseSaveFailedEndsWhenASwitchClosesItsConversation() = scope.runTest {
        val environment = environment(listSms, finish(1), listSms, finish(1))
        val engine = engine(environment, report = { _, error -> failures += error })
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val past = engine.view.value.id!!
        engine.endQuietTime()
        runCurrent()
        assertEquals(1, environment.ended.size)
        archive.failures["write"] = IOException("The disk is full")
        engine.submit(typed("Read it again"))
        runCurrent()
        assertEquals(1, environment.ended.size)

        archive.failures.clear()
        engine.submit(input(InputChannel.TEXT, InputIntent.ContinueConversation(past)))
        runCurrent()

        assertEquals(past, store.open()!!.id)
        assertEquals(2, environment.ended.size)
    }

    // Review N2: such a command ends when "Delete history" deletes its conversation.
    @Test
    fun aCommandWhoseSaveFailedEndsWhenDeleteHistoryDeletesItsConversation() = scope.runTest {
        val environment = environment(listSms, finish(1))
        val engine = engine(environment, report = { _, error -> failures += error })
        engine.restore()
        archive.failures["write"] = IOException("The disk is full")
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
        assertEquals(emptyList<GuidancePin>(), environment.ended)

        archive.failures.clear()
        assertEquals(HistoryDeletion.DELETED, engine.deleteHistory())
        runCurrent()

        assertEquals(listOf(environment.pin), environment.ended)
    }

    // Review N2: such a command ends when "Delete all past conversations" leaves the store without its conversation, here
    // one that the store never held because each of its writes failed, and a command of the open conversation, which it
    // keeps, waits.
    @Test
    fun aCommandWhoseSaveFailedEndsWhenDeleteAllPastLeavesTheStoreWithoutItsConversation() = scope.runTest {
        val environment = environment(listSms, finish(1), listSms, finish(1))
        val engine = engine(environment, report = { _, error -> failures += error })
        engine.restore()
        archive.failures["write"] = IOException("The disk is full")
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        engine.endQuietTime()
        runCurrent()
        engine.submit(typed("Read it again"))
        runCurrent()
        assertEquals(emptyList<GuidancePin>(), environment.ended)

        archive.failures.clear()
        assertEquals(PastDeletion.DELETED, engine.deleteAllPast())
        runCurrent()

        assertEquals(listOf(environment.pin), environment.ended)
    }

    // Review m1 of the re-check of plan 8C's fix rounds: a goal that the store holds in its open row, because the writes
    // of its end and of its conversation's close failed, keeps its command's pin through "Delete all past conversations",
    // which never deletes the open row, so that a restart can still resume it with every pinned revision.
    @Test
    fun aGoalThatTheStoreStillHoldsOpenKeepsItsPinThroughDeleteAllPast() = scope.runTest {
        val environment = offering()
        val engine = engine(environment, report = { _, error -> failures += error })
        engine.restore()
        engine.submit(spoken("Open it"))
        runCurrent()
        val held = store.open()!!
        assertNotNull(held.goal)
        archive.failures["write"] = IOException("The disk is full")
        engine.submit(input(InputChannel.VOICE, InputIntent.Answer(ChannelAnswer.No)))
        runCurrent()
        engine.endQuietTime()
        runCurrent()
        assertNull(engine.view.value.id)
        assertEquals(emptyList<GuidancePin>(), environment.ended)

        archive.failures.clear()
        assertEquals(PastDeletion.DELETED, engine.deleteAllPast())
        runCurrent()

        assertEquals(held.id, store.open()!!.id)
        assertNotNull(store.open()!!.goal)
        assertEquals(emptyList<GuidancePin>(), environment.ended)
    }

    // Review m1 of the re-check of plan 8C's fix rounds: the settings page's "Delete history" ends only the commands that
    // waited when it started. A command after the request ends in a conversation that stays, so its pin waits for the
    // write that stores that conversation, which fails here, and not for the deletion.
    @Test
    fun theSettingsPagesDeleteHistoryEndsOnlyTheCommandsThatWaitedWhenItStarted() = scope.runTest {
        val gated = GatedStore(store)
        val environment = environment(listSms, finish(1), listSms, finish(1))
        val engine = engine(environment, gated, report = { _, error -> failures += error })
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(1, environment.ended.size)
        val deleting = CompletableDeferred<Unit>()
        gated.deleting = deleting
        var deletion: HistoryDeletion? = null
        launch { deletion = engine.deleteHistory() }
        runCurrent()

        engine.submit(typed("Read my newest SMS"))
        runCurrent()
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
        archive.failures["write"] = IOException("The disk is full")
        deleting.complete(Unit)
        runCurrent()

        assertEquals(HistoryDeletion.DELETED, deletion)
        assertEquals(1, environment.ended.size)
    }

    @Test
    fun aLimitWithoutAnAnswerPausesTheGoalAndACommandResumesItAsSteering() = scope.runTest {
        settings.value = ConversationSettings(limits = GoalLimits(workMinutes = 5))
        text.answers += ChannelAnswer.Silence
        val environment = environment(listSms, fail)
        // The first step takes the round's 5 minutes of working time.
        environment.afterCall = { calls -> if (calls == 1) environment.clock.elapsed += 6 * 60_000L }
        val engine = engine(environment)
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(GoalPhase.PAUSED_AT_LIMIT, engine.view.value.goal)
        assertEquals(QuestionKind.LIMIT, text.asked.single().kind)

        engine.submit(typed("Also check Ana's"))
        runCurrent()
        assertNull(engine.view.value.goal)
        val resumed = environment.model.requests[1].text()
        assertTrue(resumed.contains("You are continuing this goal after a pause at a limit."))
        assertTrue(resumed.contains("The owner added (typed) before the first step: \"Also check Ana's\""))
    }

    // Plan 9B: the hook's "timeout" ends a question's wait at once, as the end of that wait does: a limit's "Continue?"
    // pauses the goal, and nothing waits afterwards.
    @Test
    fun endingTheWaitOfALimitsQuestionPausesTheGoalAsItsTimerWould() = scope.runTest {
        settings.value = ConversationSettings(limits = GoalLimits(workMinutes = 5))
        val environment = environment(listSms, fail)
        environment.afterCall = { calls -> if (calls == 1) environment.clock.elapsed += 6 * 60_000L }
        val engine = engine(environment)
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(QuestionKind.LIMIT, text.asked.single().kind)
        assertEquals(GoalPhase.ASKING, engine.view.value.goal)

        assertEquals(Timer.QUESTION, engine.endWait())
        runCurrent()

        assertEquals(GoalPhase.PAUSED_AT_LIMIT, engine.view.value.goal)
        assertNull(engine.endWait())
    }

    @Test
    fun continuingAPastConversationMakesItTheCurrentOneWithItsRecords() = scope.runTest {
        val engine = engine(environment(listSms, finish(1)))
        engine.restore()
        engine.submit(spoken("Read my latest SMS"))
        runCurrent()
        val past = engine.view.value.id!!
        engine.endQuietTime()
        runCurrent()
        assertNull(engine.view.value.id)

        engine.submit(input(InputChannel.VOICE, InputIntent.ContinuePast("latest SMS")))
        runCurrent()
        assertEquals(QuestionKind.SWITCH, voice.asked.last().kind)
        engine.submit(input(InputChannel.VOICE, InputIntent.Answer(ChannelAnswer.Yes)))
        runCurrent()

        val view = engine.view.value
        assertEquals(past, view.id)
        assertTrue(view.continued)
        assertEquals(1, view.records.size)
        assertEquals(ChannelOutput.Report(view.command, "We're back in the conversation from Friday, 20 November."), voice.shown.last())
        // The hooks read the switch's final reply as its outcome (design 14.4).
        assertEquals("We're back in the conversation from Friday, 20 November.", engine.outcome(view.command)!!.answer)
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun continuingFromAnOpenConversationClosesItWithItsRecordsAndNoGoal() = scope.runTest {
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val past = engine.view.value.id!!
        engine.endQuietTime()
        runCurrent()
        engine.submit(typed("Read it again"))
        runCurrent()
        val current = engine.view.value.id!!

        engine.submit(input(InputChannel.TEXT, InputIntent.ContinueConversation(past)))
        runCurrent()

        assertEquals(past, engine.view.value.id)
        assertEquals(past, store.open()!!.id)
        val closed = store.get(current)!!
        assertFalse(closed.open)
        assertNull(closed.goal)
        assertEquals(listOf("Read it again"), closed.records.map { it.request })
        assertEquals(EndReason.FINISHED, closed.records.single().end)
    }

    // Plan 8B: a conversation that is continued gets the interrupted end of each run that the end of an earlier process cut,
    // with the totals that its events know, while its runs that ended keep their own end.
    @Test
    fun aContinuedConversationsCutRunsGetAnInterruptedEnd() = scope.runTest {
        val engine = engine(environment(listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val past = engine.view.value.id!!
        engine.endQuietTime()
        runCurrent()
        val cut = TurnEvent.RunStarted("cut", RunKind.AGENT, RunCause.COMMAND, "copilot", "light", "versatile")
        val asked = TurnEvent.RequestSent("cut", 1, 1, ModelRole.LIGHTWEIGHT, "light", name = "GPT-6 Luna")
        transcript.append(past, listOf(cut, asked).map { PendingEvent(past, 1, TranscriptEvent.Run(it), clock.wallMillis()) })

        engine.submit(input(InputChannel.TEXT, InputIntent.ContinueConversation(past)))
        runCurrent()

        assertEquals(past, engine.view.value.id)
        val ends = transcript.runs(past).filter { it.kind == EventKind.RUN_ENDED }
        assertEquals(EndReason.FINISHED, ends.single { it.runId != "cut" }.summary!!.end)
        val interrupted = ends.single { it.runId == "cut" }.summary!!
        assertEquals(EndReason.INTERRUPTED to 1, interrupted.end to interrupted.requests)
        assertEquals(listOf("GPT-6 Luna"), interrupted.models)
    }

    // Spec 22.2.1: a run's screenshot shows while the run lives, and its end, which a stop brings, lets go of it.
    @Test
    fun aRunsScreenshotStaysWhileItRunsAndGoesWithItsEnd() = scope.runTest {
        val held = CompletableDeferred<Unit>()
        // look_closer reads the screen first, and sends a screenshot the second time, after the owner's yes.
        val look = ScriptedModel.call("look_closer", null, null, null, "reason" to "the text is small")
        val environment = environment(look, look, fail).apply {
            images = true
            beforeCall = { call -> if (call == 3) held.await() }
        }
        text.answers += ChannelAnswer.Yes
        val engine = engine(environment)
        engine.restore()
        engine.submit(typed("Read the small text"))
        runCurrent()
        // The screenshot waits for the screen to settle after the owner's yes.
        advanceTimeBy(5_000)
        runCurrent()
        val id = engine.view.value.id!!
        val sent = transcript.page(id).filter { it.kind == EventKind.RESULT_SENT }
            .map { ((transcript.details(id, it.seq) as EventDetails.Readable).event as TranscriptEvent.Run).event as TurnEvent.ResultSent }
            .single { it.screenshot }
        assertNotNull(engine.screenshot(sent.run, sent.call))

        engine.submit(input(InputChannel.TEXT, InputIntent.Stop))
        runCurrent()

        assertTrue(transcript.runs(id).any { it.kind == EventKind.RUN_ENDED && it.runId == sent.run })
        assertNull(engine.screenshot(sent.run, sent.call))
    }

    @Test
    fun deleteHistoryLeavesNoConversationBehind() = scope.runTest {
        text.answers += ChannelAnswer.Yes
        val engine = engine(environment(listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertTrue(archive.rows.isNotEmpty())

        engine.submit(input(InputChannel.TEXT, InputIntent.DeleteHistory))
        runCurrent()

        assertNull(engine.view.value.id)
        assertTrue(archive.rows.isEmpty())
        assertTrue(archive.keyErased)
        assertEquals(ChannelOutput.Report(2, ConversationTexts.HISTORY_DELETED), text.shown.last())
    }

    @Test
    fun theSettingsPagesDeleteHistoryAsksNothingMoreAndLeavesAnOpenGoalAlone() = scope.runTest {
        val engine = engine(environment(ScriptedModel.call("ask_user", null, null, null, "question" to "Which one?"), fail))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(GoalPhase.ASKING, engine.view.value.goal)

        assertEquals(HistoryDeletion.REFUSED, engine.deleteHistory())
        assertTrue(archive.rows.isNotEmpty())

        engine.submit(input(InputChannel.TEXT, InputIntent.Stop))
        runCurrent()
        assertNull(engine.view.value.goal)
        val asked = text.asked.size + voice.asked.size
        val shown = text.shown.size + voice.shown.size

        assertEquals(HistoryDeletion.DELETED, engine.deleteHistory())
        runCurrent()

        assertNull(engine.view.value.id)
        assertTrue(archive.rows.isEmpty())
        assertTrue(archive.keyErased)
        // The page asked its own question, and shows the result itself.
        assertEquals(asked, text.asked.size + voice.asked.size)
        assertEquals(shown, text.shown.size + voice.shown.size)
    }

    // The engine's writer deletes after every write before the request: a save that waits for the store is deleted too,
    // and a command after the request opens a conversation that stays.
    @Test
    fun theSettingsPagesDeleteHistoryComesAfterTheWritesBeforeItAndKeepsTheCommandsAfterIt() = scope.runTest {
        val gated = GatedStore(store)
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)), gated)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val first = engine.view.value.id
        assertNotNull(first)
        val gate = CompletableDeferred<Unit>()
        gated.gate = gate

        // The close's save waits for the store, and the deletion waits behind it.
        engine.submit(input(InputChannel.TEXT, InputIntent.NewConversation))
        runCurrent()
        var deletion: HistoryDeletion? = null
        launch { deletion = engine.deleteHistory() }
        runCurrent()
        engine.submit(typed("Read my newest SMS"))
        runCurrent()
        assertNull(deletion)

        gate.complete(Unit)
        runCurrent()

        assertEquals(HistoryDeletion.DELETED, deletion)
        assertTrue(archive.keyErased)
        val kept = store.open()!!
        assertNotEquals(first, kept.id)
        assertEquals(listOf("Read my newest SMS"), kept.records.map { it.request })
        assertEquals(listOf(kept.id.value), archive.rows.keys.toList())
    }

    // A conversation that a command after the request opens, and that closes while the store still deletes, waits for the
    // deletion with its close, and stays.
    @Test
    fun aConversationThatOpensAndClosesWhileTheHistoryIsDeletedStays() = scope.runTest {
        val gated = GatedStore(store)
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)), gated)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val deleting = CompletableDeferred<Unit>()
        gated.deleting = deleting
        var deletion: HistoryDeletion? = null
        launch { deletion = engine.deleteHistory() }
        runCurrent()

        engine.submit(typed("Read my newest SMS"))
        runCurrent()
        val newer = engine.view.value.id!!
        engine.submit(input(InputChannel.TEXT, InputIntent.NewConversation))
        runCurrent()
        assertNull(deletion)

        deleting.complete(Unit)
        runCurrent()

        assertEquals(HistoryDeletion.DELETED, deletion)
        val kept = store.get(newer)!!
        assertFalse(kept.open)
        assertEquals(listOf("Read my newest SMS"), kept.records.map { it.request })
    }

    // A switch that "continue the conversation about …" asked for just before the request is that request's end, after
    // the request itself has ended: the page's request is refused, and the switch ends with the conversation that it opened.
    @Test
    fun theSettingsPagesDeleteHistoryIsRefusedWhileASwitchRuns() = scope.runTest {
        val gated = GatedStore(store)
        val engine = engine(environment(listSms, finish(1)), gated)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val past = engine.view.value.id!!
        engine.endQuietTime()
        runCurrent()
        val reopening = CompletableDeferred<Unit>()
        gated.reopenGate = reopening

        engine.submit(input(InputChannel.VOICE, InputIntent.ContinuePast("latest SMS")))
        runCurrent()
        engine.submit(input(InputChannel.VOICE, InputIntent.Answer(ChannelAnswer.Yes)))
        runCurrent()
        assertEquals(HistoryDeletion.REFUSED, engine.deleteHistory())

        reopening.complete(Unit)
        runCurrent()
        assertEquals(past, engine.view.value.id)
        assertEquals(past, store.open()!!.id)
        assertFalse(archive.keyErased)
    }

    @Test
    fun theQuietClockWaitsUntilTheSpokenReplyHasEnded() = scope.runTest {
        val speaking = CompletableDeferred<Unit>()
        voice.onShow = { if (it is ChannelOutput.Report) speaking.await() }
        val engine = engine(environment(listSms, finish(1)))
        engine.restore()
        engine.submit(spoken("Read my latest SMS"))
        runCurrent()
        assertEquals(QuietClock.Held(HoldReason.REPLYING), engine.view.value.quiet)

        advanceTimeBy(120_000)
        runCurrent()
        assertNotNull(engine.view.value.id)

        speaking.complete(Unit)
        runCurrent()
        assertTrue(engine.view.value.quiet is QuietClock.Running)
    }

    @Test
    fun aRecordGrowsAndIsSavedWhileItsGoalWorks() = scope.runTest {
        var saved: ConversationSnapshot? = null
        text.onShow = { if (it == ChannelOutput.Said("Found it.")) saved = ArchivedConversationStore(archive, backgroundScope) {}.open() }
        val engine = engine(environment(listSms, say("Found it."), finish(1)))
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        val record = saved!!.records.single()
        assertEquals(1, record.data.size)
        assertNull(record.end)
        assertEquals(GoalPhase.ACTING, saved!!.goal!!.phase)
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
    }

    // The conversation screen's "Stop and start new" (design 6.8): the step that ends the goal also closes the conversation,
    // which is stored with the goal's end and Kestrel's final words.
    @Test
    fun stopAndStartNewStoresTheStoppedGoalWithItsEndAndAnswer() = scope.runTest {
        text.onShow = { if (it == ChannelOutput.Said("On it.")) awaitCancellation() }
        val engine = engine(environment(say("On it."), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val stopped = engine.view.value.id!!

        engine.submit(input(InputChannel.TEXT, InputIntent.Stop))
        engine.submit(input(InputChannel.TEXT, InputIntent.NewConversation))
        runCurrent()

        assertNull(engine.view.value.id)
        val record = store.get(stopped)!!.records.single()
        assertEquals(EndReason.CANCELLED, record.end)
        assertEquals(engine.outcome(1)!!.answer, record.answer)
        assertNotNull(record.answer)
    }

    // Design 12.4: a change of test mode during a goal stops it and then closes the conversation with the goal's end.
    @Test
    fun aTestModeChangeDuringAGoalStopsItAndStoresItsEndBeforeTheClose() = scope.runTest {
        text.onShow = { if (it == ChannelOutput.Said("On it.")) awaitCancellation() }
        val engine = engine(environment(say("On it."), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val id = engine.view.value.id!!

        testMode.value = true
        runCurrent()

        assertNull(engine.view.value.id)
        assertTrue(engine.view.value.testMode)
        val record = store.get(id)!!.records.single()
        assertEquals(EndReason.CANCELLED, record.end)
        assertEquals(ChannelOutput.Report(1, record.answer!!, TaskOutcome.STOPPED), text.shown.last())
        assertNull(store.open())
    }

    // The engine's loop takes the "stop" before the request's job first runs (the test's dispatcher runs nothing until
    // runCurrent): the request still ends, as cancelled, and the conversation goes on.
    @Test
    fun aStopBeforeALocalRequestFirstRunsStillEndsIt() = scope.runTest {
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        engine.submit(input(InputChannel.TEXT, InputIntent.DeleteHistory))
        engine.submit(input(InputChannel.TEXT, InputIntent.Stop))
        runCurrent()

        assertTrue(engine.view.value.quiet is QuietClock.Running)
        assertTrue(text.asked.none { it.kind == QuestionKind.DELETE_HISTORY })
        assertEquals(EndReason.CANCELLED, engine.outcome(2)!!.report.end)
        assertTrue(archive.rows.isNotEmpty())

        engine.submit(typed("Read it again"))
        runCurrent()
        assertEquals(listOf(EndReason.FINISHED, EndReason.FINISHED), engine.view.value.records.map { it.end })
    }

    // "Stop. Kestrel, …" while Kestrel's own request asks (review of plan 7D's Task 3, M1): the view shows the request
    // while it runs, so that the voice stops it first; the stop withdraws its question, and the command after it runs as
    // the conversation's next command once the request has ended.
    @Test
    fun aStopAndACommandWhileKestrelsOwnRequestAsksStopTheRequestAndRunTheCommand() = scope.runTest {
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        engine.submit(input(InputChannel.TEXT, InputIntent.DeleteHistory))
        runCurrent()
        assertTrue(engine.view.value.ownRequest)
        assertEquals(QuestionKind.DELETE_HISTORY, engine.view.value.asking)

        engine.submit(input(InputChannel.TEXT, InputIntent.Stop))
        engine.submit(typed("Read it again"))
        runCurrent()

        assertFalse(engine.view.value.ownRequest)
        assertEquals(EndReason.CANCELLED, engine.outcome(2)!!.report.end)
        assertTrue(archive.rows.isNotEmpty())
        assertEquals(listOf("Read my latest SMS", "Read it again"), engine.view.value.records.map { it.request })
        assertEquals(listOf(EndReason.FINISHED, EndReason.FINISHED), engine.view.value.records.map { it.end })
    }

    // Spec 11.10: a correction by voice is acknowledged by voice; a typed one only on the bar, whatever the talk-back setting.
    @Test
    fun aSpokenCorrectionGetsASpokenGotItAndATypedOneOnlyAShownOne() = scope.runTest {
        for (channel in InputChannel.entries) {
            voice.shown.clear()
            text.shown.clear()
            val engine = engine(environment(say("Looking."), listSms, finish(1)))
            engine.restore()
            var steered = false
            val steer: suspend (ChannelOutput) -> Unit = {
                if (it == ChannelOutput.Said("Looking.") && !steered) {
                    steered = true
                    engine.submit(input(channel, InputIntent.Command("Only from Ana")))
                }
            }
            voice.onShow = steer
            text.onShow = steer

            engine.submit(input(channel, InputIntent.Command("Read my latest SMS")))
            runCurrent()

            assertTrue("$channel", steered)
            val got = (voice.shown + text.shown).filter { it == ChannelOutput.Said(ConversationTexts.GOT_IT) || it is ChannelOutput.Shown }
            val expected = if (channel == InputChannel.VOICE) ChannelOutput.Said(ConversationTexts.GOT_IT) else ChannelOutput.Shown(ConversationTexts.GOT_IT)
            assertEquals("$channel", setOf<ChannelOutput>(expected), got.toSet())
            assertEquals("$channel", listOf(ConversationTexts.GOT_IT), (if (channel == InputChannel.VOICE) voice else text).texts().filter { it == ConversationTexts.GOT_IT })
            assertFalse("$channel", channel == InputChannel.TEXT && ChannelOutput.Said(ConversationTexts.GOT_IT, typedCopy = true) in voice.shown)
            engine.endQuietTime()
            runCurrent()
        }
    }

    // A message that comes after the round gave its final words, here while its skill offer's report is shown, is named
    // as too late at once; the record keeps it so, and no "Got it." says that a round will take it.
    @Test
    fun aSteerAfterTheGoalsFinalWordsIsNamedTooLateAtOnce() = scope.runTest {
        val start = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { button("Open", 300) }
        val opened = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { text("Opened", 300) }
        val tap = ScriptedModel.call("tap", "Open", null, null, "reason" to "open it", "category" to "reading")
        val done = ScriptedModel.call(
            "finish", null, null, null,
            "summary" to "Opened.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Opened"))), "signature" to "fixtures.open.button",
        )
        val environment = FakeGoalEnvironment(listOf(tap, done), first = start).apply {
            screen.onTap("Open", opened)
            guidance.routineWrites.signatures["fixtures.open.button"] = 1
            guidance.learning.offer = SuggestionRef.SkillOffer("o1")
        }
        // The owner says no to the skill offer, which a spoken command's turn asks.
        voice.answers += ChannelAnswer.No
        val engine = engine(environment)
        var steered = false
        voice.onShow = {
            if (it is ChannelOutput.Said && it.text.startsWith("Ended finished") && !steered) {
                steered = true
                engine.submit(typed("Now send it to Ana"))
            }
        }
        engine.restore()

        engine.submit(spoken("Open it"))
        runCurrent()

        assertTrue(steered)
        assertTrue(text.shown.contains(ChannelOutput.Said(ConversationTexts.cameTooLate(SteeringMessage.of("Now send it to Ana", InputChannel.TEXT)))))
        assertFalse(text.shown.contains(ChannelOutput.Shown(ConversationTexts.GOT_IT)))
        val record = engine.view.value.records.single()
        assertEquals(RecordLine(LineKind.OWNER_TOO_LATE, "Now send it to Ana", InputChannel.TEXT), record.lines.single { it.kind.owners })
        assertEquals(EndReason.FINISHED, record.end)
        assertNull(engine.view.value.goal)
        assertEquals(1, environment.starts.size)
        assertTrue(store.open()!!.steering.isEmpty())
    }

    // The quiet time is a deadline on the clock that counts the phone's sleep, which no coroutine's delay counts: a command
    // after the night finds the old conversation closed.
    @Test
    fun theQuietTimeEndsByTheClockThatCountsSleep() = scope.runTest {
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val first = engine.view.value.id!!

        clock.sleep(8 * 60 * 60_000L)
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        assertNotEquals(first, engine.view.value.id)
        assertEquals(1, engine.view.value.records.size)
        assertEquals(listOf(first), store.list().map { it.id })
    }

    // A held goal's 30 minutes are a deadline on the same clock: a signal after them ends the goal with its partial report.
    @Test
    fun aHeldGoalEndsAfterItsThirtyMinutesByTheClockThatCountsSleep() = scope.runTest {
        text.onShow = { if (it == ChannelOutput.Said("On it.")) awaitCancellation() }
        val engine = engine(environment(say("On it."), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        engine.touched()
        runCurrent()
        assertEquals(GoalPhase.INTERRUPTED, engine.view.value.goal)

        clock.sleep(31 * 60_000L)
        engine.signal(PhoneSignal.UNLOCKED)
        runCurrent()

        assertNull(engine.view.value.goal)
        val record = engine.view.value.records.single()
        assertEquals(EndReason.PAUSED_TOO_LONG, record.end)
        assertEquals(ChannelOutput.Report(1, record.answer!!, TaskOutcome.STOPPED), text.shown.last())
    }

    @Test
    fun stopEndsAnActingGoalWithItsReport() = scope.runTest {
        text.onShow = { if (it == ChannelOutput.Said("On it.")) awaitCancellation() }
        val environment = environment(say("On it."), listSms, finish(1))
        val engine = engine(environment)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        engine.submit(input(InputChannel.TEXT, InputIntent.Stop))
        runCurrent()

        assertNull(engine.view.value.goal)
        val record = engine.view.value.records.single()
        assertEquals(EndReason.CANCELLED, record.end)
        assertEquals(ChannelOutput.Report(1, record.answer!!, TaskOutcome.STOPPED), text.shown.last())
        assertEquals(1, environment.model.requests.size)
        assertEquals(EndReason.CANCELLED, store.open()!!.records.single().end)
    }

    // A lock pauses the round at its gate; the unlock asks "Continue the task?", and a yes lets the same round go on. The
    // step that met the gate did nothing, so the model asks for the SMS again.
    @Test
    fun aLockPausesTheGoalAndAfterTheUnlockAYesLetsItGoOn() = scope.runTest {
        val speaking = CompletableDeferred<Unit>()
        text.onShow = { if (it == ChannelOutput.Said("On it.")) speaking.await() }
        val environment = environment(say("On it."), listSms, listSms, finish(3))
        val engine = engine(environment)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        engine.signal(PhoneSignal.LOCKED)
        speaking.complete(Unit)
        runCurrent()
        assertEquals(GoalPhase.PAUSED, engine.view.value.goal)
        assertTrue(engine.view.value.records.single().data.isEmpty())

        engine.signal(PhoneSignal.UNLOCKED)
        runCurrent()
        assertEquals(QuestionKind.CONTINUE_GOAL, text.asked.last().kind)

        engine.submit(input(InputChannel.TEXT, InputIntent.Answer(ChannelAnswer.Yes)))
        runCurrent()
        assertNull(engine.view.value.goal)
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
        assertEquals(1, environment.starts.size)
    }

    // Spec 8.4: a short unlock releases the report while the lock screen's sentence still plays, and the next lock comes first.
    @Test
    fun aReportWhoseTurnComesOnALockedPhoneWaitsForTheNextUnlock() = scope.runTest {
        val sentence = CompletableDeferred<Unit>()
        voice.onShow = { if (it is ChannelOutput.WhileLocked) sentence.await() }
        val reports = { voice.shown.filterIsInstance<ChannelOutput.Report>() }
        val engine = engine(environment(listSms, listSms, finish(2)).apply { beforeCall = { if (it == 1) awaitCancellation() } })
        engine.restore()
        engine.submit(spoken("Read my latest SMS"))
        runCurrent()
        engine.signal(PhoneSignal.LOCKED)
        engine.submit(input(InputChannel.VOICE, InputIntent.Stop))
        runCurrent()
        assertEquals(EndReason.CANCELLED, engine.view.value.records.single().end)

        engine.signal(PhoneSignal.UNLOCKED)
        runCurrent()
        engine.signal(PhoneSignal.LOCKED)
        runCurrent()
        sentence.complete(Unit)
        runCurrent()
        assertTrue("the report started on a locked phone", reports().isEmpty())
        assertTrue(engine.view.value.keptForOwner)

        engine.signal(PhoneSignal.UNLOCKED)
        runCurrent()
        assertEquals(1, reports().size)
        assertFalse(engine.view.value.keptForOwner)
    }

    // Plan 7E: a lock pauses the goal while the step that its gate let through still runs, here while Kestrel speaks. The
    // step may still act, so the round keeps the screen's turn and no instant command starts beside it; once the step has
    // ended, the round's next gate is a wait for the owner, and the turn goes. The round takes it again before it acts.
    @Test
    fun aPauseDuringAStepLetsGoOfTheTurnOnceTheStepHasEndedAndTheRoundTakesItAgainBeforeItActs() = scope.runTest {
        val speaking = CompletableDeferred<Unit>()
        text.onShow = { if (it == ChannelOutput.Said("On it.")) speaking.await() }
        val screen = FakeScreenTurn()
        val environment = environment(say("On it."), listSms, listSms, finish(3))
        val engine = engine(environment, screen = screen)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertTrue(screen.holds)

        engine.signal(PhoneSignal.LOCKED)
        runCurrent()
        assertEquals(GoalPhase.PAUSED, engine.view.value.goal)
        assertTrue(screen.holds)
        val takes = screen.takes
        speaking.complete(Unit)
        runCurrent()
        assertFalse(screen.holds)
        assertEquals(takes, screen.takes)
        assertTrue(engine.view.value.records.single().data.isEmpty())

        engine.signal(PhoneSignal.UNLOCKED)
        runCurrent()
        engine.submit(input(InputChannel.TEXT, InputIntent.Answer(ChannelAnswer.Yes)))
        runCurrent()
        assertTrue(screen.takes > takes)
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
        assertFalse(screen.holds)
    }

    // Plan 7D's re-review, R5-1: a lock pauses the goal while its round waits inside a model call, with the screen's turn
    // held. No step can act then, so the engine has the round let go of the turn at once, and the owner's instant commands
    // work during the pause, before the model answers.
    @Test
    fun aPauseDuringAModelCallLetsGoOfTheTurnAtOnce() = scope.runTest {
        val answering = CompletableDeferred<Unit>()
        val screen = FakeScreenTurn()
        val environment = environment(listSms, listSms, finish(2)).apply { beforeCall = { if (it == 1) answering.await() } }
        val engine = engine(environment, screen = screen)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertTrue(screen.holds)

        engine.signal(PhoneSignal.LOCKED)
        runCurrent()

        assertEquals(GoalPhase.PAUSED, engine.view.value.goal)
        assertFalse(screen.holds)
        answering.complete(Unit)
        runCurrent()
        assertFalse(screen.holds)
        assertTrue(engine.view.value.records.single().data.isEmpty())
    }

    // Plan 7E: while the goal's round waits behind the owner's instant command, the view says so, for the goal
    // notification, because the bar belongs to the command then; once the round has the turn, it no longer does.
    @Test
    fun theViewSaysWhileTheRoundWaitsBehindTheOwnersCommand() = scope.runTest {
        val screen = FakeScreenTurn()
        val command = CompletableDeferred<Unit>()
        screen.command = command
        val engine = engine(environment(listSms, finish(1)), screen = screen)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(GoalPhase.ACTING, engine.view.value.goal)
        assertTrue(engine.view.value.waitsBehindCommand)

        command.complete(Unit)
        runCurrent()
        assertFalse(engine.view.value.waitsBehindCommand)
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
    }

    // A save that fails is reported; the view still shows the step, and the next step saves the conversation again.
    @Test
    fun aFailedSaveStillShowsTheStepAndTheNextStepSavesAgain() = scope.runTest {
        val engine = engine(environment(listSms, finish(1)), report = { _, error -> failures += error })
        engine.restore()
        archive.failures["write"] = IOException("The disk is full")

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
        assertTrue(failures.isNotEmpty() && failures.all { it is IOException })

        archive.failures.clear()
        engine.signal(PhoneSignal.UNLOCKED)
        runCurrent()
        assertEquals(EndReason.FINISHED, ArchivedConversationStore(archive, backgroundScope) {}.open()!!.records.single().end)
    }

    // An effect that fails still gives the machine the end that it waits for: here a held goal whose record is missing.
    @Test
    fun aGoalWhoseResumeFailsEndsAsAnError() = scope.runTest {
        val now = ManualConversationClock.BASE
        val record = CommandRecord(1, now - 60_000, InputChannel.VOICE, "Archive my newsletters")
        store.save(
            ConversationSnapshot(
                ConversationId("0123456789abcdef0123456789abcdef"), now - 60_000, now - 30_000, open = true, testMode = false,
                records = listOf(record), goal = GoalState(2, GoalPhase.ACTING, now - 30_000),
            ),
        )
        val environment = environment()
        val engine = engine(environment, ArchivedConversationStore(archive, backgroundScope) {}, report = { _, error -> failures += error })
        assertEquals(RestoreResult.GOAL_HELD, engine.restore())
        runCurrent()

        engine.submit(input(InputChannel.VOICE, InputIntent.Answer(ChannelAnswer.Yes)))
        runCurrent()

        assertNull(engine.view.value.goal)
        assertTrue(failures.single() is IllegalStateException)
        assertEquals(ChannelOutput.Report(1, ConversationTexts.COULD_NOT, TaskOutcome.COULD_NOT), voice.shown.last())
        assertEquals(EndReason.KESTREL_ERROR, engine.outcome(1)!!.report.end)
        assertTrue(environment.starts.isEmpty())
    }

    @Test
    fun theViewShowsTheSafetyPagesTestModeWhileNoConversationIsOpen() = scope.runTest {
        val engine = engine(environment())
        engine.restore()
        runCurrent()

        assertNull(engine.view.value.id)
        assertFalse(engine.view.value.testMode)
    }

    // The store's writes run beside the engine's loop: while a save waits for the store, the loop shows the step and takes
    // the owner's "stop".
    @Test
    fun aSaveThatWaitsForTheStoreHoldsUpNoInput() = scope.runTest {
        val gated = GatedStore(store)
        val engine = engine(environment(listSms, finish(1)), gated)
        engine.restore()
        val gate = CompletableDeferred<Unit>()
        gated.gate = gate

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(GoalPhase.ACTING, engine.view.value.goal)

        engine.submit(input(InputChannel.TEXT, InputIntent.Stop))
        runCurrent()
        assertNull(engine.view.value.goal)
        assertEquals(EndReason.CANCELLED, engine.view.value.records.single().end)

        gate.complete(Unit)
        runCurrent()
        assertEquals(EndReason.CANCELLED, store.open()!!.records.single().end)
    }

    // A switch that the store could not make ends as Kestrel's error with its words, also for the hooks' outcome, and the
    // conversation stays closed.
    @Test
    fun aSwitchThatTheStoreCannotMakeEndsAsAnError() = scope.runTest {
        val failing = object : ConversationStore by store {
            override suspend fun reopen(id: ConversationId, closing: ConversationSnapshot?, nowWall: Long, testMode: Boolean): ConversationSnapshot? =
                throw IOException("The disk is full")
        }
        val engine = engine(environment(listSms, finish(1)), failing, report = { _, error -> failures += error })
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val past = engine.view.value.id!!
        engine.endQuietTime()
        runCurrent()

        engine.submit(input(InputChannel.TEXT, InputIntent.ContinueConversation(past)))
        runCurrent()

        val outcome = engine.outcome(engine.view.value.command)!!
        assertEquals(EndReason.KESTREL_ERROR, outcome.report.end)
        assertEquals(ConversationTexts.COULD_NOT, outcome.answer)
        assertEquals(ChannelOutput.Report(engine.view.value.command, ConversationTexts.COULD_NOT), text.shown.last())
        assertTrue(failures.single() is IOException)
        assertNull(engine.view.value.id)
    }

    // Keeps back what is dispatched while [holding] until [release], so that a test can run other work before it; delays go
    // to [inner].
    @OptIn(InternalCoroutinesApi::class)
    private class HeldDispatcher(private val inner: CoroutineDispatcher) : CoroutineDispatcher(), Delay by inner as Delay {
        var holding = false
        private val held = mutableListOf<Pair<CoroutineContext, Runnable>>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (holding) held += context to block else inner.dispatch(context, block)
        }

        fun release() {
            held.forEach { (context, block) -> inner.dispatch(context, block) }
            held.clear()
        }
    }

    // Holds every timer of kind [kind], newest last in [held], with the length that the machine gave it; the others run
    // their own length.
    private class HoldingSource(private val kind: Timer) : TimerSource {
        class Held(val millis: Long, val ended: CompletableDeferred<Unit>)

        val held = mutableListOf<Held>()

        override fun start(timer: Timer, millis: Long): TimerEnd {
            if (timer != kind) return TimerEnd.After(millis)
            val one = Held(millis, CompletableDeferred())
            held += one
            return TimerEnd.Held(one.ended)
        }
    }

    // A store whose saves wait for [gate], whose switches wait for [reopenGate] and whose deletion waits for [deleting],
    // while they are set; [calls] names each save and deletion once it is done.
    private class GatedStore(private val inner: ConversationStore) : ConversationStore by inner {
        var gate: CompletableDeferred<Unit>? = null
        var reopenGate: CompletableDeferred<Unit>? = null
        var deleting: CompletableDeferred<Unit>? = null
        val calls = mutableListOf<String>()

        override suspend fun reopen(id: ConversationId, closing: ConversationSnapshot?, nowWall: Long, testMode: Boolean): ConversationSnapshot? {
            reopenGate?.await()
            return inner.reopen(id, closing, nowWall, testMode)
        }

        override suspend fun save(snapshot: ConversationSnapshot) {
            gate?.await()
            inner.save(snapshot)
            calls += "save"
        }

        override suspend fun deleteAll() {
            deleting?.await()
            inner.deleteAll()
            calls += "deleteAll"
        }
    }

    // A steer with a one-time code that comes in the goal's last step is named in the final words in its record's form only:
    // neither the record, the archive's payload nor the search of past conversations holds the code (review of plan 7B:
    // C1).
    @Test
    fun aLateSteerWithAOneTimeCodeLeavesTheCodeNowhere() = scope.runTest {
        val environment = environment(listSms, finish(1))
        val engine = engine(environment)
        environment.afterCall = { calls -> if (calls == 2) engine.submit(typed("The code is 482913")) }
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        val id = engine.view.value.id!!
        val record = engine.view.value.records.single()
        assertTrue(record.answer!!.contains("a one-time code"))
        assertFalse(record.answer!!.contains("482913"))
        assertTrue(record.lines.none { "482913" in it.text })
        assertFalse("482913" in archive.payload(id.value))
        val found = HistorySearch(store, { 30 }, clock).search(HistoryQuery("latest SMS")).matches.single()
        assertFalse(found.answer!!.contains("482913"))
        assertFalse("482913" in engine.outcome(1)!!.answer!!)
    }

    // "Stop" that overtakes a touch ends the goal as cancelled, and the steering that waited is named in the final words, in
    // its record's form (review of plan 7B: I1 and C1).
    @Test
    fun aStopThatOvertakesATouchEndsTheGoalAsCancelledAndNamesTheWaitingSteer() = scope.runTest {
        text.onShow = { if (it == ChannelOutput.Said("On it.")) awaitCancellation() }
        val engine = engine(environment(say("On it."), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        engine.submit(typed("The code is 482913"))
        runCurrent()
        val id = engine.view.value.id!!

        engine.touched()
        engine.submit(input(InputChannel.TEXT, InputIntent.Stop))
        runCurrent()

        assertNull(engine.view.value.goal)
        val record = engine.view.value.records.single()
        assertEquals(EndReason.CANCELLED, record.end)
        assertTrue(record.answer!!.contains("a one-time code"))
        assertFalse("482913" in archive.payload(id.value))
        assertEquals(EndReason.CANCELLED, engine.outcome(1)!!.report.end)
    }

    // The call backstop that comes while a touch interrupts the round still ends the goal, and its end keeps the backstop's
    // sentence (review of plan 7B: n1).
    @Test
    fun theCallBackstopEndsATouchedGoalWithItsSentence() = scope.runTest {
        text.onShow = { if (it == ChannelOutput.Said("On it.")) awaitCancellation() }
        val engine = engine(environment(say("On it."), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        engine.touched()
        engine.signal(PhoneSignal.AGENT_CALL)
        runCurrent()

        assertNull(engine.view.value.goal)
        val record = engine.view.value.records.single()
        assertEquals(EndReason.CANCELLED, record.end)
        assertTrue(record.answer!!.startsWith(ConversationTexts.CALL_STARTED))
    }

    // A "stop" while the store switches to a past conversation cancels the switch: the conversation that was open stays
    // open, and the past one is kept as it was (review of plan 7B: M3).
    @Test
    fun aStopWhileTheStoreSwitchesKeepsTheOpenConversation() = scope.runTest {
        val gated = GatedStore(store)
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)), gated)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val past = engine.view.value.id!!
        engine.endQuietTime()
        runCurrent()
        engine.submit(typed("Read it again"))
        runCurrent()
        val current = engine.view.value.id!!
        val gate = CompletableDeferred<Unit>()
        gated.reopenGate = gate

        engine.submit(input(InputChannel.TEXT, InputIntent.ContinueConversation(past)))
        runCurrent()
        engine.submit(input(InputChannel.TEXT, InputIntent.Stop))
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(current, engine.view.value.id)
        assertEquals(current, store.open()!!.id)
        val kept = store.get(past)!!
        assertFalse(kept.open)
        assertNull(kept.continuedAtWall)
        assertEquals(EndReason.CANCELLED, engine.outcome(engine.view.value.command)!!.report.end)
    }

    // A change of test mode while "Remember that …" asks waits for the request: the conversation closes with the record's
    // end, and the next command runs in a new conversation under the new test mode.
    @Test
    fun aChangeOfTestModeWaitsForAMemoryRequestAndClosesAfterItsEnd() = scope.runTest {
        val engine = engine(environment(listSms, finish(1)))
        engine.restore()
        engine.submit(input(InputChannel.TEXT, InputIntent.Remember("the gate code", "4321")))
        runCurrent()
        val id = engine.view.value.id!!
        assertEquals(QuestionKind.MEMORY, text.asked.last().kind)

        testMode.value = true
        runCurrent()
        assertEquals(id, engine.view.value.id)

        engine.submit(input(InputChannel.TEXT, InputIntent.Answer(ChannelAnswer.Yes)))
        runCurrent()
        assertNull(engine.view.value.id)
        val record = store.get(id)!!.records.single()
        assertEquals(EndReason.FINISHED, record.end)
        assertEquals(ConversationTexts.REMEMBERED, record.answer)

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertTrue(engine.view.value.testMode)
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
    }

    // The screen comes on after a sleep: the view shows at once that the quiet time ended, for the bar and the notification.
    @Test
    fun theScreenComingOnShowsAQuietTimeThatEndedInTheSleep() = scope.runTest {
        val engine = engine(environment(listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertNotNull(engine.view.value.id)

        clock.sleep(10 * 60_000L)
        engine.signal(PhoneSignal.SCREEN_ON)
        runCurrent()

        assertNull(engine.view.value.id)
        assertEquals(QuietClock.Off, engine.view.value.quiet)
    }

    // "Continue the conversation about X" reads the store only after every write queued before it: here the close of the
    // conversation that it looks for, which waits for the store.
    @Test
    fun theSearchForAPastConversationWaitsForTheWritesBeforeIt() = scope.runTest {
        val gated = GatedStore(store)
        val engine = engine(environment(listSms, finish(1)), gated)
        engine.restore()
        engine.submit(spoken("Read my latest SMS"))
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        gated.gate = gate

        engine.endQuietTime()
        engine.submit(input(InputChannel.VOICE, InputIntent.ContinuePast("latest SMS")))
        runCurrent()
        assertTrue(voice.asked.none { it.kind == QuestionKind.SWITCH })

        gate.complete(Unit)
        runCurrent()
        assertEquals(QuestionKind.SWITCH, voice.asked.last().kind)
    }

    // "Delete history" deletes only after every write queued before it, so that a save that waited is deleted too.
    @Test
    fun deleteHistoryWaitsForTheWritesBeforeIt() = scope.runTest {
        text.answers += ChannelAnswer.Yes
        val gated = GatedStore(store)
        val engine = engine(environment(listSms, finish(1)), gated)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        gated.gate = gate

        engine.endQuietTime()
        engine.submit(input(InputChannel.TEXT, InputIntent.DeleteHistory))
        runCurrent()
        assertFalse("deleteAll" in gated.calls)

        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("save", "deleteAll"), gated.calls.takeLast(2))
        assertTrue(archive.rows.isEmpty())
    }

    // Plan 7F: a Continue tapped on a hand-over's card is the owner's act of the moment of his tap, as a spoken "Kestrel,
    // continue" is: the round that goes on names the tap's number at its next screen turn. So it may cancel an instant
    // command that the owner started before his tap, and waits for one that he started after it (plan 7D's ScreenTurns:
    // `after > since`).
    @Test
    fun aContinueTappedOnAHandOversCardNamesTheTapsOwnNumber() = scope.runTest {
        val environment = FakeGoalEnvironment(listOf(listSms, listSms, finish(1))).apply {
            data.answer("list_sms", DataResult.NeedsAccess(AccessKind.NOTIFICATIONS), sms)
        }
        text.handOverEnds += HandOverEnd.CONTINUED
        // A command that the owner started before his tap holds the screen since the newest number then.
        var before = 0L
        var tap = 0L
        text.taps = {
            before = inputs
            (++inputs).also { tap = it }
        }
        val afters = mutableListOf<Long?>()
        val engine = engine(environment, screen = FakeScreenTurn { after -> afters += after; false })
        engine.restore()
        val command = typed("Read my latest SMS")
        engine.submit(command)
        runCurrent()

        assertEquals(1, text.handOvers.size)
        assertEquals(listOf(command.id, tap), afters.filterNotNull())
        val after = afters.filterNotNull().last()
        // Newer than the command that started before the tap: the round may cancel it.
        assertTrue(after > before)
        // Not newer than one that starts after the tap, which holds the screen since the tap's number or a later one: the
        // round waits for it.
        assertFalse(after > tap)
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
    }

    // Plan 7G's hook expire-typed: the quiet time ends only for an open conversation that the check accepts, checked on the
    // loop; without one, or when the check refuses, nothing changes.
    @Test
    fun theQuietTimeEndsOnlyForAnOpenConversationThatTheCheckAccepts() = scope.runTest {
        val engine = engine(environment(listSms, finish(1)))
        engine.restore()
        assertFalse(engine.endQuietTimeIf { true })
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val open = engine.view.value.id!!
        val seen = mutableListOf<ConversationId>()

        assertFalse(engine.endQuietTimeIf { seen += it; false })
        runCurrent()
        assertEquals(open, engine.view.value.id)
        assertTrue(engine.endQuietTimeIf { seen += it; true })
        runCurrent()
        assertNull(engine.view.value.id)
        assertEquals(listOf(open, open), seen)
    }

    // Plan 7G's hook stop-typed: a "stop" reaches only an open goal whose conversation the check accepts, checked on the
    // loop; without a goal, or when the check refuses, the goal goes on.
    @Test
    fun aStopReachesOnlyAnOpenGoalWhoseConversationTheCheckAccepts() = scope.runTest {
        val engine = engine(environment(ScriptedModel.call("ask_user", null, null, null, "question" to "Which one?"), fail))
        engine.restore()
        assertFalse(engine.stopIf(input(InputChannel.TEXT, InputIntent.Stop)) { true })
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertEquals(GoalPhase.ASKING, engine.view.value.goal)
        val open = engine.view.value.id!!
        val seen = mutableListOf<ConversationId?>()

        assertFalse(engine.stopIf(input(InputChannel.TEXT, InputIntent.Stop)) { seen += it; false })
        runCurrent()
        assertEquals(GoalPhase.ASKING, engine.view.value.goal)
        assertTrue(engine.stopIf(input(InputChannel.TEXT, InputIntent.Stop)) { seen += it; true })
        runCurrent()
        assertNull(engine.view.value.goal)
        assertEquals(EndReason.CANCELLED, engine.view.value.records.single().end)
        assertEquals(listOf(open, open), seen)
        assertFalse(engine.stopIf(input(InputChannel.TEXT, InputIntent.Stop)) { true })
    }

    // Plan 7G's hook stop-typed ends Kestrel's own request too, as the owner's "stop" does: a switch whose question is open
    // gets the stop only when the check accepts where it runs, the open conversation, or null while none is open; the stop
    // cancels the request and takes its question away, and the conversation stays as it was.
    @Test
    fun aStopReachesKestrelsOwnRequestOnlyWhenTheCheckAcceptsWhereItRuns() = scope.runTest {
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        engine.endQuietTime()
        runCurrent()
        engine.submit(typed("Read it again"))
        runCurrent()
        val open = engine.view.value.id!!
        val seen = mutableListOf<ConversationId?>()

        engine.submit(input(InputChannel.VOICE, InputIntent.ContinuePast("latest SMS")))
        runCurrent()
        assertEquals(QuestionKind.SWITCH, engine.view.value.asking)
        assertFalse(engine.stopIf(input(InputChannel.TEXT, InputIntent.Stop)) { seen += it; false })
        runCurrent()
        assertTrue(engine.view.value.ownRequest)
        assertEquals(QuestionKind.SWITCH, engine.view.value.asking)
        assertTrue(engine.stopIf(input(InputChannel.TEXT, InputIntent.Stop)) { seen += it; true })
        runCurrent()
        assertFalse(engine.view.value.ownRequest)
        assertNull(engine.view.value.asking)
        assertEquals(open, engine.view.value.id)

        engine.endQuietTime()
        runCurrent()
        assertNull(engine.view.value.id)
        engine.submit(input(InputChannel.VOICE, InputIntent.ContinuePast("latest SMS")))
        runCurrent()
        assertEquals(QuestionKind.SWITCH, engine.view.value.asking)
        assertTrue(engine.stopIf(input(InputChannel.TEXT, InputIntent.Stop)) { seen += it; true })
        runCurrent()
        assertFalse(engine.view.value.ownRequest)
        assertNull(engine.view.value.asking)
        assertNull(engine.view.value.id)
        assertEquals(listOf(open, open, null), seen)
        assertFalse(engine.stopIf(input(InputChannel.TEXT, InputIntent.Stop)) { true })
    }

    // Design 9.5 of sub-project 7: a past conversation is deleted, or all of them, and never the open one.
    @Test
    fun aPastConversationIsDeletedFromTheListButTheOpenOneIsNot() = scope.runTest {
        val engine = engine(environment(listSms, finish(1), listSms, finish(1), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val first = engine.view.value.id!!
        advanceTimeBy(61_000)
        runCurrent()
        engine.submit(typed("Read my latest SMS again"))
        runCurrent()
        val second = engine.view.value.id!!
        advanceTimeBy(61_000)
        runCurrent()
        engine.submit(typed("And once more"))
        runCurrent()
        val open = engine.view.value.id!!

        assertEquals(PastDeletion.OPEN, engine.deletePast(open))
        assertEquals(PastDeletion.DELETED, engine.deletePast(first))
        assertEquals(listOf(second), store.list().map { it.id })
        assertEquals(PastDeletion.DELETED, engine.deleteAllPast())
        assertTrue(store.list().isEmpty())
        assertEquals(open, store.open()!!.id)
        assertEquals(open, engine.view.value.id)
    }

    // Plan 7G: the device tests hold a timer through the engine's timer source, so that no check races it. A held timer
    // outlasts its deadline and ends only when its source ends it, through the machine's own path; its source gets the
    // machine's length.
    @Test
    fun aHeldTimerOutlastsItsDeadlineAndEndsWhenItsSourceEndsIt() = scope.runTest {
        val timers = HoldingSource(Timer.QUIET)
        val engine = engine(environment(listSms, finish(1)), timers = timers)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val held = timers.held.last()
        assertEquals(60_000L, held.millis)

        advanceTimeBy(10 * 60_000)
        runCurrent()
        assertNotNull(engine.view.value.id)

        held.ended.complete(Unit)
        runCurrent()
        assertNull(engine.view.value.id)
    }

    // The end of a held timer that the machine has since started again changes nothing; the newest one ends the time.
    @Test
    fun theEndOfAnOlderHeldTimerChangesNothing() = scope.runTest {
        val timers = HoldingSource(Timer.QUIET)
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)), timers = timers)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val older = timers.held.last()
        engine.submit(typed("Read it again"))
        runCurrent()
        val newer = timers.held.last()
        assertNotEquals(older, newer)

        older.ended.complete(Unit)
        runCurrent()
        assertNotNull(engine.view.value.id)

        newer.ended.complete(Unit)
        runCurrent()
        assertNull(engine.view.value.id)
    }

    // Review N2 and R4 of plan 7F: "Delete all" waits for the index of past conversations beside the engine's inbox, so the
    // conversation goes on meanwhile, and the open conversation stays.
    @Test
    fun theConversationGoesOnWhileDeleteAllWaitsForTheIndex() = scope.runTest {
        val gate = CompletableDeferred<Unit>()
        archive.readShardsGate = gate
        val engine = engine(environment(listSms, finish(1)))
        engine.restore()
        val deleting = async { engine.deleteAllPast() }
        runCurrent()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        assertFalse(deleting.isCompleted)
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
        val open = engine.view.value.id!!

        gate.complete(Unit)
        runCurrent()
        assertEquals(PastDeletion.DELETED, deleting.await())
        assertEquals(open, store.open()!!.id)
        assertEquals(open, engine.view.value.id)
    }

    // Review B-M4 of plan 7F: the engine says that "Delete all" runs, so that the settings page shows it also after the owner
    // left it and came back, and a second ask while it runs waits for it and deletes nothing again.
    @Test
    fun aSecondDeleteAllWhileOneRunsWaitsForItAndTheEngineSaysThatItRuns() = scope.runTest {
        val gate = CompletableDeferred<Unit>()
        archive.readShardsGate = gate
        val engine = engine(environment())
        engine.restore()
        assertEquals(AllPastDeletion.Idle, engine.allPastDeletion.value)
        val first = async { engine.deleteAllPast() }
        runCurrent()
        assertEquals(AllPastDeletion.Running, engine.allPastDeletion.value)
        val second = async { engine.deleteAllPast() }
        runCurrent()

        gate.complete(Unit)
        runCurrent()
        assertEquals(PastDeletion.DELETED, first.await())
        assertEquals(PastDeletion.DELETED, second.await())
        assertEquals(1, archive.calls.count { it == "deleteClosed" })
        assertEquals(AllPastDeletion.Ended(PastDeletion.DELETED), engine.allPastDeletion.value)
    }

    // Design 9.5 of sub-project 7 and plan 7F's review M1: "Delete all" keeps every conversation that is open at some
    // moment between the owner's ask and its transaction: the one that was open when he asked, and one that he started
    // after it, also when both close while the deletion waits for the index; it deletes the others.
    @Test
    fun deleteAllKeepsEveryConversationThatWasOpenBeforeItsTransactionAlsoWhenItClosedMeanwhile() = scope.runTest {
        val gate = CompletableDeferred<Unit>()
        archive.readShardsGate = gate
        val engine = engine(environment(listSms, finish(1), listSms, finish(1), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val past = engine.view.value.id!!
        engine.endQuietTime()
        runCurrent()
        engine.submit(typed("Read my latest SMS again"))
        runCurrent()
        val open = engine.view.value.id!!
        val deleting = async { engine.deleteAllPast() }
        runCurrent()
        engine.endQuietTime()
        runCurrent()
        engine.submit(typed("And once more"))
        runCurrent()
        val started = engine.view.value.id!!
        engine.endQuietTime()
        runCurrent()
        assertNull(engine.view.value.id)

        gate.complete(Unit)
        runCurrent()
        assertEquals(PastDeletion.DELETED, deleting.await())
        assertEquals(setOf(open, started), store.list().map { it.id }.toSet())
        assertNull(store.get(past))
    }

    // Plan 7F, Task 3's review M1: the conversation that is open when the owner asks stays, also when it closes before the
    // deletion's coroutine starts, as it can on the app's thread pool.
    @Test
    fun deleteAllKeepsTheConversationThatWasOpenAtTheAskAlsoWhenItClosesBeforeTheDeletionStarts() = scope.runTest {
        val dispatcher = HeldDispatcher(StandardTestDispatcher(testScheduler))
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)), engineScope = CoroutineScope(backgroundScope.coroutineContext + dispatcher))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val past = engine.view.value.id!!
        engine.endQuietTime()
        runCurrent()
        engine.submit(typed("Read my latest SMS again"))
        runCurrent()
        val open = engine.view.value.id!!

        dispatcher.holding = true
        val deleting = async(start = CoroutineStart.UNDISPATCHED) { engine.deleteAllPast() }
        dispatcher.holding = false
        engine.endQuietTime()
        runCurrent()
        assertNull(engine.view.value.id)

        dispatcher.release()
        runCurrent()
        assertEquals(PastDeletion.DELETED, deleting.await())
        assertEquals(listOf(open), store.list().map { it.id })
        assertNull(store.get(past))
    }

    // Plan 7F's review L1: the deletion of the conversation that a running switch opens finds it open and leaves it; without
    // the check, the writer would open it and then delete its open row.
    @Test
    fun deletingTheConversationThatARunningSwitchOpensLeavesIt() = scope.runTest {
        val reopening = CompletableDeferred<Unit>()
        val gated = object : ConversationStore by store {
            override suspend fun reopen(id: ConversationId, closing: ConversationSnapshot?, nowWall: Long, testMode: Boolean): ConversationSnapshot? {
                reopening.await()
                return store.reopen(id, closing, nowWall, testMode)
            }
        }
        val engine = engine(environment(listSms, finish(1)), gated)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val past = engine.view.value.id!!
        engine.endQuietTime()
        runCurrent()

        engine.submit(input(InputChannel.TEXT, InputIntent.ContinueConversation(past)))
        runCurrent()
        val deleting = async { engine.deletePast(past) }
        runCurrent()
        reopening.complete(Unit)
        runCurrent()

        assertEquals(PastDeletion.OPEN, deleting.await())
        assertEquals(past, engine.view.value.id)
        assertEquals(past, store.open()!!.id)
    }
}
