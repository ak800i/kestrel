package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.ChecklistItem
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.port.ClockForm
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.CostUnit
import dev.kestrel.agent.transcript.DecisionAnswer
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.ModelCall
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.ThinkingKind
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.GoalHold
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.model.RecordLine
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.KestrelLineKind
import dev.kestrel.conversation.transcript.OwnerLineKind
import dev.kestrel.conversation.transcript.TranscriptCodec
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.conversation.transcript.TranscriptStore
import dev.kestrel.conversation.transcript.TranscriptTexts
import dev.kestrel.conversation.transcript.TurnSummary
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.ZoneId
import java.util.zip.Deflater

/** The transcript's items (spec 22.2 and 22.9.4; plan 8B), from the summaries and details as the store gives them. */
class TranscriptItemsTest {
    private val run = "0123456789abcdef0123456789abcdef"
    private var seq = 0L

    private fun event(kind: EventKind, summary: TurnSummary, command: Int = 1, runId: String? = run, at: Long = 1_000) =
        (++seq).let { EventSummary("e$it", it, command, runId, kind, at, summary, removed = false) }

    private fun request(command: Int = 1, at: Long = 1_000) =
        event(EventKind.OWNER_LINE, TurnSummary(ownerLine = OwnerLineKind.REQUEST, channel = InputChannel.TEXT, text = "Look at the fixture"), command, null, at)

    private fun started(kind: RunKind = RunKind.AGENT, cause: RunCause = RunCause.COMMAND, routine: String? = null, runId: String = run, cost: CostUnit = CostUnit.CREDITS, choice: RunChoice = RunChoice.AUTO) =
        event(EventKind.RUN_STARTED, TurnSummary(runKind = kind, cause = cause, text = routine, cost = cost, choice = choice), runId = runId)

    private fun sent(request: Int, step: Int, runId: String = run, at: Long = 1_000) =
        event(EventKind.REQUEST_SENT, TurnSummary(request = request, step = step, role = ModelRole.LIGHTWEIGHT, model = "gpt-6-luna", modelName = "GPT-6 Luna"), runId = runId, at = at)

    private fun response(request: Int, tools: List<String>, credits: Double = 0.3, runId: String = run) = event(
        EventKind.RESPONSE_RECEIVED,
        TurnSummary(request = request, calls = tools.size, tools = tools, credits = credits, millis = 1_800, inputTokens = 1_000, outputTokens = 50, cachedTokens = 500),
        runId = runId,
    )

    private fun result(
        request: Int?,
        step: Int,
        tool: String,
        status: CallStatus = CallStatus.DONE,
        words: String = "tapped \"Send\" (Button) → another screen.",
        call: String = "call-$request-$step",
        runId: String = run,
    ) = event(EventKind.RESULT_SENT, TurnSummary(request = request, step = step, call = call, tool = tool, status = status, text = "Result (step $step): $words", millis = 300), runId = runId)

    private fun ended(credits: Double, steps: Int, millis: Long, runId: String = run, end: EndReason = EndReason.FINISHED) = event(
        EventKind.RUN_ENDED,
        TurnSummary(end = end, steps = steps, millis = millis, credits = credits, inputTokens = 1_000, outputTokens = 50, models = listOf("GPT-6 Luna")),
        runId = runId,
    )

    private fun kestrel(kind: KestrelLineKind, text: String, command: Int = 1) = event(EventKind.KESTREL_LINE, TurnSummary(kestrelLine = kind, text = text), command, null)

    private fun record(number: Int, at: Long = 1_000, checklist: Checklist? = null) =
        CommandRecord(number, at, InputChannel.TEXT, "Look at the fixture", checklist = checklist)

    private fun source(
        events: List<EventSummary>,
        expanded: Set<String> = emptySet(),
        details: Map<Long, EventDetails> = emptyMap(),
        failed: Set<Long> = emptySet(),
        live: Boolean = false,
        atStart: Boolean = true,
        atEnd: Boolean = true,
        records: List<CommandRecord> = listOf(record(1)),
        firstEventCommand: Int? = 1,
        continuedAtWall: Long? = null,
        endedAtWall: Long? = null,
        card: OwnerCard? = null,
        screenshots: (String, String) -> Boolean = { _, _ -> false },
        markdown: MarkdownTexts = MarkdownTexts(),
        // Most tests look at the work inside the tasks, whose lines are open for them.
        opened: Boolean = true,
        task: OpenTask? = null,
        outline: List<EventSummary> = events.filter { it.kind in TranscriptStore.OUTLINE },
    ): TranscriptSource {
        fun of(expanded: Set<String>) = TranscriptSource(
            events, atStart, atEnd, outline, records, firstEventCommand,
            continuedAtWall, endedAtWall, expanded, details, failed, card, task, live, ZoneId.of("Europe/Belgrade"), ClockForm.TWELVE, screenshots, markdown,
        )
        return of(if (opened) expanded + items(of(emptySet())).works().map { it.key } else expanded)
    }

    private fun items(source: TranscriptSource) = TranscriptItems.of(source).items

    private fun readable(event: TurnEvent, cut: Int = 0) = EventDetails.Readable(TranscriptEvent.Run(event), cut)

    private fun List<TranscriptItem>.rows() = filterIsInstance<TranscriptItem.Row>()

    private fun List<TranscriptItem>.kinds() = map { it::class.simpleName }

    private fun List<TranscriptItem>.works() = filterIsInstance<TranscriptItem.Work>()

    // The line that says how the task stands.
    private fun List<TranscriptItem>.task() = works().single { it.state != null }

    private fun List<TranscriptItem>.moments() = filterIsInstance<TranscriptItem.Moment>().map { it.text }

    private fun owner(kind: OwnerLineKind, text: String, channel: InputChannel = InputChannel.TEXT) =
        event(EventKind.OWNER_LINE, TurnSummary(ownerLine = kind, channel = channel, text = text), runId = null)

    private fun step(number: Int, tool: String = "tap", runId: String = run) =
        listOf(sent(number, number, runId), response(number, listOf(tool), runId = runId), result(number, number, tool, runId = runId))

    // The first line of each open step: its number, status, time and cost.
    private fun List<TranscriptItem>.abouts() = filterIsInstance<TranscriptItem.Detail>().filter { it.key.endsWith("/about") }.map { it.text }

    // The timing lines of each request's expanded row, in a run whose requests' details are [requests], each with one tap.
    private fun timings(vararg requests: TurnEvent.RequestSent): List<List<String>> {
        val events = mutableListOf(request(), started())
        val details = mutableMapOf<Long, EventDetails>()
        for (each in requests) {
            val asked = sent(each.request, each.step)
            details[asked.seq] = readable(each)
            events += listOf(asked, response(each.request, listOf("tap")), result(each.request, each.step, "tap"))
        }
        val rows = requests.map { "$run/r${it.request}/0" }
        val blocks = TranscriptItems.of(source(events, expanded = rows.toSet(), details = details)).items.filterIsInstance<TranscriptItem.Block>().associateBy { it.key }
        return rows.map { blocks.getValue("$it/timing").copy!!.lines() }
    }

