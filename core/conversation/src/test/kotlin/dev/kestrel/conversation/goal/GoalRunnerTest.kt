package dev.kestrel.conversation.goal

import dev.kestrel.agent.AgentPorts
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Interruption
import dev.kestrel.agent.Ledger
import dev.kestrel.agent.TaskCancellation
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.UseRecordings
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.ChecklistItem
import dev.kestrel.agent.goal.CreditLimit
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.goal.HistoryQuery
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.SteerChannel
import dev.kestrel.agent.goal.TraceEntry
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.MemoryTexts
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.RoutineMaker
import dev.kestrel.agent.memory.SkillDrafts
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.OwnerPort
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.agent.prompt.SystemPrompt
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.FakeLog
import dev.kestrel.agent.testing.FakeOwner
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.context.SteeringMessage
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.DataNote
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.RecordRef
import dev.kestrel.conversation.model.RoundEnd
import dev.kestrel.conversation.store.ArchivedConversationStore
import dev.kestrel.conversation.store.ConversationStore
import dev.kestrel.conversation.store.HistorySearch
import dev.kestrel.conversation.store.Searchable
import dev.kestrel.conversation.testing.FakeGoalEnvironment
import dev.kestrel.conversation.testing.FakeScreenTurn
import dev.kestrel.conversation.testing.ManualConversationClock
import dev.kestrel.conversation.testing.MemoryArchive
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import dev.kestrel.safety.Category
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class GoalRunnerTest {
    private class Listener : GoalListener {
        val steps = mutableListOf<Int>()
        val traces = mutableListOf<TraceEntry>()
        val checklists = mutableListOf<Checklist>()
        val allowed = mutableSetOf<Category>()
        val ends = mutableListOf<RoundEnd>()
        var steering = 0
        var touches = 0
        val waits = mutableListOf<Boolean>()
        val fellBack = mutableListOf<ModelChoice.Pinned>()
        var channel = InputChannel.VOICE

        /** Runs as the round's pin comes, before the listener keeps it as a trace. */
        var onPinned: (GuidancePin) -> Unit = {}

        override fun doing(text: String) = Unit

        override fun stepStarted(step: Int) {
            steps += step
        }

        override fun modelFellBack(choice: ModelChoice.Pinned) {
            fellBack += choice
        }

        override suspend fun traced(entry: TraceEntry) {
            traces += entry
        }

        override fun pinned(pin: GuidancePin) {
            onPinned(pin)
            traces += TraceEntry.Pinned(pin)
        }

        override suspend fun event(event: TurnEvent) = Unit

        override fun lastEvents(events: List<TurnEvent>) = Unit

        override suspend fun checklist(checklist: Checklist) {
            checklists += checklist
        }

        override fun allowed(categories: Set<Category>) {
            allowed += categories
        }

        override fun steeringChanged() {
            steering++
        }

        override fun touched() {
            touches++
        }

        override fun waitsBehindCommand(waits: Boolean) {
            this.waits += waits
        }

        override fun replyChannel(): InputChannel = channel

        override fun ended(end: RoundEnd) {
            ends += end
        }
    }

    private val id = ConversationId("0123456789abcdef0123456789abcdef")
    private val sms = DataResult.Ok(listOf(DataLine("sms 1", listOf(DataField("from", "Mila"), DataField("body", "Ambar at 8")))))
    private val listSms = ScriptedModel.call("list_sms", null, null, null, "limit" to 1)
    private val listener = Listener()

    private fun finish(step: Int) = ScriptedModel.call("finish", null, null, null, "summary" to "Mila wrote: Ambar at 8.", "evidence" to listOf(mapOf("step" to step)))

    private fun record(text: String = "Read my latest SMS") = CommandRecord(1, 0, InputChannel.TEXT, text)

    private fun plan(record: CommandRecord, testMode: Boolean = false, stored: suspend () -> Unit = {}, model: ModelChoice = ModelChoice.Auto) = RoundPlan(
        record, emptyList(), record.request, null, testMode, null, GoalLimits(), emptyMap(), RecordRef(id, record.number), ManualConversationClock.BELGRADE,
        waiting = 0, stored = stored, model = model,
    )

    private fun TestScope.runner(
        environment: GoalEnvironment,
        screen: ScreenTurn = FakeScreenTurn { false },
        store: ConversationStore = ArchivedConversationStore(MemoryArchive(), backgroundScope) {},
        report: (String, Throwable) -> Unit = { _, error -> throw error },
        drafts: SkillDrafts = drafts(),
    ): GoalRunner {
        val clock = ManualConversationClock({ testScheduler.currentTime })
        return GoalRunner(environment, screen, HistorySearch(store, { 30 }, clock), clock, report, drafts, UseRecordings(Dispatchers.Unconfined))
    }

    // The drafts' one flight per offer in the test's own scope, whose idle waits for them (plan 8H, review I2), with each draft's own log in
    // [draftLogs] and its failures in [draftFailures].
    private val draftLogs = mutableMapOf<String, FakeLog>()
    private val draftFailures = mutableListOf<Pair<String, Throwable>>()

    private fun TestScope.drafts() = SkillDrafts(this, { taskId -> draftLogs.getOrPut(taskId) { FakeLog() } }, {}) { what, error -> draftFailures += what to error }

    private fun environment(vararg replies: JsonObject) = FakeGoalEnvironment(replies.toList()).apply { data.answer("list_sms", sms) }

    // A goal whose finish offers to save it as a skill, [offer] (plan 8H): a finish with its signature came once before,
    // unless [offer] is null; its finish notes [routes] in the fixtures' app (plan 8E); [after] are the model's replies after
    // the finish, such as a skill's draft.
    private fun offering(offer: SuggestionRef.SkillOffer? = OFFER, routes: List<String> = emptyList(), after: List<JsonObject> = emptyList()): FakeGoalEnvironment {
        val start = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { button("Open", 300) }
        val opened = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { text("Opened", 300) }
        val tap = ScriptedModel.call("tap", "Open", null, null, "reason" to "open it", "category" to "reading")
        val finish = listOf(
            "summary" to "Opened.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Opened"))), "signature" to "fixtures.open.button",
        ) + listOfNotNull(routes.takeIf { it.isNotEmpty() }?.let { notes -> "notes" to notes.map { mapOf("app" to "Kestrel fixtures", "note" to it) } })
        val done = ScriptedModel.call("finish", null, null, null, *finish.toTypedArray())
        return FakeGoalEnvironment(listOf(tap, done) + after, first = start).apply {
            screen.onTap("Open", opened)
            if (offer != null) guidance.routineWrites.signatures["fixtures.open.button"] = 1
            guidance.learning.offer = offer
        }
    }

    // The owner and the guidance of runRound's latest round.
    private val owner = FakeOwner()
    private lateinit var guidance: FakeGuidance

    // One round of a goal that finishes verified after a tap in the fixtures' app, whose route its learning answers with
    // [suggestions] (plan 8E); with [offer], its finish offers to save it as a skill too (plan 8H). The listener's reply
    // channel is [channel], and a [stopped] round is stopped right after its report, as
    // aRoundStoppedAfterItsReportAsksNoSkillOffer stops it. Returns the round's end.
    private suspend fun TestScope.runRound(
        suggestions: List<SuggestionRef>,
        channel: InputChannel,
        stopped: Boolean = false,
        offer: SuggestionRef.SkillOffer? = null,
    ): RoundEnd {
        val environment = offering(offer, routes = listOf("tap \"Open\""))
        environment.guidance.learning.suggestions = suggestions
        guidance = environment.guidance
        listener.channel = channel
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        val round = if (!stopped) {
            environment
        } else {
            Changed(environment) { ready ->
                ready.with(
                    log = object : TaskLog {
                        override suspend fun write(kind: TaskLog.Kind, text: String) {
                            environment.log.write(kind, text)
                            if (kind == TaskLog.Kind.END) goal.cancel(EndReason.CANCELLED)
                        }
                    },
                )
            }
        }

        runner(round).run(this, goal, plan(record()), owner)
        advanceUntilIdle()

        return listener.ends.last()
    }

    // The fake environment, with each round's ports or release changed by [change].
    private class Changed(private val inner: FakeGoalEnvironment, private val change: (RoundSetup.Ready) -> RoundSetup.Ready) : GoalEnvironment by inner {
        override suspend fun prepare(start: RoundStart): RoundSetup = when (val setup = inner.prepare(start)) {
            is RoundSetup.Ready -> change(setup)
            is RoundSetup.Refused -> setup
        }
    }

    private fun RoundSetup.Ready.with(log: TaskLog = ports.log, pin: GuidancePin? = this.pin, release: suspend () -> Unit = this.release) = RoundSetup.Ready(
        AgentPorts(
            ports.screen,
            ports.eyes,
            ports.data,
            ports.owner,
            ports.model,
            ports.apps,
            ports.contacts,
            ports.screenshots,
            log,
            ports.clock,
            ports.goal,
            ports.history,
            ports.guidance,
        ),
        settings, taskId, knownNames, touches, asksAfterReport, pin?.context ?: context, pin, testModeLifted, limits, release,
    )

    // Spec 22.5.2 (plan 8C): a command's first round pins, and the pin goes to its record before the run.
    @Test
    fun theFirstRoundPinsTheCommandAndTracesThePinBeforeItsRun() = runTest {
        val environment = environment(listSms, finish(1))
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)

        runner(environment).run(this, goal, plan(record()), FakeOwner())
        advanceUntilIdle()

        assertEquals(RoundGuidance.PinFirst, environment.starts.single().guidance)
        assertEquals(TraceEntry.Pinned(environment.pin), listener.traces.first())
        assertEquals(1, listener.traces.count { it is TraceEntry.Pinned })
    }

    // A later round of the same command reads the record's pin, and pins nothing new.
    @Test
    fun aLaterRoundReadsItsRecordsPinAndPinsNothingNew() = runTest {
        val environment = environment(listSms, finish(1))
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        val pinned = GuidancePin(CustomizationContext.Owner, listOf("r-earlier"))

        runner(environment).run(this, goal, plan(record().copy(pin = pinned)), FakeOwner())
        advanceUntilIdle()

        assertEquals(RoundGuidance.Pinned(pinned), environment.starts.single().guidance)
        assertTrue(listener.traces.none { it is TraceEntry.Pinned })
    }

    // Spec 22.5.2: the record is the one source of a command's pin, so an environment that names another pin for a later
    // round fails that round before its model is asked.
    @Test
    fun aLaterRoundWhoseEnvironmentNamesAnotherPinFails() = runTest {
        val inner = environment(listSms, finish(1))
        val other = GuidancePin(CustomizationContext.Owner, listOf("r-other"))
        val failures = mutableListOf<Throwable>()
        val pinned = GuidancePin(CustomizationContext.Owner, listOf("r-earlier"))

        runner(Changed(inner) { it.with(pin = other) }, report = { _, error -> failures += error })
            .run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record().copy(pin = pinned)), FakeOwner())
        advanceUntilIdle()

        assertEquals(EndReason.KESTREL_ERROR, listener.ends.single().report.end)
        assertTrue(failures.single() is IllegalStateException)
        assertTrue(inner.model.requests.isEmpty())
    }

    // Spec 22.5.2: a round ends no command, not even a goal that finished: only the conversation does, through
    // commandEnded, once it has stored the end; then the record's pin ends.
    @Test
    fun onlyTheConversationEndsACommandWithItsRecordsPin() = runTest {
        val environment = environment(listSms, finish(1))
        val runner = runner(environment)
        val pinned = GuidancePin(CustomizationContext.Owner, listOf("r1"))

        runner.run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), FakeOwner())
        advanceUntilIdle()
        runner.endHeld(3, record().copy(pin = pinned), emptyList(), EndReason.PAUSED_TOO_LONG, null)
        assertEquals(EndReason.FINISHED, listener.ends.single().report.end)
        assertEquals(emptyList<GuidancePin>(), environment.ended)

        runner.commandEnded(record().copy(pin = pinned))
        runner.commandEnded(record())

        assertEquals(listOf(pinned), environment.ended)
    }

    // A first round's pin that the record could not take ends with the round at once: no later round or resume can read it.
    @Test
    fun aPinThatNeverReachedTheRecordEndsWithItsRound() = runTest {
        val environment = environment(listSms, finish(1))
        val failures = mutableListOf<Throwable>()
        listener.onPinned = { throw IOException("The disk is full") }

        runner(environment, report = { _, error -> failures += error }).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), FakeOwner())
        advanceUntilIdle()

        assertTrue(failures.single() is IOException)
        assertEquals(EndReason.KESTREL_ERROR, listener.ends.single().report.end)
        assertEquals(listOf(environment.pin), environment.ended)
    }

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
    fun aRoundRunsWithTheConversationsTestModeAndTracesItsRecord() = runTest {
        val environment = environment(listSms, finish(1))
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)

        runner(environment).run(this, goal, plan(record("Read my latest SMS and send Ana a message that I'm late"), testMode = true), FakeOwner())
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.FINISHED, end.report.end)
        assertEquals(FakeGoalEnvironment.sentenceOf(end.report), end.answer)
        assertEquals(end.answer, end.reply)
        assertEquals(listOf(1, 2), listener.steps)
        assertTrue(environment.model.requests.first().context.orEmpty().contains("Test mode is on"))
        assertTrue(listener.traces.any { it is TraceEntry.Requested })
        assertTrue(listener.traces.any { it is TraceEntry.Data })
        assertEquals(setOf(Category.SENDING), listener.allowed)
        assertEquals(1, environment.released)
    }

    // Spec 11.7: the kind of the session decides whether a round whose steps are used up gets one closing reply: the owner's
    // does, and an evaluation session's, such as a benchmark's, does not.
    @Test
    fun onlyTheOwnersRoundGetsAClosingReplyAfterItsLastStep() = runTest {
        suspend fun TestScope.end(context: CustomizationContext): EndReason {
            val environment = environment(listSms, finish(1)).apply {
                pin = GuidancePin(context, emptyList())
                limits = GoalLimits(replies = 1)
            }
            runner(environment).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record("Read my latest SMS")), FakeOwner())
            advanceUntilIdle()
            return listener.ends.last().report.end
        }

        assertEquals(EndReason.FINISHED, end(CustomizationContext.Owner))
        assertEquals(EndReason.PAUSED_AT_LIMIT, end(CustomizationContext.Evaluation("0123456789abcdef")))
    }

    // Plan 9B, decisions 6 and 23: a round that its environment readied with test mode lifted runs with it off, whatever the
    // conversation's test mode, and a round that its environment readied with the command's own limits runs with them.
    @Test
    fun aRoundRunsWithTheTestModeAndTheLimitsThatItsEnvironmentReadied() = runTest {
        val environment = environment(listSms, finish(1)).apply {
            testModeLifted = true
            pin = GuidancePin(CustomizationContext.Evaluation("0123456789abcdef"), emptyList())
            limits = GoalLimits(replies = 1, credits = CreditLimit.None)
        }
        val owner = FakeOwner().apply { answers += Answer.No }

        runner(environment).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record("Read my latest SMS"), testMode = true), owner)
        advanceUntilIdle()

        assertFalse(environment.model.requests.first().context.orEmpty().contains("Test mode is on"))
        assertTrue(owner.asked.single().first.startsWith("I've used 1 model replies on this."))
        assertEquals(EndReason.STOPPED_AT_LIMIT, listener.ends.single().report.end)

        val owners = environment(listSms, finish(1))
        val other = FakeOwner()
        runner(owners).run(this, RunningGoal(2, 2, emptyMap(), emptyList(), listener), plan(record("Read my latest SMS"), testMode = true), other)
        advanceUntilIdle()
        assertTrue(owners.model.requests.first().context.orEmpty().contains("Test mode is on"))
        assertTrue(other.asked.isEmpty())
        assertEquals(EndReason.FINISHED, listener.ends.last().report.end)
    }

    // Plan 8B: each round prepares with the conversation's model choice; a pinned model that the environment could not use
    // ran as Auto, and the round tells the conversation which choice fell back; a pin that it could use tells nothing.
    @Test
    fun aRoundPreparesWithTheConversationsModelAndReportsAPinThatFellBack() = runTest {
        val pin = ModelChoice.Pinned("profile-1", "gpt-6-luna")
        val fallingBack = environment(listSms, finish(1)).apply { resolved = RunChoice.FELL_BACK }
        val usable = environment(listSms, finish(1))

        runner(fallingBack).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record(), model = pin), FakeOwner())
        advanceUntilIdle()
        runner(usable).run(this, RunningGoal(1, 2, emptyMap(), emptyList(), listener), plan(record(), model = pin), FakeOwner())
        advanceUntilIdle()

        assertEquals(listOf(pin, pin), (fallingBack.starts + usable.starts).map { it.model })
        assertEquals(listOf(pin), listener.fellBack)
    }

    // Plan 6C: a round with datamarking marks its records block by the round's own settings, and the command's record keeps
    // its data without marks, for a later command, the search and the transcript.
    @Test
    fun aRoundWithDatamarkingMarksItsRecordsBlockAndItsRecordKeepsNoMark() = runTest {
        val environment = environment(listSms, finish(1)).apply { settings = settings.copy(datamarking = true) }
        val earlier = CommandRecord(
            1, 0, InputChannel.TEXT, "Who wrote last?", answer = "Mila Petrović wrote.", end = EndReason.FINISHED,
            data = listOf(DataNote("list_sms", 1, "from: \"Mila Petrović\"", items = 1)),
        )
        val current = CommandRecord(2, 60_000, InputChannel.TEXT, "Read my latest SMS")
        val plan = RoundPlan(
            current, listOf(earlier), current.request, null, false, null, GoalLimits(), emptyMap(), RecordRef(id, 2), ManualConversationClock.BELGRADE,
            waiting = 0, stored = {}, model = ModelChoice.Auto,
        )

        runner(environment).run(this, RunningGoal(2, 2, emptyMap(), emptyList(), listener), plan, FakeOwner())
        advanceUntilIdle()

        assertEquals(EndReason.FINISHED, listener.ends.single().report.end)
        val first = environment.model.requests.first()
        assertEquals(SystemPrompt.of(Capabilities(dataTools = true), marked = true), first.system)
        val context = first.context.orEmpty()
        assertTrue(context, context.contains("  The owner said: \"Who wrote last?\""))
        assertTrue(context, context.contains("  Kestrel answered: \"Mila\u02C6Petrović\u02C6wrote.\""))
        assertTrue(context, context.contains("  Data from list_sms at step 1: \"from:\u02C6\\\"Mila\u02C6Petrović\\\"\""))
        assertTrue(environment.model.requests[1].text().contains("body: \"Ambar\u02C6at\u02C68\""))
        assertEquals("sms 1 · from: \"Mila\" · body: \"Ambar at 8\"", listener.traces.filterIsInstance<TraceEntry.Data>().single().text)
    }

    @Test
    fun aRoundReleasesBeforeItsEndReachesTheListener() = runTest {
        val environment = environment(listSms, finish(1))
        val releasedAtEnds = mutableListOf<Int>()
        val ending = object : GoalListener by listener {
            override fun ended(end: RoundEnd) {
                releasedAtEnds += environment.released
                listener.ended(end)
            }
        }

        runner(environment).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), ending), plan(record()), FakeOwner())
        advanceUntilIdle()

        // Design D19 of sub-project 5: the end may start the next round at once, whose touch watcher this release must not stop.
        assertEquals(listOf(1), releasedAtEnds)
        assertEquals(EndReason.FINISHED, listener.ends.single().report.end)
    }

    // A failure while Kestrel's words for the end are built must not leave the goal open: the end still reaches the
    // listener, once, with the sentence for a failure of Kestrel's, and the round has released its ports.
    @Test
    fun aFailingSentenceStillEndsTheRoundOnce() = runTest {
        val environment = environment(listSms, finish(1))
        val failing = object : GoalEnvironment by environment {
            override fun sentence(report: TaskReport): String = error("The sentence failed")
        }
        val clock = ManualConversationClock({ testScheduler.currentTime })
        val failures = mutableListOf<String>()
        val runner = GoalRunner(failing, FakeScreenTurn { false }, HistorySearch(ArchivedConversationStore(MemoryArchive(), backgroundScope) {}, { 30 }, clock), clock, { what, _ -> failures += what }, drafts(), UseRecordings(Dispatchers.Unconfined))

        runner.run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), FakeOwner())
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.FINISHED, end.report.end)
        assertEquals(ConversationTexts.COULD_NOT, end.answer)
        assertEquals(ConversationTexts.COULD_NOT, end.reply)
        assertEquals(listOf("Ending a goal's round"), failures)
        assertEquals(1, environment.released)
    }

    @Test
    fun steeringReachesTheModelAtTheNextTurn() = runTest {
        val environment = environment(listSms, finish(1))
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        goal.steer(SteeringMessage.of("Also check Ana's", InputChannel.TEXT))

        runner(environment).run(this, goal, plan(record()), FakeOwner())
        advanceUntilIdle()

        assertTrue(environment.model.requests.first().text().contains("The owner added (typed) before the first step: \"Also check Ana's\""))
        assertTrue(goal.inbox.pending().isEmpty())
        assertEquals(2, listener.steering)
    }

    @Test
    fun steeringThatCameTooLateIsNamedInTheFinalReply() = runTest {
        val environment = environment(listSms, finish(1))
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        environment.afterCall = { calls -> if (calls == 2) goal.steer(SteeringMessage.of("Make it 7:30", InputChannel.VOICE)) }

        runner(environment).run(this, goal, plan(record()), FakeOwner())
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.FINISHED, end.report.end)
        assertTrue(end.answer, end.answer!!.endsWith(" I got 'Make it 7:30' too late to act on it; say it again as a new task."))
        assertTrue(goal.inbox.pending().isEmpty())
    }

    @Test
    fun aTouchInterruptsTheRoundAndTheHeldGoalKeepsItsSteering() = runTest {
        val environment = environment(ScriptedModel.call("say", null, null, null, "text" to "On it."), listSms, finish(1))
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        val owner = FakeOwner()
        owner.onSay = {
            goal.steer(SteeringMessage.of("Also Ana", InputChannel.TEXT))
            goal.interrupt(Interruption.TOUCH)
            yield()
        }

        runner(environment).run(this, goal, plan(record()), owner)
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.INTERRUPTED, end.report.end)
        assertEquals(Interruption.TOUCH, end.report.interruption)
        assertEquals(FakeGoalEnvironment.sentenceOf(end.report), end.reply)
        assertEquals(listOf("Also Ana"), goal.inbox.pending().map { it.recorded })
        assertTrue(environment.data.calls.isEmpty())
        assertEquals(1, environment.released)
    }

    @Test
    fun aRefusedStartEndsTheRoundWithTheEnvironmentsSentenceAndEnd() = runTest {
        val environment = environment(listSms)
        environment.refusal = RoundSetup.Refused("This model can't read the screen. Choose another one in Settings.", EndReason.MODEL_UNUSABLE)

        runner(environment).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), FakeOwner())
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.MODEL_UNUSABLE, end.report.end)
        assertEquals("This model can't read the screen. Choose another one in Settings.", end.reply)
        assertTrue(environment.model.requests.isEmpty())
    }

    @Test
    fun aHeldGoalEndsWithItsPartialReport() = runTest {
        val checklist = Checklist(listOf(ChecklistItem("c1", "Open Viber", ItemState.DONE, step = 1)))
        val held = record().copy(ledger = listOf("opened Viber"), checklist = checklist)

        val end = runner(environment()).endHeld(3, held, listOf(SteeringMessage.of("Make it 7:30", InputChannel.VOICE)), EndReason.PAUSED_TOO_LONG, null)

        assertEquals(3, end.command)
        assertEquals(EndReason.PAUSED_TOO_LONG, end.report.end)
        assertEquals(listOf("opened Viber"), end.report.ledger)
        assertEquals(checklist, end.report.checklist)
        // The end of a held goal measured no request, so its report holds no counts of what entered them (spec 22.9.4).
        assertNull(end.report.context)
        assertEquals(FakeGoalEnvironment.sentenceOf(end.report) + ConversationTexts.tooLate(listOf(SteeringMessage.of("Make it 7:30", InputChannel.VOICE))), end.answer)
    }

    // Spec 14.5: the end of a goal's later round says what the whole goal did, not only what this round did.
    @Test
    fun theEndOfALaterRoundNamesWhatTheEarlierRoundsDid() = runTest {
        suspend fun ended(record: CommandRecord, sentence: String?): RoundEnd {
            val ends = Listener()
            val goal = RunningGoal(1, 1, emptyMap(), emptyList(), ends)
            val environment = environment(listSms)
            environment.beforeCall = {
                goal.cancel(EndReason.CANCELLED, sentence)
                yield()
            }
            runner(environment).run(this@runTest, goal, plan(record), FakeOwner())
            advanceUntilIdle()
            return ends.ends.single()
        }
        val did = record().copy(ledger = listOf("saved a note to your memory"), acted = true)

        assertEquals("Ended cancelled: I saved a note to your memory.", ended(did, null).answer)
        assertEquals("${ConversationTexts.CALL_STARTED} I saved a note to your memory.", ended(did, ConversationTexts.CALL_STARTED).answer)
        assertEquals("${ConversationTexts.CALL_STARTED} ${Ledger.UNNAMED}", ended(record().copy(acted = true), ConversationTexts.CALL_STARTED).answer)
        // The round's own report stays the round's, which the record adds to the earlier rounds'.
        assertEquals(emptyList<String>(), ended(did, null).report.ledger)
    }

    // The call backstop's sentence replaces the report's reason for a held goal too, as it does for a running round (n1).
    @Test
    fun aHeldGoalThatTheCallBackstopEndsSaysItsSentence() = runTest {
        val held = record().copy(ledger = listOf("opened Viber"))

        val end = runner(environment()).endHeld(3, held, emptyList(), EndReason.CANCELLED, ConversationTexts.CALL_STARTED)

        assertEquals(EndReason.CANCELLED, end.report.end)
        assertEquals("${ConversationTexts.CALL_STARTED} ${Ledger.sentence(listOf("opened Viber"))}", end.answer)
        assertEquals(end.answer, end.reply)

        // Spec 14.5: an earlier round acted, and the ledger has no words for it.
        val acted = runner(environment()).endHeld(3, record().copy(acted = true), emptyList(), EndReason.CANCELLED, ConversationTexts.CALL_STARTED)
        assertEquals("${ConversationTexts.CALL_STARTED} ${Ledger.UNNAMED}", acted.answer)
        assertTrue(acted.report.acted)
    }

    // A goal that ended for good has given its final words, which named what waited: its inbox takes no later message, so
    // that the conversation can say at once that it came too late (review of Task 10: I3). A held goal's inbox stays open.
    @Test
    fun aGoalThatEndedForGoodTakesNoMoreSteering() = runTest {
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)

        runner(environment(listSms, finish(1))).run(this, goal, plan(record()), FakeOwner())
        advanceUntilIdle()

        assertEquals(EndReason.FINISHED, listener.ends.single().report.end)
        assertFalse(goal.steer(SteeringMessage.of("Also check Ana's", InputChannel.TEXT)))
        assertTrue(goal.inbox.pending().isEmpty())
    }

    // A round's search of past conversations reads the store only once it holds every write of the conversation queued
    // before the search (the plan's stored, the engine's writer), so that it sees a conversation that was just closed.
    @Test
    fun aRoundsSearchWaitsUntilTheConversationsWritesAreStored() = runTest {
        val environment = environment(listSms, finish(1))
        var read = false
        val inner = ArchivedConversationStore(MemoryArchive(), backgroundScope) {}
        val store = object : ConversationStore by inner {
            override suspend fun searchable(): Searchable {
                read = true
                return inner.searchable()
            }
        }
        val stored = CompletableDeferred<Unit>()
        runner(environment, store = store).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record(), stored = { stored.await() }), FakeOwner())
        advanceUntilIdle()

        val search = async { environment.starts.single().history.search(HistoryQuery("Mila")) }
        runCurrent()
        assertFalse(read)

        stored.complete(Unit)
        search.await()
        assertTrue(read)
    }

    // A steer that came in the round's last step is named in the final words in its record's form (review of plan 7B: C1):
    // no vault value reaches the record, the archive or a later model.
    @Test
    fun aSteerThatCameTooLateIsNamedInItsRecordsForm() = runTest {
        val environment = environment(listSms, finish(1))
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        environment.afterCall = { calls -> if (calls == 2) goal.steer(SteeringMessage.of("The code is 482913", InputChannel.TEXT)) }

        runner(environment).run(this, goal, plan(record()), FakeOwner())
        advanceUntilIdle()

        val answer = listener.ends.single().answer!!
        assertTrue(answer, answer.contains("a one-time code"))
        assertFalse(answer.contains("482913"))
    }

    // Plan 8H, behaviour 13: by voice, a turn with the skill offer alone says the report and asks the offer's fixed question;
    // with no answer, the goal keeps the report as its answer and the offer waits.
    @Test
    fun aSkillOfferSaysTheReportFirstAndTheGoalKeepsItAsItsAnswer() = runTest {
        val environment = offering()
        val owner = FakeOwner()

        runner(environment).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), owner)
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(listOf(OFFER.id), end.suggestions)
        assertEquals(listOf("Should I save this as a skill?" to AnswerKind.YES_NO), owner.asked)
        assertEquals(FakeGoalEnvironment.sentenceOf(end.report), end.answer)
        assertNull(end.reply)
        assertEquals(end.answer, owner.said.last())
        assertTrue(environment.guidance.learning.answers.isEmpty())
    }

    // Spec 22.5.7: a verified round's suggestions join its turn, on every channel.
    @Test
    fun aVerifiedRoundsSuggestionsJoinItsTurn() = runTest {
        val ref = SuggestionRef.Route("s1", "org.telegram.messenger", "Telegram", "tap \"Chats\"", "- tap \"Chats\"")
        val end = runRound(listOf(ref), channel = InputChannel.TEXT)

        assertEquals(EndReason.FINISHED, end.report.end)
        assertEquals(listOf("s1"), end.suggestions)
        assertTrue(owner.asked.isEmpty())
        assertNotNull(end.reply)
    }

    // Spec 22.8.1: by voice, Kestrel asks one suggestion after its report, and the owner's yes accepts it.
    @Test
    fun byVoiceKestrelAsksTheFirstSuggestionAfterItsReport() = runTest {
        val first = SuggestionRef.Route("s1", "org.telegram.messenger", "Telegram", "tap \"Chats\"", "- tap \"Chats\"")
        val second = SuggestionRef.Route("s2", "org.telegram.messenger", "Telegram", "tap \"Calls\"", "- tap \"Calls\"")
        owner.answers += Answer.Yes

        val end = runRound(listOf(first, second), channel = InputChannel.VOICE)

        // Plan 8E's final fix round (I1): the question names the line that Accept writes, so it is asked literally, without Edit.
        assertEquals(listOf(MemoryTexts.suggestion(first) to AnswerKind.MEMORY_FINAL), owner.asked)
        assertEquals(listOf("s1" to SuggestionAnswer.ACCEPT), guidance.learning.answers)
        assertEquals(ConversationTexts.ROUTE_ADDED, end.reply)
        assertEquals(1, owner.said.size)
    }

    // Spec 22.8.1 (plan 8H, "Changes to the design" 16): by voice, a turn with a memory entry's and a route's suggestion
    // asks the memory's question first; yes accepts it, no rejects it, and the route waits on the Review tab.
    @Test
    fun byVoiceAMemorySuggestionIsAskedBeforeARoutesAndAnsweredInItsOwnWords() = runTest {
        val memory = SuggestionRef.Memory("m1", "owner", "Ana → contact Ana Petrović")
        val route = SuggestionRef.Route("s1", "org.telegram.messenger", "Telegram", "tap \"Chats\"", "- tap \"Chats\"")
        owner.answers += Answer.Yes

        val yes = runRound(listOf(memory, route), channel = InputChannel.VOICE)

        assertEquals(listOf("Remember this: 'Ana → contact Ana Petrović'?" to AnswerKind.MEMORY_FINAL), owner.asked)
        assertEquals(listOf("m1" to SuggestionAnswer.ACCEPT), guidance.learning.answers)
        assertEquals(ConversationTexts.MEMORY_ADDED, yes.reply)
        assertEquals(listOf("m1", "s1"), yes.suggestions)

        owner.answers += Answer.No
        val no = runRound(listOf(memory, route), channel = InputChannel.VOICE)

        assertEquals(listOf("m1" to SuggestionAnswer.REJECT), guidance.learning.answers)
        assertEquals(ConversationTexts.MEMORY_REJECTED, no.reply)
    }

    // Spec 22.8.1: an unanswered suggestion waits on the Review tab; a stopped round and a held one ask nothing.
    @Test
    fun noAnswerLeavesTheSuggestionWaitingAndAStoppedRoundAsksNothing() = runTest {
        val ref = SuggestionRef.Route("s1", "org.telegram.messenger", "Telegram", "tap \"Chats\"", "- tap \"Chats\"")

        runRound(listOf(ref), channel = InputChannel.VOICE)
        assertEquals(1, owner.asked.size)
        assertTrue(guidance.learning.answers.isEmpty())

        val stopped = runRound(listOf(ref), channel = InputChannel.VOICE, stopped = true)
        assertEquals(1, owner.asked.size)
        assertTrue(stopped.suggestions.isEmpty())
    }

    // Plan 8H, "Changes to the design" 16: the skill offer comes after the turn's other suggestions, so by voice the first of
    // those is asked, and the offer waits on the Review tab.
    @Test
    fun aSkillOfferWaitsBehindTheTurnsOtherSuggestions() = runTest {
        val ref = SuggestionRef.Route("s1", "org.telegram.messenger", "Telegram", "tap \"Chats\"", "- tap \"Chats\"")

        val end = runRound(listOf(ref), channel = InputChannel.VOICE, offer = OFFER)

        assertEquals(listOf(MemoryTexts.suggestion(ref) to AnswerKind.MEMORY_FINAL), owner.asked)
        assertEquals(listOf("s1", OFFER.id), end.suggestions)
    }

    // "Stop", a touch or the call backstop ends the skill offer's question too; the end keeps the report, which was said
    // already, and nothing is drafted.
    @Test
    fun aStopEndsTheSkillOffersQuestion() = runTest {
        val environment = offering()
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        val owner = FakeOwner().apply { answers += Answer.Yes }
        owner.onAsk = {
            goal.cancel(EndReason.CANCELLED)
            yield()
        }

        runner(environment).run(this, goal, plan(record()), owner)
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.FINISHED, end.report.end)
        assertEquals(FakeGoalEnvironment.sentenceOf(end.report), end.answer)
        assertNull(end.reply)
        assertEquals(1, owner.asked.size)
        assertTrue(environment.guidance.learning.staged.isEmpty())
        assertEquals(1, environment.released)
    }

    // The agent logs its end before it reports it, so a stop there comes after the report: the round ends as the agent
    // reported, with its offer, and a round that was stopped asks nothing.
    @Test
    fun aRoundStoppedAfterItsReportAsksNoSkillOffer() = runTest {
        val environment = offering()
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        val stopping = Changed(environment) { ready ->
            ready.with(
                log = object : TaskLog {
                    override suspend fun write(kind: TaskLog.Kind, text: String) {
                        environment.log.write(kind, text)
                        if (kind == TaskLog.Kind.END) goal.cancel(EndReason.CANCELLED)
                    }
                },
            )
        }
        val owner = FakeOwner().apply { answers += Answer.Yes }

        runner(stopping).run(this, goal, plan(record()), owner)
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.FINISHED, end.report.end)
        assertEquals(listOf<SuggestionRef>(OFFER), end.report.suggestions)
        assertEquals(FakeGoalEnvironment.sentenceOf(end.report), end.answer)
        assertEquals(end.answer, end.reply)
        assertTrue(owner.asked.isEmpty())
        assertTrue(owner.said.isEmpty())
        assertEquals(1, environment.released)
    }

    // A skill's draft of the fixtures' button: no slot, and three phrasings.
    private fun draftReply(): JsonObject = ScriptedModel.json(
        mapOf(
            "tool" to RoutineMaker.DRAFT_TOOL_NAME,
            "arguments" to mapOf(
                "slots" to emptyList<Any>(),
                "uses" to emptyList<Any>(),
                "phrasings" to listOf("press the open button", "press open now", "tap the open button"),
                "name" to "Fixtures open",
                "description" to "Opens the fixtures' button.",
                "instructions" to "Tap Open in Kestrel fixtures.",
            ),
        ),
    ).jsonObject

    // Plan 8H, behaviour 13: by voice, yes to the offer drafts the skill with one call of the round's model, stages it and
    // says so; nothing approves it.
    @Test
    fun byVoiceAYesToTheSkillOfferDraftsOnceAndStagesIt() = runTest {
        val environment = offering(after = listOf(draftReply()))
        val owner = FakeOwner().apply { answers += Answer.Yes }

        runner(environment).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), owner)
        advanceUntilIdle()

        val end = listener.ends.single()
        val learning = environment.guidance.learning
        assertEquals(listOf(OFFER.id to SuggestionAnswer.ACCEPT), learning.answers)
        assertEquals(3, environment.model.requests.size)
        val draft = environment.model.requests.last()
        assertEquals(listOf(RoutineMaker.DRAFT_TOOL_NAME), draft.tools.map { it.name })
        assertEquals("skill-draft-${OFFER.id}", draft.meta.taskId)
        assertEquals(listOf(OFFER.id to "Fixtures open"), learning.staged.map { (offer, staged) -> offer to staged.name })
        assertEquals(ConversationTexts.skillDrafted("Fixtures open"), end.reply)
        // Review I1: the draft's call is in its own log, under its task id, and in no round's.
        assertTrue(draftLogs.getValue("skill-draft-${OFFER.id}").texts(TaskLog.Kind.REPLY).single().startsWith("draft_skill; in="))
        assertTrue(environment.log.texts(TaskLog.Kind.REPLY).none { it.startsWith("draft_skill") })
        assertEquals(listOf("Should I save this as a skill?"), owner.asked.map { it.first })
    }

    @Test
    fun stopDuringTheSpokenDraftCancelsItsModelCallAndStagesNothing() = runTest {
        val environment = offering(after = listOf(draftReply()))
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        val release = CompletableDeferred<Unit>()
        var calling = false
        environment.beforeCall = { call ->
            if (call == 3) {
                calling = true
                try {
                    release.await()
                } finally {
                    calling = false
                }
            }
        }
        val owner = FakeOwner().apply { answers += Answer.Yes }
        runner(environment).run(this, goal, plan(record()), owner)
        runCurrent()
        assertTrue(calling)

        goal.cancel(EndReason.CANCELLED)
        runCurrent()
        val stillCalling = calling
        release.complete(Unit)
        advanceUntilIdle()

        assertFalse("The model call continued after Stop", stillCalling)
        assertTrue(environment.guidance.learning.staged.isEmpty())
        assertNull(listener.ends.single().reply)
        assertTrue(draftFailures.isEmpty())
    }

    @Test
    fun stopAlsoCancelsTheScreenDraftThatTheSpokenYesJoined() = runTest {
        val drafts = drafts()
        val release = CompletableDeferred<Unit>()
        val screen = async { drafts.draft(OFFER.id) { release.await(); DraftStaging.Staged("group-1", 2, "Screen's draft") } }
        runCurrent()
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        val owner = FakeOwner().apply { answers += Answer.Yes }
        runner(offering(), drafts = drafts).run(this, goal, plan(record()), owner)
        runCurrent()
        assertEquals(1, owner.asked.size)

        goal.cancel(EndReason.CANCELLED)
        runCurrent()
        release.complete(Unit)
        advanceUntilIdle()

        assertTrue("The shared draft survived Stop", screen.isCancelled)
        assertNull(listener.ends.single().reply)
    }

    // Plan 8H, behaviour 14: a draft that fails says so, is reported by its class, and leaves the offer waiting.
    @Test
    fun aDraftThatFailsSaysSoAndLeavesTheOffer() = runTest {
        val environment = offering(after = listOf(draftReply()))
        environment.beforeCall = { call -> if (call == 3) throw IllegalStateException("The test's model failed") }
        val owner = FakeOwner().apply { answers += Answer.Yes }

        runner(environment).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), owner)
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(ConversationTexts.SKILL_NOT_DRAFTED, end.reply)
        assertEquals(listOf("Drafting a skill" to IllegalStateException::class.java), draftFailures.map { (what, error) -> what to error.javaClass })
        val learning = environment.guidance.learning
        assertTrue(learning.staged.isEmpty())
        assertEquals(listOf(OFFER.id to SuggestionAnswer.ACCEPT), learning.answers)
    }

    // Review I2: a yes by voice while the screen drafts the same offer joins that draft: no second model call, and Kestrel
    // says how the screen's draft ended.
    @Test
    fun aVoiceYesWhileTheScreenDraftsJoinsThatDraft() = runTest {
        val environment = offering(after = listOf(draftReply()))
        val drafts = drafts()
        val gate = CompletableDeferred<Unit>()
        val screen = async { drafts.draft(OFFER.id) { gate.await(); DraftStaging.Staged("group-1", 2, "Screen's draft") } }
        runCurrent()
        val owner = FakeOwner().apply { answers += Answer.Yes }

        runner(environment, drafts = drafts).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), owner)
        // runCurrent, not advanceUntilIdle, which would advance the test's clock to the draft's time limit.
        runCurrent()
        assertTrue(listener.ends.isEmpty())
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(ConversationTexts.skillDrafted("Screen's draft"), listener.ends.single().reply)
        assertEquals(DraftStaging.Staged("group-1", 2, "Screen's draft"), screen.await())
        assertEquals(2, environment.model.requests.size)
        assertTrue(environment.guidance.learning.answers.isEmpty())
    }

    // Plan 8H, behaviour 15: without a question after the report, nothing is asked and no model is called for the offer,
    // whose id the end carries.
    @Test
    fun withoutAQuestionAfterTheReportTheOfferOnlyJoinsTheTurn() = runTest {
        val environment = offering(after = listOf(draftReply())).apply { asksAfterReport = false }
        val owner = FakeOwner().apply { answers += Answer.Yes }

        runner(environment).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), owner)
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(listOf(OFFER.id), end.suggestions)
        assertEquals(2, environment.model.requests.size)
        assertTrue(owner.asked.isEmpty())
        assertTrue(environment.guidance.learning.answers.isEmpty())
    }

    // A touch or a stop can come before the round's coroutine first runs (the engine's loop and the round run on
    // different threads): the round still ends, once, and prepares nothing.
    @Test
    fun aRoundInterruptedBeforeItRunsStillEndsOnce() = runTest {
        val environment = environment(listSms, finish(1))
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)

        runner(environment).run(this, goal, plan(record()), FakeOwner())
        goal.interrupt(Interruption.TOUCH)
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.INTERRUPTED, end.report.end)
        assertEquals(Interruption.TOUCH, end.report.interruption)
        assertEquals(FakeGoalEnvironment.sentenceOf(end.report), end.reply)
        assertTrue(environment.starts.isEmpty())
        assertEquals(0, environment.released)
    }

    @Test
    fun aRoundStoppedBeforeItRunsStillEndsOnceAndNamesItsSteering() = runTest {
        val environment = environment(listSms, finish(1))
        val goal = RunningGoal(1, 1, emptyMap(), listOf(SteeringMessage.of("Make it 7:30", InputChannel.VOICE)), listener)

        runner(environment).run(this, goal, plan(record()), FakeOwner())
        goal.cancel(EndReason.CANCELLED)
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.CANCELLED, end.report.end)
        assertEquals(FakeGoalEnvironment.sentenceOf(end.report) + ConversationTexts.tooLate(listOf(SteeringMessage.of("Make it 7:30", InputChannel.VOICE))), end.answer)
        assertTrue(goal.inbox.pending().isEmpty())
        assertTrue(environment.starts.isEmpty())
        assertTrue(environment.model.requests.isEmpty())
    }

    @Test
    fun aStopWhileTheRoundWaitsForTheScreenEndsItBeforeItsAgent() = runTest {
        val environment = environment(listSms, finish(1))
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)

        runner(environment, FakeScreenTurn { awaitCancellation() }).run(this, goal, plan(record()), FakeOwner())
        advanceUntilIdle()
        assertTrue(listener.ends.isEmpty())
        goal.cancel(EndReason.CANCELLED)
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.CANCELLED, end.report.end)
        assertEquals(FakeGoalEnvironment.sentenceOf(end.report), end.answer)
        assertTrue(environment.starts.isEmpty())
        assertEquals(0, environment.released)
    }

    // Whole-plan re-review of plan 7D, N1, and its rounds 2 and 3: a round takes the screen's turn at its start and as every
    // wait for the owner ends, also a pause ("Continue the task?"), so it waits for an instant command that holds the screen; the turn names the owner's input that lets the round act, once: the input that started it at its
    // start, and the input that resumed it at the first turn after the resume. Every other turn names none, because the
    // round goes on by itself then. A turn that waited counts as a resume, so the run looks at the screen again.
    @Test
    fun aRoundTakesTheScreensTurnBeforeItActsAndNamesTheInputThatLetsItActOnlyOnce() = runTest {
        val start = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { button("Open", 300) }
        val opened = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { text("Opened", 300) }
        val tap = ScriptedModel.call("tap", "Open", null, null, "reason" to "open it", "category" to "reading")
        val done = ScriptedModel.call("finish", null, null, null, "summary" to "Opened.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Opened"))))
        val environment = FakeGoalEnvironment(listOf(tap, done), first = start).apply { screen.onTap("Open", opened) }
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        val afters = mutableListOf<Long?>()
        val given = CompletableDeferred<Unit>()
        val screen = FakeScreenTurn { after ->
            afters += after
            if (afters.size == 2) {
                given.await()
                true
            } else {
                false
            }
        }
        val resumed = CompletableDeferred<Unit>()
        var paused = true
        val owner = object : OwnerPort by FakeOwner() {
            override suspend fun gate(): Gate {
                if (!paused) return Gate.GO
                paused = false
                resumed.await()
                return Gate.RESUMED
            }
        }
        goal.actedFor(5)

        runner(environment, screen).run(this, goal, plan(record()), owner)
        advanceUntilIdle()
        assertEquals(listOf<Long?>(5), afters)
        goal.actedFor(9)
        resumed.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf<Long?>(5, 9), afters)
        assertTrue(environment.screen.actions.isEmpty())
        given.complete(Unit)
        advanceUntilIdle()

        assertTrue(afters.drop(2).all { it == null })
        assertEquals(1, environment.screen.actions.size)
        assertEquals(1, listener.ends.size)
    }

    // Task 1b's review, I1: the pause comes after a gate let the run through and before the run takes the turn again. The
    // pause is the goal's state, so the step that the gate let through holds the turn only until the run's next model call,
    // and from then until the resume the round holds it at no moment, so no instant command is refused.
    @Test
    fun aPauseJustAfterAGateLetTheRunThroughLetsGoOfTheTurnByTheNextModelCall() = runTest {
        val screen = FakeScreenTurn()
        val environment = environment(listSms, finish(1))
        val runner = runner(environment, screen)
        val resumed = CompletableDeferred<Unit>()
        var gates = 0
        val owner = object : OwnerPort by FakeOwner() {
            override suspend fun gate(): Gate {
                if (++gates == 1) {
                    runner.paused()
                    return Gate.GO
                }
                resumed.await()
                return Gate.RESUMED
            }
        }
        val holdsAtCalls = mutableListOf<Boolean>()
        environment.beforeCall = { holdsAtCalls += screen.holds }

        runner.run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), owner)
        advanceUntilIdle()
        assertEquals(listOf(false), holdsAtCalls)
        assertFalse(screen.holds)
        runner.resumed()
        resumed.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, listener.ends.size)
        assertFalse(screen.holds)
    }

    // The whole-plan review's M5: a round's end clears only its own view of the screen's turn, never the view of a round that
    // started after it, so a pause after an older round's late end still reaches the newer round and lets go of its turn.
    @Test
    fun anOlderRoundsLateEndLeavesTheNewerRoundsTurnToThePause() = runTest {
        val screen = FakeScreenTurn()
        val environment = environment(listSms, finish(1))
        val runner = runner(environment, screen)
        var gates = 0
        val owner = object : OwnerPort by FakeOwner() {
            override suspend fun gate(): Gate {
                if (++gates == 1) runner.paused()
                return Gate.GO
            }
        }
        val holdsAtCalls = mutableListOf<Boolean>()
        environment.beforeCall = { holdsAtCalls += screen.holds }
        val older = RunningGoal(1, 1, emptyMap(), emptyList(), listener)

        runner.run(this, older, plan(record()), FakeOwner())
        runner.run(this, RunningGoal(1, 2, emptyMap(), emptyList(), listener), plan(record()), owner)
        // The older round ends only now, after the newer one started.
        older.job?.cancel()
        advanceUntilIdle()

        assertEquals(false, holdsAtCalls.first())
        assertEquals(2, listener.ends.size)
    }

    // Plan 7E: a round whose turn waits behind the owner's instant command, at its start or as a wait for the owner ends,
    // tells its listener as the wait starts and once it has the turn, so that the goal notification can say why the goal
    // does not move while the bar belongs to the command.
    @Test
    fun aRoundThatWaitsBehindTheOwnersCommandTellsItsListenerUntilItHasTheTurn() = runTest {
        val screen = FakeScreenTurn()
        val command = CompletableDeferred<Unit>()
        screen.command = command
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)

        runner(environment(listSms, finish(1)), screen).run(this, goal, plan(record()), FakeOwner())
        advanceUntilIdle()
        assertEquals(listOf(true), listener.waits)
        assertTrue(listener.ends.isEmpty())
        command.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(true, false), listener.waits)
        assertEquals(EndReason.FINISHED, listener.ends.single().report.end)
    }

    // Re-review round 4, R4-1: the round holds the screen's turn while it acts, and lets go of it when it ends, on every
    // path: its end, a refusal and a cancellation while it acts.
    @Test
    fun theRoundLetsGoOfTheTurnOnEveryPath() = runTest {
        val finished = FakeScreenTurn()
        runner(environment(listSms, finish(1)), finished).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), FakeOwner())
        advanceUntilIdle()
        assertEquals(1, listener.ends.size)
        assertFalse(finished.holds)

        val refused = FakeScreenTurn()
        val refusing = environment().apply { refusal = RoundSetup.Refused("No profile.", EndReason.NO_PROFILE) }
        runner(refusing, refused).run(this, RunningGoal(1, 2, emptyMap(), emptyList(), listener), plan(record()), FakeOwner())
        advanceUntilIdle()
        assertEquals(2, listener.ends.size)
        assertFalse(refused.holds)

        val cancelled = FakeScreenTurn()
        val goal = RunningGoal(1, 3, emptyMap(), emptyList(), listener)
        // The round's job is cancelled while the round acts, holding the turn, as "stop" cancels it during a model call.
        val cancelling = environment(listSms, finish(1)).apply { afterCall = { throw TaskCancellation(EndReason.CANCELLED) } }
        runner(cancelling, cancelled).run(this, goal, plan(record()), FakeOwner())
        advanceUntilIdle()
        assertEquals(3, listener.ends.size)
        assertEquals(EndReason.CANCELLED, listener.ends.last().report.end)
        assertTrue(cancelled.takes > 0)
        assertFalse(cancelled.holds)
    }

    @Test
    fun theCallBackstopsSentenceLeadsTheAnswer() = runTest {
        val environment = environment(ScriptedModel.call("say", null, null, null, "text" to "On it."), listSms, finish(1))
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        val owner = FakeOwner()
        owner.onSay = {
            goal.cancel(EndReason.CANCELLED, ConversationTexts.CALL_STARTED)
            yield()
        }

        runner(environment).run(this, goal, plan(record()), owner)
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.CANCELLED, end.report.end)
        assertEquals("${ConversationTexts.CALL_STARTED} ${ConversationTexts.NOTHING_CHANGED}", end.answer)
        assertEquals(end.answer, end.reply)
        assertEquals(1, environment.released)
    }

    // A cancel while no round runs (a held goal) cancels nothing, so its sentence must not reach the next round's end.
    @Test
    fun aStopSentenceWhileNoRoundRunsIsNotTheNextRoundsAnswer() = runTest {
        val environment = environment(listSms, finish(1))
        val goal = RunningGoal(1, 1, emptyMap(), emptyList(), listener)
        goal.cancel(EndReason.CANCELLED, ConversationTexts.CALL_STARTED)

        runner(environment).run(this, goal, plan(record()), FakeOwner())
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.FINISHED, end.report.end)
        assertEquals(FakeGoalEnvironment.sentenceOf(end.report), end.answer)
    }

    // A refused round ends the goal for good, so the steering that waited for it is named as too late, as at every such end.
    @Test
    fun aRefusedStartNamesTheSteeringThatWaited() = runTest {
        val environment = environment(listSms)
        environment.refusal = RoundSetup.Refused("Set up a model in Settings first.", EndReason.NO_PROFILE)
        val goal = RunningGoal(1, 1, emptyMap(), listOf(SteeringMessage.of("Make it 7:30", InputChannel.VOICE)), listener)

        runner(environment).run(this, goal, plan(record()), FakeOwner())
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.NO_PROFILE, end.report.end)
        assertEquals("Set up a model in Settings first." + ConversationTexts.tooLate(listOf(SteeringMessage.of("Make it 7:30", InputChannel.VOICE))), end.answer)
        assertEquals(end.answer, end.reply)
        assertTrue(goal.inbox.pending().isEmpty())
    }

    // A release that throws a CancellationException of its own (a timeout in it) must not skip the end.
    @Test
    fun aCancelledReleaseStillEndsTheRound() = runTest {
        val environment = environment(listSms, finish(1))
        val cancelling = Changed(environment) { ready -> ready.with(release = { throw CancellationException("The release timed out") }) }

        runner(cancelling).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), FakeOwner())
        advanceUntilIdle()

        val end = listener.ends.single()
        assertEquals(EndReason.FINISHED, end.report.end)
        assertEquals(FakeGoalEnvironment.sentenceOf(end.report), end.answer)
    }

    @Test
    fun saveThatAsUsesTheNewestFinishedGoalForTenMinutes() = runTest {
        // A goal that did something on the screen leaves its steps for "save that as".
        val start = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { button("Open", 300) }
        val opened = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { text("Opened", 300) }
        val tap = ScriptedModel.call("tap", "Open", null, null, "reason" to "open it", "category" to "reading")
        val done = ScriptedModel.call("finish", null, null, null, "summary" to "Opened.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Opened"))))
        val environment = FakeGoalEnvironment(listOf(tap, done), first = start)
        environment.screen.onTap("Open", opened)
        val runner = runner(environment)
        val owner = FakeOwner()
        assertEquals(ConversationTexts.NOTHING_TO_SAVE, runner.saveRoutine("evening", owner))

        runner.run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), owner)
        advanceUntilIdle()
        assertEquals(EndReason.FINISHED, listener.ends.single().report.end)
        runner.saveRoutine("evening", owner)
        // Plan 8C: the routine goes into the memory of the saved goal's context, and its round reads no pin.
        assertEquals(RoundGuidance.Routine(environment.pin.context), environment.starts.last().guidance)

        advanceTimeBy(GoalRunner.RECORDING_MILLIS + 1)
        val starts = environment.starts.size
        assertEquals(ConversationTexts.NOTHING_TO_SAVE, runner.saveRoutine("evening", owner))
        assertEquals(starts, environment.starts.size)
    }

    // Plan 8F (note 8): a goal whose earlier round typed a vault value keeps no steps for "save that as", which asks for nothing.
    @Test
    fun saveThatAsAfterAGoalThatTypedAVaultValueHasNothingToSave() = runTest {
        val start = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { button("Open", 300) }
        val opened = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { text("Opened", 300) }
        val tap = ScriptedModel.call("tap", "Open", null, null, "reason" to "open it", "category" to "reading")
        val done = ScriptedModel.call("finish", null, null, null, "summary" to "Opened.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Opened"))))
        val environment = FakeGoalEnvironment(listOf(tap, done), first = start)
        environment.screen.onTap("Open", opened)
        val runner = runner(environment)
        val owner = FakeOwner()

        runner.run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener, secretTyped = true), plan(record()), owner)
        advanceUntilIdle()
        assertEquals(EndReason.FINISHED, listener.ends.single().report.end)
        val starts = environment.starts.size

        assertEquals(ConversationTexts.NOTHING_TO_SAVE, runner.saveRoutine("evening", owner))
        assertEquals(starts, environment.starts.size)
        assertTrue(owner.asked.isEmpty())
    }

    // Review M1 of plan 8C's Task 9: "save that as" names the context that the saved goal ran in, also when its round
    // pinned nothing, so that its routine never goes into the owner's memory by default.
    @Test
    fun saveThatAsNamesTheContextThatTheGoalRanInAlsoWithoutAPin() = runTest {
        val start = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { button("Open", 300) }
        val opened = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { text("Opened", 300) }
        val tap = ScriptedModel.call("tap", "Open", null, null, "reason" to "open it", "category" to "reading")
        val done = ScriptedModel.call("finish", null, null, null, "summary" to "Opened.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Opened"))))
        val session = CustomizationContext.Evaluation("0123456789abcdef")
        val environment = FakeGoalEnvironment(listOf(tap, done), first = start).apply { pin = GuidancePin(session, listOf("r-session")) }
        environment.screen.onTap("Open", opened)
        val runner = runner(Changed(environment) { it.with(pin = null) })
        val owner = FakeOwner()

        runner.run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record()), owner)
        advanceUntilIdle()
        assertEquals(EndReason.FINISHED, listener.ends.single().report.end)
        assertTrue(listener.traces.none { it is TraceEntry.Pinned })
        runner.saveRoutine("evening", owner)

        assertEquals(RoundGuidance.Routine(session), environment.starts.last().guidance)
    }

    @Test
    fun theSteeringInboxDrainsInOrderAndTellsTheGoal() {
        var changes = 0
        val inbox = SteeringInbox(listOf(SteeringMessage.of("first", InputChannel.TEXT))) { changes++ }

        inbox.add(SteeringMessage.of("second", InputChannel.VOICE))

        assertEquals(listOf("first", "second"), inbox.pending().map { it.recorded })
        assertEquals(listOf(Steer("first", SteerChannel.TYPED), Steer("second", SteerChannel.SPOKEN)), inbox.drain().map { it.steer })
        assertTrue(inbox.drain().isEmpty())
        assertEquals(2, changes)
        assertNull(inbox.pending().firstOrNull())
    }

    private companion object {
        val OFFER = SuggestionRef.SkillOffer("o1")
    }
}