    // Spec 22.2.1: a task is told in the order in which it happened. The work before and after a question are two lines at their
    // places, each opens into its own steps, and the last one, right above the answer, says how the task stands. The end of a
    // working task's steps has nothing to close them from, because the newest step arrives there.
    @Test
    fun aTaskIsToldInTheOrderInWhichItHappened() {
        val events = listOf(request(), started()) + step(1) + kestrel(KestrelLineKind.ASKED, "Which one?") + owner(OwnerLineKind.ANSWERED, "The first") +
            step(2) + step(3) + ended(0.9, 3, 124_000) + kestrel(KestrelLineKind.ANSWER, "Set the alarm.")
        val over = listOf(record(1).copy(end = EndReason.FINISHED))
        val now = OpenTask(1, TaskState.WORKING)

        val working = items(source(events.dropLast(2), live = true, opened = false, task = now))
        assertEquals(listOf("OwnerWords", "Work", "KestrelQuestion", "OwnerWords", "Work"), working.kinds())
        assertEquals(listOf(null to "1 step", TaskState.WORKING to "2 more steps so far"), working.works().map { it.state to it.text })
        assertEquals("Working, 2 more steps so far, expand", working.task().description)
        assertEquals("Row", items(source(events.dropLast(2), live = true, task = now)).kinds().last())

        val folded = items(source(events, records = over, opened = false))
        assertEquals(listOf("OwnerWords", "Work", "KestrelQuestion", "OwnerWords", "Work", "Answer"), folded.kinds())
        assertEquals(listOf(null to "1 step", TaskState.DONE to "2 more steps, 2 min 4 s in all"), folded.works().map { it.state to it.text })

        val open = items(source(events, records = over))
        assertEquals(listOf("OwnerWords", "Work", "Row", "WorkEnd", "KestrelQuestion", "OwnerWords", "Work", "Row", "Row", "Footer", "WorkEnd", "Answer"), open.kinds())
        assertEquals(listOf("$run/r1/0", "$run/r2/0", "$run/r3/0"), open.rows().map { it.key })
        assertEquals(open.works().map { it.key }, open.filterIsInstance<TranscriptItem.WorkEnd>().map { it.work })
        val one = items(source(listOf(request(), started()) + step(1) + ended(0.3, 1, 2_000) + kestrel(KestrelLineKind.ANSWER, "Done."), records = over, opened = false))
        assertEquals(listOf(TaskState.DONE to "1 step, 2 s"), one.works().map { it.state to it.text })
    }

    // The tap that the owner confirmed happened after his yes, so its row stands there, and his yes is there once.
    @Test
    fun aConfirmedStepStandsAfterTheQuestionAndItsAnswer() {
        val events = listOf(
            request(), started(), sent(1, 1), response(1, listOf("tap")), kestrel(KestrelLineKind.ASKED, "Send it?"), owner(OwnerLineKind.ANSWERED, "yes"),
            event(EventKind.CALL_DECIDED, TurnSummary(request = 1, call = "call-1-1", tool = "tap", decision = DecisionKind.CONFIRM, answer = DecisionAnswer.YES)),
            result(1, 1, "tap"), ended(0.3, 1, 2_000), kestrel(KestrelLineKind.ANSWER, "Sent."),
        )

        val done = items(source(events))

        assertEquals(listOf("OwnerWords", "KestrelQuestion", "OwnerWords", "Work", "Row", "Footer", "WorkEnd", "Answer"), done.kinds())
        val acting = items(source(events.take(7), live = true, task = OpenTask(1, TaskState.WORKING)))
        assertEquals(listOf("OwnerWords", "KestrelQuestion", "OwnerWords", "Work", "Row"), acting.kinds())
        // The question that Kestrel asks by a step of its own is what that step did.
        val asked = listOf(request(), started(), sent(1, 1), response(1, listOf("ask_user")), kestrel(KestrelLineKind.ASKED, "Which?"), owner(OwnerLineKind.ANSWERED, "A"), result(1, 1, "ask_user"))
        assertEquals(listOf("OwnerWords", "Work", "Row", "WorkEnd", "KestrelQuestion", "OwnerWords", "Work"), items(source(asked)).kinds())
    }

    // Main spec 11.7: a wait for a time is a thing of its own in the task's story, between the work before it and after it. Its
    // step, which is that wait, stands before the line, as a step that asks stands before its question.
    @Test
    fun aWaitForATimeStandsAtItsPlaceBetweenTwoStretchesOfWork() {
        val events = listOf(request(), started()) + step(1) +
            listOf(
                sent(2, 2), response(2, listOf("wait_for_time")), kestrel(KestrelLineKind.NOTE, "Waited until 14:33"),
                result(2, 2, "wait_for_time", words = "waited until 14:33; go on now. It is 14:33 now."),
            ) + step(3) + ended(0.9, 3, 4_000) + kestrel(KestrelLineKind.ANSWER, "Pressed it.")
        val over = listOf(record(1).copy(end = EndReason.FINISHED))

        val folded = items(source(events, records = over, opened = false))

        assertEquals(listOf("OwnerWords", "Work", "Note", "Work", "Answer"), folded.kinds())
        assertEquals("Waited until 14:33", folded.filterIsInstance<TranscriptItem.Note>().single().text)
        assertEquals(listOf(null to "2 steps", TaskState.DONE to "1 more step, 4 s in all"), folded.works().map { it.state to it.text })
        val before = items(source(events, records = over)).takeWhile { it !is TranscriptItem.Note }.rows()
        assertEquals("Waited for the time", before.last().text)
    }

    @Test
    fun aWaitForANotificationReadsAsOneItemToo() {
        val events = listOf(request(), started()) +
            listOf(
                sent(1, 1), response(1, listOf("wait_for_notification")), kestrel(KestrelLineKind.NOTE, "Waited for a message from Ana"),
                result(1, 1, "wait_for_notification", words = "the notification below came. It is 14:33 now."),
            ) + ended(0.3, 1, 2_000) + kestrel(KestrelLineKind.ANSWER, "Ana is late.")

        val shown = items(source(events, records = listOf(record(1).copy(end = EndReason.FINISHED))))

        assertEquals("Waited for a notification", shown.takeWhile { it !is TranscriptItem.Note }.rows().single().text)
        assertEquals("Waited for a message from Ana", shown.filterIsInstance<TranscriptItem.Note>().single().text)
    }

    // What really happens after the answer stands after it and says so.
    @Test
    fun workAfterTheAnswerStandsAfterItAndSaysSo() {
        val late = "8".repeat(32)
        val events = listOf(request(), started()) + step(1) + ended(0.3, 1, 2_000) + kestrel(KestrelLineKind.ANSWER, "Done.") +
            started(cause = RunCause.RESUME_INTERRUPTION, runId = late) + step(1, runId = late) + step(2, runId = late) + owner(OwnerLineKind.TOO_LATE, "And a car")

        val items = items(source(events, records = listOf(record(1).copy(end = EndReason.FINISHED)), opened = false))

        assertEquals(listOf("OwnerWords", "Work", "Answer", "Work", "OwnerWords"), items.kinds())
        assertEquals(TaskState.DONE to "After the answer: 2 steps", items.works().let { (first, second) -> first.state to second.text })
    }

    // A pause and its "continue" are one task's story, not new things that the owner asked for: he reads one request, one
    // state and one answer, and the pause stands among the steps, where it happened. What Kestrel had done when it paused comes
    // after its steps.
    @Test
    fun aTaskThatWasPausedAndContinuedStaysOneTaskWithOneState() {
        val resumed = "7".repeat(32)
        val report = "I stopped. I opened Viber. ${ConversationTexts.held(GoalHold.TOUCH)}"
        val paused = listOf(
            request(), started(), sent(1, 1), response(1, listOf("tap")), result(1, 1, "tap"), ended(0.3, 1, 2_000, end = EndReason.INTERRUPTED),
            kestrel(KestrelLineKind.SAID, report),
        )

        val held = items(source(paused, live = true, opened = false, task = OpenTask(1, TaskState.PAUSED)))
        assertEquals(listOf("OwnerWords", "Work", "KestrelWords"), held.kinds())
        assertEquals(TaskState.PAUSED to "1 step so far", held.task().state to held.task().text)
        val asking = paused + kestrel(KestrelLineKind.ASKED, ConversationTexts.CONTINUE_GOAL)
        assertEquals("the bar asks it", held, items(source(asking, live = true, opened = false, task = OpenTask(1, TaskState.PAUSED))))
        // The state says that it stopped and the buttons how to go on, so the report says neither again.
        assertEquals("So far: I opened Viber.", held.filterIsInstance<TranscriptItem.KestrelWords>().single().words.text)
        val plan = Checklist(listOf(ChecklistItem("c1", "Open Viber", ItemState.DONE, step = 1)))
        val planned = items(source(paused, live = true, opened = false, task = OpenTask(1, TaskState.PAUSED), records = listOf(record(1, checklist = plan))))
        assertTrue("a plan says better how far the task is", planned.none { it is TranscriptItem.KestrelWords })

        val events = paused + listOf(
            kestrel(KestrelLineKind.ASKED, ConversationTexts.CONTINUE_GOAL),
            owner(OwnerLineKind.CONTINUED, "continue", InputChannel.VOICE),
            started(cause = RunCause.RESUME_INTERRUPTION, runId = resumed), sent(1, 1, resumed), response(1, listOf("tap"), runId = resumed), result(1, 1, "tap", runId = resumed),
            kestrel(KestrelLineKind.SAID, "Almost there."), kestrel(KestrelLineKind.ANSWER, "Done."), ended(0.3, 1, 1_000, resumed),
        )
        val over = listOf(record(1).copy(end = EndReason.FINISHED))
        val done = items(source(events, records = over, opened = false))
        assertEquals(listOf("OwnerWords", "Work", "KestrelWords", "Work", "Answer"), done.kinds())
        assertEquals("Almost there.", done.filterIsInstance<TranscriptItem.KestrelWords>().single().words.text)
        assertEquals(listOf(null to "2 steps", TaskState.DONE to "2 steps in all, 3 s"), done.works().map { it.state to it.text })
        val moments = items(source(events, records = over)).moments()
        assertEquals(listOf(TranscriptWords.INTERRUPTED, "I opened Viber.", TranscriptWords.ASKED_TO_CONTINUE, TranscriptWords.CONTINUED_ALOUD), moments)
    }

    // The question that waits is on its card, with its buttons; the transcript says it once the owner has answered.
    @Test
    fun theQuestionThatWaitsIsOnlyOnItsCard() {
        val card = OwnerCard(4, "Which one?", listOf(CardChoice.Reply), question = 4, kind = QuestionKind.FREE)
        val asking = listOf(request(), started(), sent(1, 1), response(1, listOf("ask_user")), kestrel(KestrelLineKind.ASKED, "Which one?"))
        val waits = OpenTask(1, TaskState.WAITING_FOR_YOU)

        assertEquals(listOf("OwnerWords", "Work", "Card"), items(source(asking, live = true, opened = false, card = card, task = waits)).kinds())
        val answered = items(source(asking + owner(OwnerLineKind.ANSWERED, "The first"), live = true, opened = false, task = OpenTask(1, TaskState.WORKING)))
        assertEquals(listOf("OwnerWords", "Work", "KestrelQuestion", "OwnerWords", "Work"), answered.kinds())
        // Before the next step there is only the state, which opens nothing.
        assertEquals(listOf(null to "1 step", TaskState.WORKING to null), answered.works().map { it.state to it.text })
    }

    // The last events of a stopped task can come after the next request: each still stands in its own task.
    @Test
    fun aLateEventOfOneTaskStaysInItAfterTheNextTasksRequest() {
        val late = "8".repeat(32)
        val events = listOf(
            request(), started(), sent(1, 1), request(command = 2), response(1, listOf("tap")), result(1, 1, "tap"), kestrel(KestrelLineKind.ANSWER, "Stopped."),
            event(EventKind.RUN_STARTED, TurnSummary(runKind = RunKind.AGENT, cause = RunCause.COMMAND), command = 2, runId = late), kestrel(KestrelLineKind.ANSWER, "Done.", command = 2),
        )

        val items = items(source(events, records = listOf(record(1).copy(end = EndReason.CANCELLED), record(2).copy(end = EndReason.FINISHED)), opened = false))

        assertEquals(listOf("OwnerWords", "Work", "Answer", "OwnerWords", "Work", "Answer"), items.kinds())
        assertEquals(listOf(TaskState.STOPPED, TaskState.DONE), items.works().map { it.state })
    }

    // The state says that Kestrel couldn't do it, so the answer below it says only why.
    @Test
    fun aFailedTasksAnswerSaysOnlyWhy() {
        val events = listOf(request(), started(), ended(0.1, 1, 1_000, end = EndReason.FAILED_BY_MODEL), kestrel(KestrelLineKind.ANSWER, "I couldn't do it: the bank app asks for you."))

        val items = items(source(events, records = listOf(record(1).copy(end = EndReason.FAILED_BY_MODEL))))

        assertEquals("The bank app asks for you.", items.filterIsInstance<TranscriptItem.Answer>().single().words.text)
        assertEquals(TaskState.COULD_NOT, items.task().state)
    }

    // The window of a long task may hold only a part of it: a stretch keeps its line and its key there, the state stands only on
    // the last one, a stretch that the window cuts does not count what it cannot see, and the answer stays at its own place
    // after the steps, also when that is behind the window.
    @Test
    fun aPartOfALongTaskKeepsItsLinesAndItsOrder() {
        val events = listOf(request(), started()) + step(1) + step(2) + kestrel(KestrelLineKind.ASKED, "Which?") + owner(OwnerLineKind.ANSWERED, "A") +
            step(3) + step(4) + step(5) + ended(1.5, 5, 9_000) + kestrel(KestrelLineKind.ANSWER, "Set the alarm.")
        val outline = events.filter { it.kind in TranscriptStore.OUTLINE }
        val records = listOf(record(1).copy(end = EndReason.FINISHED, answer = "Set the alarm."))
        fun part(from: Int, to: Int) =
            items(source(events.subList(from, to), records = records, outline = outline, atStart = from == 0, atEnd = to == events.size))
        val keys = items(source(events, records = records)).works().map { it.key }

        val start = part(0, 8)
        assertEquals(listOf("OwnerWords", "Work", "Row", "Row", "Edge"), start.kinds())
        assertEquals(listOf(Triple(keys[0], null, "Steps")), start.works().map { Triple(it.key, it.state, it.text) })
        val middle = part(10, 16)
        assertEquals(listOf("Edge", "Work", "Row", "Row", "Edge"), middle.kinds())
        assertEquals(listOf(Triple(keys[1], TaskState.DONE, "5 steps in all, 9 s")), middle.works().map { Triple(it.key, it.state, it.text) })
        val end = part(events.size - 1, events.size)
        assertEquals(listOf("Edge", "Work", "Footer", "WorkEnd", "Answer"), end.kinds())
        assertEquals(keys[1], end.task().key)
    }

    // The list follows what happens, never what the owner opens.
    @Test
    fun onlySomethingNewChangesWhatTheListFollows() {
        val events = listOf(request(), started()) + step(1)
        fun newest(events: List<EventSummary>, opened: Boolean) = TranscriptItems.of(source(events, live = true, opened = opened, task = OpenTask(1, TaskState.WORKING))).newest

        assertEquals(newest(events, opened = false), newest(events, opened = true))
        assertTrue(newest(events, opened = true) != newest(events + sent(2, 2), opened = true))
    }

    // A plan whose every part is done says nothing that a checked result does not; one that is not done tells what is left.
    @Test
    fun aFinishedPlanGoesWithTheStepsAndAnUnfinishedOneStays() {
        fun kinds(state: ItemState, end: EndReason): List<String?> {
            val plan = Checklist(listOf(ChecklistItem("c1", "Open Viber", state)))
            val events = listOf(request(), started(), sent(1, 1), response(1, listOf("update_checklist")), result(1, 1, "update_checklist"), ended(0.1, 1, 1_000, end = end))
            return items(source(events, records = listOf(record(1, checklist = plan).copy(end = end)), opened = false)).kinds()
        }

        assertEquals(listOf("OwnerWords", "Work"), kinds(ItemState.DONE, EndReason.FINISHED))
        assertEquals(listOf("OwnerWords", "Work", "Checklist"), kinds(ItemState.SKIPPED, EndReason.FINISHED))
        assertEquals(listOf("OwnerWords", "Work", "Checklist"), kinds(ItemState.DONE, EndReason.UNVERIFIED))
    }

    @Test
    fun theTasksStateSaysHowItEndedByItsRecord() {
        fun answer(run: EndReason, record: EndReason, live: Boolean = false, text: String = "The answer.") = items(
            source(
                listOf(request(), started(), ended(0.1, 1, 1_000, end = run), kestrel(KestrelLineKind.ANSWER, text)),
                records = listOf(record(1).copy(end = record)),
                live = live,
            ),
        )
        fun state(run: EndReason, record: EndReason) = answer(run, record).task().state

        assertEquals(TaskState.DONE, state(EndReason.FINISHED, EndReason.FINISHED))
        assertEquals(TaskState.NOT_CHECKED, state(EndReason.UNVERIFIED, EndReason.UNVERIFIED))
        assertEquals(TaskState.STOPPED, state(EndReason.INTERRUPTED, EndReason.CANCELLED))
        assertEquals(TaskState.COULD_NOT, state(EndReason.STUCK, EndReason.STUCK))
        assertEquals(listOf(true, false), listOf(true, false).map { live -> answer(EndReason.FINISHED, EndReason.FINISHED, live).filterIsInstance<TranscriptItem.Answer>().single().newest })
        val long = answer(EndReason.UNVERIFIED, EndReason.UNVERIFIED, text = "x".repeat(Chunks.CHARS + 1))
        assertEquals(TaskState.NOT_CHECKED, long.task().state)
        // A reply without a run, such as to "remember", did nothing that could be checked.
        val remembered = items(source(listOf(request(), kestrel(KestrelLineKind.ANSWER, "I'll remember that.")), records = listOf(record(1).copy(end = EndReason.FINISHED))))
        assertEquals(TaskState.ANSWERED to null, remembered.task().state to remembered.task().text)
    }

    // Spec 22.2.1 items 2 and 4 (plan 8C): the input's row says how many of the owner's files the run used and lists them
    // when it is open; guidance that arrived is a row at its place, which lists its files when it is open.
    @Test
    fun theInputSaysWhichInstructionsItUsedAndAnArrivalSaysWhoseArrived() {
        val travel = GuidanceReference("instructions/travel.instructions.md", "r1")
        val telegram = GuidanceReference("instructions/telegram.instructions.md", "r2")
        val begun = listOf(request(), started())
        val input = event(EventKind.RUN_INPUT, TurnSummary(references = listOf(travel)))
        val done = step(1)
        val arrived = event(EventKind.GUIDANCE_ARRIVED, TurnSummary(afterStep = 1, references = listOf(telegram)))
        val events = begun + input + done + arrived

        val closed = items(source(events)).rows()
        val open = items(source(events, expanded = setOf("${input.seq}", "${arrived.seq}")))

        assertEquals("${TranscriptWords.INPUT} · used 1 instruction", closed.first().text)
        assertEquals("Read your instructions: telegram", closed.last().text)
        assertEquals(listOf(travel, telegram), open.filterIsInstance<TranscriptItem.Reference>().map { it.reference })
        assertEquals("travel · instructions/travel.instructions.md", TranscriptWords.reference(travel.path))
        assertEquals("${TranscriptWords.INPUT} · used 2 instructions", TranscriptWords.input(2))
        assertEquals(TranscriptWords.INPUT, TranscriptWords.input(0))
    }

    // Spec 22.2.1: a turn's parts in their order: the owner's words, the run's input, its steps, Kestrel's messages to the
    // model and words, a note, the final answer and the footer; every key is unique.
    @Test
    fun everyLineAndRunEventHasItsItemInTheTurnsOrderWithUniqueKeys() {
        val events = listOf(
            request(), started(), event(EventKind.RUN_INPUT, TurnSummary()), sent(1, 1), response(1, listOf("tap")), result(1, 1, "tap"),
            event(EventKind.MESSAGE_SENT, TurnSummary(message = MessageKind.STEERING, afterStep = 1, text = "also Ana")),
            kestrel(KestrelLineKind.SAID, "On it."), kestrel(KestrelLineKind.NOTE, "A note."), kestrel(KestrelLineKind.ANSWER, "Done."), ended(0.3, 1, 2_100),
        )

        val items = items(source(events))

        assertEquals(listOf("OwnerWords", "Work", "Row", "Row", "Row", "WorkEnd", "KestrelWords", "Note", "Work", "Footer", "WorkEnd", "Answer"), items.kinds())
        assertEquals(items.size, items.map { it.key }.distinct().size)
        assertEquals(listOf(TranscriptWords.INPUT, TranscriptWords.message(MessageKind.STEERING)), items.rows().filter { it.step == null }.map { it.text })
        assertEquals("GPT-6 Luna · 1 step · 2.1 s · 0.30 credits", items.filterIsInstance<TranscriptItem.Footer>().single().text)
    }

    // Review M3 of plan 8B: a rebuild for a new event parses only the new Markdown; the items that were there keep theirs.
    @Test
    fun aRebuildParsesOnlyTheMarkdownThatIsNew() {
        val parsed = mutableListOf<String>()
        val markdown = MarkdownTexts { text ->
            parsed += text
            MarkdownText.of(text)
        }
        val before = listOf(request(), kestrel(KestrelLineKind.SAID, "**On it.**"), kestrel(KestrelLineKind.ANSWER, "Done."))

        val first = items(source(before, markdown = markdown))
        val second = items(source(before + kestrel(KestrelLineKind.SAID, "More."), markdown = markdown))

        assertEquals(listOf("**On it.**", "Done.", "More."), parsed)
        assertEquals(first.filterIsInstance<TranscriptItem.KestrelWords>().first(), second.filterIsInstance<TranscriptItem.KestrelWords>().first())
    }

    // Spec 22.2.1: a step's row says in plain words what Kestrel did, with a description that TalkBack and Voice Access read;
    // its number, status, time and cost are the first line of what it opens into.
    @Test
    fun aStepRowSaysWhatKestrelDidAndOpensIntoItsNumberStatusTimeAndCost() {
        val request = sent(1, 4)
        val events = listOf(request(), started(), request, response(1, listOf("tap")), result(1, 4, "tap"))

        val row = items(source(events)).rows().single()

        assertEquals("$run/r1/0", row.key)
        assertEquals(4, row.step)
        assertEquals("Tapped \"Send\"", row.text)
        assertEquals(RowStatus.DONE to null, row.status to row.failed)
        assertEquals("Step 4, Tapped \"Send\", done, expand", row.description)
        assertEquals(listOf("Step 4 · done · 2.1 s · 0.30 credits"), items(source(events, expanded = setOf(row.key))).abouts())
    }

    // Spec 22.2.1: 3 or more steps in a row that only read the screen fold into one row, which expands to them; fewer stay.
    @Test
    fun threeOrMoreReadingStepsFoldIntoOneRowThatExpandsToThem() {
        val scroll = "scrolled down → more of the list."
        val events = mutableListOf(request(), started())
        val first = sent(1, 1)
        events += listOf(first, response(1, listOf("scroll")), result(1, 1, "scroll", words = scroll))
        for (step in 2..4) events += listOf(sent(step, step), response(step, listOf("scroll")), result(step, step, "scroll", words = scroll))
        events += listOf(sent(5, 5), response(5, listOf("tap")), result(5, 5, "tap"))
        for (step in 6..7) events += listOf(sent(step, step), response(step, listOf("scroll")), result(step, step, "scroll", words = scroll))
        val fold = "fold/$run/r1/0"

        val folded = items(source(events)).rows()
        val open = items(source(events, expanded = setOf(fold))).rows()

        assertEquals(listOf(TranscriptWords.fold(4), "Tapped \"Send\"", "Scrolled down", "Scrolled down"), folded.map { it.text })
        assertEquals(fold, folded.first().key)
        assertEquals(listOf(TranscriptWords.fold(4)) + List(4) { "Scrolled down" }, open.take(5).map { it.text })
        assertTrue(open.drop(1).take(4).all { it.nested })
    }

    // Spec 22.2.1 and 22.9.4: a routine's run, the agent's run after its failure and a resumed run each have their heading,
    // their steps restart their numbers, and every key stays unique.
    @Test
    fun aResumedRunAndARoutinesHandOverShowHeadingsAndTheirStepsKeepUniqueKeys() {
        val (routine, agent, resumed) = listOf("1".repeat(32), "2".repeat(32), "3".repeat(32))
        val events = listOf(
            request(),
            started(RunKind.ROUTINE, routine = "Viber late", runId = routine), result(null, 1, "tap", call = "routine-1", runId = routine), ended(0.0, 1, 500, routine),
            started(cause = RunCause.ROUTINE_FAILED, runId = agent), sent(1, 1, agent), response(1, listOf("tap"), runId = agent), result(1, 1, "tap", runId = agent), ended(0.3, 1, 2_000, agent),
            started(cause = RunCause.RESUME_RESTART, runId = resumed), sent(1, 1, resumed), response(1, listOf("tap"), runId = resumed), result(1, 1, "tap", runId = resumed),
        )

        val items = items(source(events))

        val headings = listOf("Steps of your routine 'Viber late'", "The routine didn't fit, so Kestrel went on by itself", "Steps after the restart")
        assertEquals(headings, items.filterIsInstance<TranscriptItem.RunHeading>().map { it.text })
        assertEquals(listOf(1, 1, 1), items.rows().map { it.step })
        assertEquals(items.size, items.map { it.key }.distinct().size)
    }

    // Spec 22.2.2 and 22.9.4: a reply with two calls, and a reply without a usable call that was asked again, each count
    // their cost once, on their own request.
    @Test
    fun aReplyWithTwoCallsAndAReplyWithoutAUsableCallEachCountTheirCostOnce() {
        val events = listOf(
            request(), started(),
            sent(1, 1), response(1, listOf("say", "say"), credits = 0.5), result(1, 1, "say", words = "said."),
            result(1, 1, "say", CallStatus.NOT_RUN, words = "not run", call = "call-1-1b"),
            sent(2, 2), response(2, emptyList(), credits = 0.3),
            event(EventKind.MESSAGE_SENT, TurnSummary(message = MessageKind.REPROMPT, afterStep = 1, text = "Call one tool.")),
            kestrel(KestrelLineKind.ANSWER, "Done."), ended(0.8, 2, 4_000),
        )

        val steps = items(source(events)).rows().filter { it.step != null }
        val open = items(source(events, expanded = steps.map { it.key }.toSet()))

        assertEquals(listOf("Step 1 · done · 2.1 s · 0.50 credits", "Step 1 · not run · 0.3 s", "Step 2 · invalid call · 1.8 s · 0.30 credits"), open.abouts())
        assertEquals(listOf(RowStatus.DONE, RowStatus.NOT_RUN, RowStatus.INVALID), steps.map { it.status })
        assertEquals(TranscriptWords.NO_USABLE_CALL, steps.last().text)
    }

    // Spec 22.2.4: while a step waits for its model, its row says so with when it was sent, from which the screen counts
    // its seconds, and its description says it once; while it acts, it names the action. A request that got no response
    // is a failed row once its run cannot work any more, as in a past conversation.
    @Test
    fun aLiveStepWaitsForItsModelFromWhenItWasSentAndThenActs() {
        val waiting = listOf(request(), started(), sent(1, 1, at = 10_000))
        val acting = waiting + response(1, listOf("tap"))

        val row = items(source(waiting, live = true)).rows().single()
        val running = items(source(acting, live = true)).rows().single()
        val past = items(source(waiting, live = false)).rows().single()

        assertEquals(Triple(TranscriptWords.WAITING, RowStatus.WAITING, 10_000L), Triple(row.text, row.status, row.waitingSince))
        assertEquals("Step 1, ${TranscriptWords.WAITING}, expand", row.description)
        assertEquals(TranscriptWords.ACTING to RowStatus.RUNNING, running.text to running.status)
        assertEquals(Triple(TranscriptWords.NO_RESPONSE, RowStatus.FAILED, null), Triple(past.text, past.status, past.waitingSince))
    }

    // Plan 8B: a run that the end of Kestrel's process cut has an interrupted end: in the open conversation it no longer
    // waits, its request without a response is a failed row, the transcript says where it was interrupted, and its known
    // cost counts in the footer; the resumed run is a run of its own.
    @Test
    fun aRunThatARestartInterruptedSaysSoAndNoLongerWaits() {
        val resumed = "7".repeat(32)
        val events = listOf(
            request(), started(), sent(1, 1), response(1, listOf("tap"), credits = 0.4), result(1, 1, "tap"), sent(2, 2, at = 5_000),
            ended(0.4, 1, 2_100, end = EndReason.INTERRUPTED),
            started(cause = RunCause.RESUME_RESTART, runId = resumed), sent(1, 1, resumed), response(1, listOf("tap"), credits = 0.3, runId = resumed),
            result(1, 1, "tap", runId = resumed), kestrel(KestrelLineKind.ANSWER, "Done."), ended(0.3, 1, 1_000, resumed),
        )

        val items = items(source(events, live = true))
        val steps = items.rows().filter { it.step != null }

        assertEquals(listOf(RowStatus.DONE, RowStatus.FAILED, RowStatus.DONE), steps.map { it.status })
        assertEquals(TranscriptWords.NO_RESPONSE, steps[1].text)
        assertTrue(steps.none { it.waitingSince != null })
        val notice = items.indexOfFirst { it is TranscriptItem.Moment && it.text == TranscriptWords.INTERRUPTED }
        assertTrue(items[notice + 1] is TranscriptItem.RunHeading)
        assertTrue(items.filterIsInstance<TranscriptItem.Footer>().single().text.endsWith(TranscriptWords.cost(CostUnit.CREDITS, 0.4 + 0.3, 0, estimated = false)))
    }

    // Plan 8B: a step row's key is its step's own, its run and its request, so that it keeps its key and its expanded
    // state whichever of its events the window holds.
    @Test
    fun aStepRowKeepsItsKeyWhenItsRequestLeavesTheWindow() {
        val request = sent(1, 1)
        val reply = response(1, listOf("tap"))
        val done = result(1, 1, "tap")
        val row = "$run/r1/0"

        val whole = items(source(listOf(request(), started(), request, reply, done), expanded = setOf(row))).rows().single()
        val cut = items(source(listOf(reply, done), expanded = setOf(row), atStart = false)).rows().single()

        assertEquals(row to row, whole.key to cut.key)
        assertTrue(whole.expanded && cut.expanded)
    }

    // Spec 22.2.4: the page names the events that each open row reads, and an item inside a row reads its row's, so the
    // screen asks the cache only for the rows that it shows.
    @Test
    fun thePageNamesTheEventsThatEachOpenRowReadsByTheRowsKey() {
        val first = listOf(sent(1, 1), response(1, listOf("tap")), result(1, 1, "tap"))
        val second = listOf(sent(2, 2), response(2, listOf("tap")), result(2, 2, "tap"))
        val rows = setOf("$run/r1/0", "$run/r2/0")

        val page = TranscriptItems.of(source(listOf(request(), started()) + first + second, expanded = rows))

        assertEquals(first.map { it.seq }.toSet(), page.seqs(listOf("$run/r1/0/observation/0")))
        assertEquals(second.map { it.seq }.toSet(), page.seqs(listOf("$run/r2/0")))
        assertTrue(page.seqs(listOf("${first.first().seq}", TranscriptItems.EDGE_BEFORE)).isEmpty())
    }

    // Spec 22.2.4: the open card is the items' last while the window holds the conversation's end; otherwise it is not
    // among them, and the screen puts it below the list.
    @Test
    fun theOpenCardIsTheLastItemOnlyWhileTheWindowHoldsTheEnd() {
        val card = OwnerCard(4, "Which time?", listOf(CardChoice.Reply), question = 4, kind = QuestionKind.FREE)
        val events = listOf(request(), started(), sent(1, 1))

        val atEnd = TranscriptItems.of(source(events, card = card))
        val reading = TranscriptItems.of(source(events, card = card, atEnd = false))

        assertEquals(TranscriptItem.Card("card/4", card), atEnd.items.last())
        assertTrue(TranscriptItems.isCardKey(atEnd.items.last().key))
        assertTrue(reading.items.none { it is TranscriptItem.Card })
    }

    // Plan 8B: a row that the owner expanded inside a fold that is collapsed builds no expansion, so it reads no details.
    @Test
    fun aRowExpandedInsideACollapsedFoldReadsNothing() {
        val events = mutableListOf(request(), started())
        for (step in 1..3) events += listOf(sent(step, step), response(step, listOf("scroll")), result(step, step, "scroll", words = "scrolled down."))
        val row = "$run/r2/0"

        val folded = TranscriptItems.of(source(events, expanded = setOf(row)))
        val open = TranscriptItems.of(source(events, expanded = setOf(row, "fold/$run/r1/0")))

        assertTrue(folded.seqs(listOf(row)).isEmpty())
        assertTrue(folded.items.none { it is TranscriptItem.Detail })
        assertEquals(events.subList(5, 8).map { it.seq }.toSet(), open.seqs(listOf(row)))
    }

    // Spec 22.2.1: a cancelled step, and a request that got no response, each say so.
    @Test
    fun aCancelledStepAndARequestThatFailedSaySo() {
        val events = listOf(
            request(), started(), sent(1, 1), response(1, listOf("tap")), result(1, 1, "tap", CallStatus.CANCELLED),
            sent(2, 2), event(EventKind.REQUEST_FAILED, TurnSummary(request = 2, failure = RequestFailure.TIMEOUT)),
            sent(3, 3), event(EventKind.REQUEST_FAILED, TurnSummary(request = 3, failure = RequestFailure.CANCELLED)),
        )

        val rows = items(source(events)).rows()

        assertEquals(RowStatus.CANCELLED, rows[0].status)
        assertEquals(TranscriptWords.requestFailed(RequestFailure.TIMEOUT) to RowStatus.FAILED, rows[1].text to rows[1].status)
        // A request that the end of the task cut is no failure.
        assertEquals(TranscriptWords.CUT to RowStatus.CANCELLED, rows[2].text to rows[2].status)
    }

    // Spec 22.2.1: an expanded row shows what the model sent with its text and thinking, the safety check's decision, what
    // the model got back in chunks, and the request's timing and cost with the steps that it carried shrunk.
    @Test
    fun anExpandedRowShowsWhatTheModelSentWasDecidedAndGotBackInChunks() {
        val request = sent(1, 3)
        val reply = response(1, listOf("tap"))
        val decided = event(EventKind.CALL_DECIDED, TurnSummary(request = 1, call = "call-1-3", tool = "tap", decision = DecisionKind.CONFIRM, answer = DecisionAnswer.YES))
        val done = result(1, 3, "tap")
        val row = "$run/r1/0"
        val body = (1..100).joinToString("\n") { "[$it] Text \"Row $it\"" }
        val details = mapOf(
            request.seq to readable(TurnEvent.RequestSent(run, 1, 3, ModelRole.LIGHTWEIGHT, "gpt-6-luna", shrunk = listOf(0, 1, 2), leftOut = 2, name = "GPT-6 Luna")),
            reply.seq to readable(
                TurnEvent.ResponseReceived(
                    run, 1, 1_800, "I'll **send** it.", ThinkingKind.SUMMARY, "Send it now.", listOf(ModelCall("call-1-3", "tap", buildJsonObject { put("label", JsonPrimitive("Send")) })),
                    null, StopReason.TOOL_CALL, TokenUsage(1_000, 50, 500, 0, 0, estimated = false), 0.3, 0.003, costEstimated = false, hidden = true,
                ),
            ),
            decided.seq to readable(TurnEvent.CallDecided(run, "call-1-3", 1, "tap", "sending", DecisionKind.CONFIRM, "Send it to Mila?", DecisionAnswer.YES)),
            done.seq to readable(TurnEvent.ResultSent(run, "call-1-3", 1, 3, "tap", CallStatus.DONE, "Result (step 3): tapped \"Send\" (Button) → another screen.", body, false, 300)),
        )

        val page = TranscriptItems.of(source(listOf(request(), started(), request, reply, decided, done), expanded = setOf(row), details = details))
        val blocks = page.items.filterIsInstance<TranscriptItem.Block>().associateBy { it.key }

        assertTrue(page.items.none { it is TranscriptItem.Detail && it.text == TranscriptWords.LOADING })
        assertTrue(blocks.getValue("$row/arguments").copy!!.contains("\"label\": \"Send\""))
        assertTrue(page.items.any { it is TranscriptItem.ModelText && it.words.text == "I'll **send** it." && it.words.blocks.isNotEmpty() })
        assertTrue(page.items.any { it is TranscriptItem.Detail && it.text == TranscriptTexts.HIDDEN })
        assertTrue(page.items.rows().any { it.key == "$row/thinking" && it.text == TranscriptWords.THINKING && !it.expanded })
        assertTrue(blocks.getValue("$row/decision").copy!!.contains("Send it to Mila?"))
        assertEquals(listOf("$row/observation/0", "$row/observation/1", "$row/observation/2"), page.items.filterIsInstance<TranscriptItem.Chunk>().map { it.key }.filter { "/observation/" in it })
        val timing = blocks.getValue("$row/timing").copy!!
        assertTrue(timing, Regex("""Asked GPT-6 Luna \(lightweight\) at \d{1,2}:\d{2}:\d{2} [AP]M""").containsMatchIn(timing))
        assertTrue(timing.contains(TranscriptWords.shrunk(listOf(0, 1, 2))))
        assertTrue(timing.contains(TranscriptWords.leftOut(2)))
        assertEquals("This request carried the first screen and steps 1–2 as their one-line summaries.", TranscriptWords.shrunk(listOf(0, 1, 2)))
    }

    // Plan 9A, Task 6, behaviour 2: the request after a compaction names, once, the steps that it carried shrunk or left
    // out, in the ranges of the shrunk steps' sentence, and the budget that the compaction kept to; the next request, which
    // needed no compaction, carries the same steps and does not name it again.
    @Test
    fun theRequestAfterACompactionSaysOnceWhichStepsKestrelShortened() {
        assertEquals("Kestrel shortened steps 1–24 to stay within 272,000 tokens.", TranscriptWords.compacted((1..24).toList(), 272_000))
        assertEquals("Kestrel shortened the first screen and steps 1–4, 7–8 to stay within 400,000 tokens.", TranscriptWords.compacted(listOf(0, 4, 1, 2, 3, 7, 8), 400_000))
        assertEquals("Kestrel shortened step 3 to stay within 272,000 tokens.", TranscriptWords.compacted(listOf(3), 272_000))
        val after = TurnEvent.RequestSent(
            run, 1, 9, ModelRole.LIGHTWEIGHT, "gpt-6-luna", shrunk = listOf(0, 1, 2, 3, 4), leftOut = 2, name = "GPT-6 Luna",
            leftOutSteps = listOf(7, 8), budget = 272_000, compactedAt = 272_000,
        )
        val next = after.copy(request = 2, step = 10, compactedAt = null)
        val sentence = TranscriptWords.compacted(listOf(0, 1, 2, 3, 4, 7, 8), 272_000)

        val (first, second) = timings(after, next)

        assertEquals(listOf(sentence, TranscriptWords.shrunk(after.shrunk), TranscriptWords.leftOut(2)), first.takeLast(3))
        assertEquals(1, (first + second).count { it == sentence })
        assertEquals(listOf(TranscriptWords.budget(272_000, chosen = false), TranscriptWords.shrunk(after.shrunk), TranscriptWords.leftOut(2)), second.takeLast(3))
    }

    // Plan 9A, Task 6, behaviour 3: a request that 1.2.1 stored, without the budget and the compaction, reads back through the
    // store's codec with null and false, and its row names neither the budget nor a compaction.
    @Test
    fun aRequestStoredBy121ReadsWithoutABudgetOrACompactionAndNamesNeither() {
        val stored = """{"v":1,"cut":0,"event":{"type":"run","event":{"type":"request-sent","run":"$run","request":1,"step":3,""" +
            """"role":"lightweight","model":"gpt-6-luna","shrunk":[0,1,2],"leftOut":2,"name":"GPT-6 Luna"}}}"""

        val decoded = checkNotNull(TranscriptCodec.details(deflated(stored))) { "The stored form of 1.2.1 no longer reads" }
        val read = (decoded.event as TranscriptEvent.Run).event as TurnEvent.RequestSent

        assertEquals(listOf(null, false, null, emptyList<Int>()), listOf(read.budget, read.budgetChosen, read.compactedAt, read.leftOutSteps))
        val lines = timings(read).single()
        assertEquals(listOf(TranscriptWords.shrunk(listOf(0, 1, 2)), TranscriptWords.leftOut(2)), lines.takeLast(2))
        assertTrue("$lines", lines.none { it.startsWith("History budget") || it.startsWith("Kestrel shortened") })
    }

    // Plan 9A, Task 6, behaviour 4: an expanded request names the history budget in force, Automatic's and the owner's alike.
    @Test
    fun anExpandedRequestNamesTheHistoryBudgetInForceAutomaticOrChosen() {
        assertEquals("History budget: 272,000 tokens (automatic)", TranscriptWords.budget(272_000, chosen = false))
        assertEquals("History budget: 100,000 tokens (your choice)", TranscriptWords.budget(100_000, chosen = true))
        val automatic = TurnEvent.RequestSent(run, 1, 1, ModelRole.LIGHTWEIGHT, "gpt-6-luna", name = "GPT-6 Luna", budget = 272_000)
        val chosen = automatic.copy(request = 2, step = 2, budget = 100_000, budgetChosen = true)

        val (first, second) = timings(automatic, chosen)

        assertEquals(TranscriptWords.budget(272_000, chosen = false), first.last())
        assertEquals(TranscriptWords.budget(100_000, chosen = true), second.last())
    }

    private fun deflated(text: String): ByteArray {
        val deflater = Deflater()
        try {
            deflater.setInput(text.encodeToByteArray())
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(1_024)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    // Spec 22.2.3 and 22.2.4: details that the cache does not hold yet say "Loading…", details that the bound removed or cut
    // say so with their sentences, and details whose read failed say that instead of "Loading…".
    @Test
    fun detailsNotReadYetAreLoadingAndTheBoundsAndAFailedReadSayTheirSentences() {
        val request = sent(1, 1)
        val reply = response(1, listOf("tap"))
        val done = result(1, 1, "tap")
        val events = listOf(request(), started(), request, reply, done)
        val row = "$run/r1/0"
        val cut = TurnEvent.ResponseReceived(
            run, 1, 1_800, null, ThinkingKind.NONE, null, emptyList(), null, StopReason.TOOL_CALL, TokenUsage.NONE, 0.3, 0.003, costEstimated = false, hidden = false,
        )

        val waiting = TranscriptItems.of(source(events, expanded = setOf(row)))
        val bounded = TranscriptItems.of(source(events, expanded = setOf(row), details = mapOf(request.seq to EventDetails.Gone, reply.seq to readable(cut, cut = 12), done.seq to EventDetails.Removed)))
        val failed = TranscriptItems.of(source(events, expanded = setOf(row), failed = setOf(request.seq, reply.seq, done.seq)))

        assertEquals(setOf(request.seq, reply.seq, done.seq), waiting.seqs(listOf(row)))
        assertTrue(waiting.items.any { it is TranscriptItem.Detail && it.text == TranscriptWords.LOADING })
        val sentences = bounded.items.filterIsInstance<TranscriptItem.Detail>().map { it.text }
        assertTrue(sentences.containsAll(listOf(TranscriptWords.GONE, TranscriptTexts.cut(12), TranscriptTexts.REMOVED)))
        assertTrue(sentences.none { it == TranscriptWords.LOADING })
        val unread = failed.items.filterIsInstance<TranscriptItem.Detail>().map { it.text }
        assertTrue(TranscriptWords.READ_FAILED in unread && TranscriptWords.LOADING !in unread)
    }

    // Spec 22.2.1: the plan stands as it is now, below the task's last steps, and a pinned model that fell back says so once.
    @Test
    fun thePlanStandsBelowTheTasksLastStepsAndAFallBackIsSaidOnce() {
        val checklist = Checklist(listOf(ChecklistItem("c1", "Open Viber", ItemState.DONE, step = 1)))
        val events = listOf(
            request(), started(choice = RunChoice.FELL_BACK), sent(1, 1), response(1, listOf("update_checklist")), result(1, 1, "update_checklist", words = "saved."),
            started(cause = RunCause.RESUME_LIMIT, choice = RunChoice.FELL_BACK, runId = "4".repeat(32)),
        )

        val items = items(source(events, records = listOf(record(1, checklist = checklist))))

        assertEquals(TranscriptItem.Checklist("checklist/1", listOf(ChecklistRow("Open Viber", ItemState.DONE)), done = 1), items.last())
        assertEquals(1, items.count { it is TranscriptItem.Notice && it.text == TranscriptWords.FELL_BACK })
    }

    // Spec 22.2.1: a screenshot shows only while its run is in memory; afterwards the row keeps only the sentence.
    @Test
    fun aScreenshotShowsOnlyWhileItsRunLives() {
        val request = sent(1, 1)
        val done = result(1, 1, "look_closer", words = "look_closer sent a screenshot.")
        val events = listOf(request(), started(), request, response(1, listOf("look_closer")), done)
        val details = mapOf(done.seq to readable(TurnEvent.ResultSent(run, "call-1-1", 1, 1, "look_closer", CallStatus.DONE, "Result (step 1): look_closer sent a screenshot.", null, true, 900)))
        val row = "$run/r1/0"

        val live = items(source(events, expanded = setOf(row), details = details, screenshots = { r, c -> r == run && c == "call-1-1" }))
        val gone = items(source(events, expanded = setOf(row), details = details))

        assertTrue(live.any { it is TranscriptItem.Screenshot && it.run == run && it.call == "call-1-1" })
        assertTrue(gone.none { it is TranscriptItem.Screenshot })
        assertTrue(gone.any { it is TranscriptItem.Detail && it.text == TranscriptWords.SCREENSHOT_SENT })
    }

    // A command from before plan 8A shows its record as before: the owner's command, what the record's bounds left out,
    // Kestrel's lines, the owner's answers, steering, words too late and "continue", the notes, the checklist and the
    // answer; no item prints a word (plan 8B; it was `TranscriptTest`'s).
    @Test
    fun aCommandFromBeforePlan8AShowsItsRecordInOrderAndPrintsNoWords() {
        val record = CommandRecord(
            number = 1,
            atWall = 1_000,
            channel = InputChannel.VOICE,
            request = "Plan the trip",
            lines = listOf(
                RecordLine(LineKind.KESTREL_ASKED, "Which day?"),
                RecordLine(LineKind.OWNER_ANSWERED, "Friday", InputChannel.TEXT),
                RecordLine(LineKind.KESTREL_SAID, "On it."),
                RecordLine(LineKind.OWNER_STEERED, "Also book a hotel", InputChannel.VOICE),
                RecordLine(LineKind.OWNER_TOO_LATE, "And a car", InputChannel.VOICE),
                RecordLine(LineKind.OWNER_CONTINUED, "continue", InputChannel.TEXT),
                RecordLine(LineKind.NOTE, "A routine ran"),
            ),
            droppedLines = 2,
            answer = "Done.",
            checklist = Checklist(listOf(ChecklistItem("c1", "Find a train", ItemState.DONE, step = 1))),
        )

        val items = items(source(emptyList(), records = listOf(record), firstEventCommand = null))

        assertEquals(
            listOf("OwnerWords", "LeftOut", "KestrelQuestion", "OwnerWords", "KestrelWords", "OwnerWords", "OwnerWords", "Moment", "Note", "Work", "Checklist", "Answer"),
            items.kinds(),
        )
        assertEquals(
            listOf(OwnerLine.COMMAND, OwnerLine.ANSWER, OwnerLine.STEERING, OwnerLine.TOO_LATE),
            items.filterIsInstance<TranscriptItem.OwnerWords>().map { it.kind },
        )
        assertFalse(items.joinToString().let { it.contains("trip") || it.contains("Friday") || it.contains("train") })
    }

    // A command stored before plan 8A has no events: it is drawn from its record; the line where the conversation was
    // continued stands before the first command after it, and the line where it ended comes last.
    @Test
    fun turnsBeforeTheFirstEventAreDrawnFromTheirRecordsAndTheContinuedAndEndedLinesStand() {
        val events = listOf(request(command = 2, at = 5_000), kestrel(KestrelLineKind.ANSWER, "Done.", command = 2))

        val items = items(source(events, records = listOf(record(1), record(2, at = 5_000)), firstEventCommand = 2, continuedAtWall = 4_000, endedAtWall = 9_000))

        assertEquals("record/1/request", items.first().key)
        val continued = items.indexOfFirst { it is TranscriptItem.Continued }
        assertTrue(items[continued + 1] is TranscriptItem.OwnerWords && items[continued + 1].key == "${events.first().seq}")
        assertEquals(TranscriptItem.Ended("ended", 9_000), items.last())
    }

    // Spec 22.2.4: the edges where more pages are begin and end the list.
    @Test
    fun theEdgesBeginAndEndTheList() {
        val events = listOf(request(), kestrel(KestrelLineKind.SAID, "On it."))

        val middle = items(source(events, atStart = false, atEnd = false))

        assertEquals(TranscriptItems.EDGE_BEFORE to TranscriptItems.EDGE_AFTER, middle.first().key to middle.last().key)
    }

    // Spec 22.2.5; plan 8B: Kestrel's words and answers are parsed as Markdown where the items are built, a longer text than
    // a chunk is drawn as plain chunks, and Kestrel's question shows without the model's marks, as its card does.
    @Test
    fun wordsAreParsedWhereTheItemsAreBuiltWithinAChunkAndQuestionsHaveNoMarks() {
        val long = "word ".repeat(Chunks.CHARS / 5 + 10)
        val events = listOf(request(), kestrel(KestrelLineKind.ASKED, "Send **it** to `Mila`?"), kestrel(KestrelLineKind.SAID, "**On it.**"), kestrel(KestrelLineKind.SAID, long))

        val items = items(source(events, records = listOf(record(1).copy(answer = long)), firstEventCommand = 2))

        assertEquals("Send it to Mila?", items.filterIsInstance<TranscriptItem.KestrelQuestion>().single().text)
        assertTrue(items.filterIsInstance<TranscriptItem.KestrelWords>().single().words.blocks.isNotEmpty())
        val chunks = items.filterIsInstance<TranscriptItem.Chunk>()
        assertTrue(chunks.none { it.mono } && chunks.all { it.text.length <= Chunks.CHARS })
        assertEquals(listOf("record/1/answer", "${events.last().seq}"), chunks.map { it.key.substringBeforeLast('/') }.distinct())
        assertTrue(items.none { it is TranscriptItem.Answer })
    }

    // Spec 22.2.6 and 10.6: the conversation's total adds each run's cost in its own unit, with the steps.
    @Test
    fun theTotalAddsEveryRunsCostInItsUnit() {
        val (credits, dollars) = listOf("5".repeat(32), "6".repeat(32))
        val runs = listOf(
            started(runId = credits), ended(1.2, 5, 1_000, credits),
            started(runId = dollars, cost = CostUnit.DOLLARS), ended(3.0, 4, 1_000, dollars),
        )

        assertEquals("Total: 1.20 credits · \$0.0300 · 9 steps", TranscriptItems.total(runs))
        assertEquals(null, TranscriptItems.total(emptyList()))
    }

    // Spec 22.8.1 (plan 8E): a turn's suggestions are one card after its final answer, keyed by their event, in the order
    // that the engine stores them (the answer first, then the suggestions).
    @Test
    fun aTurnsSuggestionsAreOneCardAfterItsAnswer() {
        val turn = listOf(request(), started(), kestrel(KestrelLineKind.ANSWER, "Done."), ended(0.3, 1, 2_100))
        seq = 8
        val suggested = event(EventKind.SUGGESTED, TurnSummary.of(TranscriptEvent.Suggested(listOf("s1", "s2")), 0), runId = null)

        val items = items(source(turn + suggested))

        assertEquals(9L, suggested.seq)
        assertEquals(listOf("OwnerWords", "Work", "Footer", "WorkEnd", "Answer", "Suggestions"), items.kinds())
        assertEquals(TranscriptItem.Suggestions(key = "9", ids = listOf("s1", "s2")), items.last())
    }
}
