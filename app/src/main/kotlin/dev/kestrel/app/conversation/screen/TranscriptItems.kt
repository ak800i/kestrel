package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.port.ClockForm
import dev.kestrel.agent.tools.Tools
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.CostUnit
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.agent.transcript.ThinkingKind
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.app.agent.AgentTexts
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.conversation.markdown.MarkdownBlocks
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.model.TaskOutcome
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.KestrelLineKind
import dev.kestrel.conversation.transcript.OwnerLineKind
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.conversation.transcript.TranscriptTexts
import dev.kestrel.conversation.transcript.TurnSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.time.ZoneId
import dev.kestrel.agent.goal.Checklist as GoalChecklist

/**
 * What [TranscriptItems.of] reads (spec 22.2.4; plan 8B), as plain values: the [events] of the window that the pager holds,
 * in their order, whether it holds the conversation's first ([atStart]) and newest ([atEnd]) events, every start and end of
 * its [runs], its [records], the command of its first event ([firstEventCommand]; null without events), where it was
 * continued and ended, the [expanded] keys, the [details] that the cache holds by `seq` and those whose read [failed], the
 * open question's [card], how the conversation's open [task] stands, whether it is the open conversation ([live]), the [zone] and the [form] of its times, whether a run's screenshot is still in
 * memory ([screenshots]), and the transcript's parsed Markdown ([markdown]), which every build of its items shares. In the
 * open conversation a run without an end still works: every run of this process gets its end, and the restore ends those
 * that the end of an earlier process cut (plan 8B). toString prints only counts.
 */
internal class TranscriptSource(
    val events: List<EventSummary>,
    val atStart: Boolean,
    val atEnd: Boolean,
    val runs: List<EventSummary>,
    val records: List<CommandRecord>,
    val firstEventCommand: Int?,
    val continuedAtWall: Long?,
    val endedAtWall: Long?,
    val expanded: Set<String>,
    val details: Map<Long, EventDetails>,
    val failed: Set<Long>,
    val card: OwnerCard?,
    val task: OpenTask?,
    val live: Boolean,
    val zone: ZoneId,
    val form: ClockForm,
    val screenshots: (run: String, call: String) -> Boolean,
    val markdown: MarkdownTexts,
) {
    override fun toString(): String =
        "TranscriptSource(events=${events.size}, runs=${runs.size}, records=${records.size}, expanded=${expanded.size}, details=${details.size}, " +
            "failed=${failed.size})"
}

/**
 * The items, with the open card as their last only while the window holds the conversation's end, and the events that
 * each expanded row on them reads, by the row's key ([reads]).
 */
internal class TranscriptPage(val items: List<TranscriptItem>, val reads: Map<String, Set<Long>>) {
    /**
     * The events that the items of [keys] read: an item inside an expanded row reads its row's, which its key begins with
     * (`<row>/observation/3`), so the screen asks the cache for the rows that it shows.
     */
    fun seqs(keys: Collection<String>): Set<Long> = keys.flatMapTo(HashSet()) { key ->
        generateSequence(key) { it.substringBeforeLast('/', "").takeIf(String::isNotEmpty) }.firstNotNullOfOrNull(reads::get).orEmpty()
    }

    override fun toString(): String = "TranscriptPage(items=${items.size}, reads=${reads.size})"
}

/**
 * The transcript's items (spec 22.2.1 and 22.2.4; plan 8B): one plain function from what the screen holds to a flat list of
 * keyed items, which the conversation screen and a past conversation's page draw in one lazy list. Each command is one task
 * to the owner, always told in the same order: what he and Kestrel said, how the task stands ([TranscriptItem.Task]), its
 * result, and one row for everything that Kestrel did for it, its pauses and its footer included, which opens into it
 * ([TranscriptItem.Work]). [total] is the conversation's cost.
 */
internal object TranscriptItems {
    /** The tools whose steps only read the screen, which fold (spec 22.2.1). */
    val READING: Set<String> = setOf(Tools.SCROLL, Tools.WAIT, Tools.BACK, Tools.LOOK_CLOSER)

    /** How many reading steps in a row fold. */
    const val FOLD_FROM = 3

    /** The keys of the edges before and after the window, which load the next page when they come into view. */
    const val EDGE_BEFORE = "edge/before"
    const val EDGE_AFTER = "edge/after"

    /** The key of [card]'s item, the list's last while the window holds the conversation's end. */
    fun cardKey(card: OwnerCard): String = "$CARD/${card.key}"

    /** Whether [key] is an open card's item's. */
    fun isCardKey(key: String): Boolean = key.startsWith("$CARD/")

    /** What the key of a task's state begins with, before its command's number. */
    const val TASK = "task"

    /** What the key of a task's work begins with, before its command's number. */
    const val WORK = "worked"

    private const val CARD = "card"

    fun of(source: TranscriptSource): TranscriptPage = Builder(source).build()

    /** The conversation's total in the header (spec 22.2.6): each unit's cost and the steps; null before a run ended. */
    fun total(runs: List<EventSummary>): String? {
        val ends = ends(runs) { true }
        if (ends.isEmpty()) return null
        return TranscriptWords.total(costs(ends, units(runs)), ends.sumOf { it.summary?.steps ?: 0 })
    }

    /** Command [command]'s footer (spec 22.2.1, item 8): its models, steps, working time and cost; null without an ended run. */
    fun footer(command: Int, runs: List<EventSummary>): String? {
        val ends = ends(runs) { it.command == command }
        if (ends.isEmpty()) return null
        return TranscriptWords.footer(
            ends.flatMap { it.summary?.models.orEmpty() }.distinct(),
            ends.sumOf { it.summary?.steps ?: 0 },
            ends.sumOf { it.summary?.millis ?: 0L },
            costs(ends, units(runs)),
        ) + ends.mapNotNull { it.summary?.modelSwitch }.joinToString("") { "\n${it.fields()}" }
    }

    /** The ends of command [command]'s runs. */
    fun ended(command: Int, runs: List<EventSummary>): List<TurnSummary> = ends(runs) { it.command == command }.mapNotNull { it.summary }

    /** Each run's cost unit, by its start. */
    fun units(runs: List<EventSummary>): Map<String, CostUnit> =
        runs.filter { it.kind == EventKind.RUN_STARTED }.mapNotNull { start -> start.runId?.let { it to (start.summary?.cost ?: CostUnit.CREDITS) } }.toMap()

    private fun ends(runs: List<EventSummary>, which: (EventSummary) -> Boolean) =
        runs.filter { it.kind == EventKind.RUN_ENDED && it.summary != null && which(it) }

    // Each unit's sum, in the order of the runs that first used it.
    private fun costs(ends: List<EventSummary>, units: Map<String, CostUnit>): String =
        ends.groupBy { end -> end.runId?.let(units::get) ?: CostUnit.CREDITS }.map { (unit, runs) ->
            TranscriptWords.cost(
                unit,
                runs.sumOf { it.summary?.credits ?: 0.0 },
                runs.sumOf { (it.summary?.inputTokens ?: 0L) + (it.summary?.outputTokens ?: 0L) },
                estimated = false,
            )
        }.joinToString(" · ")
}

private const val CONTINUED = "continued"
private const val ENDED = "ended"

// The ends of a run whose task may go on in another run.
private val HOLDING = setOf(EndReason.INTERRUPTED, EndReason.PAUSED_AT_LIMIT)

// The states of a task that has not ended, whose steps are those so far.
private val OPEN_STATES = setOf(TaskState.WORKING, TaskState.WAITING_FOR_YOU, TaskState.PAUSED)
private val PRETTY = Json { prettyPrint = true }

// One build of the items, in two passes: the steps' events are grouped first, and then every event takes its place.
private class Builder(private val source: TranscriptSource) {
    // A step's row with the items of its expansion, which a fold may take, or items that no fold takes. The expansion is
    // built only where the row is drawn, so that a row inside a collapsed fold reads no details.
    private sealed interface Piece {
        val command: Int

        class Step(val row: TranscriptItem.Row, val more: () -> List<TranscriptItem>, val run: String?, val foldable: Boolean, override val command: Int) : Piece

        class Items(val items: List<TranscriptItem>, override val command: Int, val place: Place) : Piece
    }

    // Where a piece stands in its task's story: among what the owner and Kestrel said, in what came of it, below the task's
    // state, or in the work that the row below the result opens into.
    private enum class Place { TALK, RESULT, WORK }

    // The events of one step: its request, its response or failure, and its calls' results in their order; [key] is its
    // own identity (`stepKey`), which its rows' keys begin with, and [anchor] the seq of its first event in the window,
    // where its rows stand.
    private class StepEvents(val run: String?, val command: Int, val key: String, val anchor: Long) {
        var sent: EventSummary? = null
        var response: EventSummary? = null
        var failed: EventSummary? = null
        val results = mutableListOf<EventSummary>()
    }

    private val pieces = mutableListOf<Piece>()
    private val reads = HashMap<String, MutableSet<Long>>()
    private val endedRuns: Set<String> = source.runs.filter { it.kind == EventKind.RUN_ENDED }.mapNotNull { it.runId }.toSet()
    private val units = TranscriptItems.units(source.runs)
    private val continuedBefore: Int? = source.continuedAtWall?.let { at -> source.records.firstOrNull { it.atWall >= at }?.number }
    private var continuedShown = false
    private val fellBack = mutableSetOf<Int>()
    private val checklisted = mutableSetOf<Int>()
    private val begun: Set<Int> = source.events.filter { it.summary?.ownerLine == OwnerLineKind.REQUEST }.map { it.command }.toSet()
    private val steps = LinkedHashMap<String, StepEvents>()
    private val decisions = HashMap<String, EventSummary>()

    private val records: Map<Int, CommandRecord> = source.records.associateBy { it.number }

    // The question that waits stands on its card, so the transcript does not say it a second time.
    private val onCard: Long? = source.events.lastOrNull { it.kind == EventKind.OWNER_LINE || it.kind == EventKind.KESTREL_LINE }
        ?.takeIf { source.live && source.atEnd && source.card?.question != null && it.summary?.kestrelLine == KestrelLineKind.ASKED }?.seq
    private val lastAnswer: Long? = source.events.lastOrNull { it.summary?.kestrelLine == KestrelLineKind.ANSWER }?.seq?.takeIf { source.live && source.atEnd }

    fun build(): TranscriptPage {
        val items = mutableListOf<TranscriptItem>()
        if (!source.atStart) items += TranscriptItem.Edge(TranscriptItems.EDGE_BEFORE, source.events.firstOrNull()?.seq)
        if (source.atStart) source.records.filter { it.number < (source.firstEventCommand ?: Int.MAX_VALUE) }.forEach(::record)
        group()
        for (event in source.events) event(event)
        if (!source.atEnd) answersBehindTheWindow()
        items += folded()
        if (source.atEnd) {
            val continued = source.continuedAtWall
            if (continued != null && !continuedShown && continuedBefore == null) items += TranscriptItem.Continued(CONTINUED, continued)
            source.endedAtWall?.let { items += TranscriptItem.Ended(ENDED, it) }
            source.card?.let { items += TranscriptItem.Card(TranscriptItems.cardKey(it), it) }
        } else {
            items += TranscriptItem.Edge(TranscriptItems.EDGE_AFTER, source.events.lastOrNull()?.seq)
        }
        return TranscriptPage(items, reads)
    }

    // The owner who scrolls up through a long task's steps still reads its answer below its state, when the page with the
    // answer's event has left the window.
    private fun answersBehindTheWindow() {
        val answered = source.events.filter { it.summary?.kestrelLine == KestrelLineKind.ANSWER }.map { it.command }.toSet()
        for (command in pieces.map { it.command }.distinct() - answered) {
            records[command]?.answer?.let { add(answer("answer/$command", it, command), command, Place.RESULT) }
        }
    }

    private fun add(item: TranscriptItem, command: Int, place: Place = Place.TALK) = add(listOf(item), command, place)

    private fun add(items: List<TranscriptItem>, command: Int, place: Place = Place.TALK) {
        pieces += Piece.Items(items, command, place)
    }

    private fun group() {
        for (event in source.events) {
            val summary = event.summary ?: continue
            if (event.kind == EventKind.CALL_DECIDED) summary.call?.let { decisions["${event.runId}/$it"] = event }
            val key = stepKey(event, summary) ?: continue
            val step = steps.getOrPut(key) { StepEvents(event.runId, event.command, key, event.seq) }
            when (event.kind) {
                EventKind.REQUEST_SENT -> step.sent = event
                EventKind.RESPONSE_RECEIVED -> step.response = event
                EventKind.REQUEST_FAILED -> step.failed = event
                EventKind.RESULT_SENT -> step.results += event
                else -> Unit
            }
        }
    }

    // A model's step by its run and request; a routine's step, which has no request, by its run and call.
    private fun stepKey(event: EventSummary, summary: TurnSummary): String? = when (event.kind) {
        EventKind.REQUEST_SENT, EventKind.RESPONSE_RECEIVED, EventKind.REQUEST_FAILED -> "${event.runId}/r${summary.request}"
        EventKind.RESULT_SENT -> summary.request?.let { "${event.runId}/r$it" } ?: "${event.runId}/c${summary.call}"
        else -> null
    }

    // An event of a kind that this version does not know (a later plan's) is left out; one that cannot be read says so.
    private fun event(event: EventSummary) {
        val kind = event.kind ?: return
        val summary = event.summary
        if (summary == null) {
            add(TranscriptItem.Notice("${event.seq}", TranscriptWords.UNREADABLE_ROW), event.command)
            return
        }
        when (kind) {
            EventKind.OWNER_LINE -> owner(event, summary)
            EventKind.KESTREL_LINE -> kestrel(event, summary)
            // Spec 22.8.1 (plan 8E): the engine stores a turn's suggestions after its final answer, where their card stands.
            EventKind.SUGGESTED -> if (summary.suggestions.isNotEmpty()) add(TranscriptItem.Suggestions("${event.seq}", summary.suggestions), event.command, Place.RESULT)
            EventKind.RUN_STARTED -> started(event, summary)
            EventKind.RUN_INPUT -> expandable(event, TranscriptWords.input(summary.references.size)) { key, out ->
                input(key, event, out)
                references(key, summary.references, out)
            }
            EventKind.MESSAGE_SENT -> expandable(event, TranscriptWords.message(summary.message)) { key, out -> message(key, event, out) }
            EventKind.CALL_DECIDED -> TranscriptWords.decision(summary.decision, summary.answer)?.let { add(TranscriptItem.Moment("${event.seq}", it), event.command, Place.WORK) }
            EventKind.REQUEST_SENT, EventKind.RESPONSE_RECEIVED, EventKind.REQUEST_FAILED, EventKind.RESULT_SENT -> {
                val step = stepKey(event, summary)?.let(steps::get) ?: return
                if (step.anchor == event.seq) step(step, event.command)
            }
            EventKind.RUN_ENDED -> if (summary.end in HOLDING) add(TranscriptItem.Moment("${event.seq}", TranscriptWords.INTERRUPTED), event.command, Place.WORK)
            EventKind.GUIDANCE_ARRIVED -> expandable(event, TranscriptWords.arrived(summary.references)) { key, out -> references(key, summary.references, out) }
        }
    }

    private fun owner(event: EventSummary, summary: TurnSummary) {
        val line = when (summary.ownerLine) {
            OwnerLineKind.REQUEST -> OwnerLine.COMMAND
            OwnerLineKind.ANSWERED -> OwnerLine.ANSWER
            OwnerLineKind.STEERED -> OwnerLine.STEERING
            OwnerLineKind.CONTINUED -> OwnerLine.CONTINUE
            OwnerLineKind.TOO_LATE -> OwnerLine.TOO_LATE
            null -> return
        }
        owner(TranscriptItem.OwnerWords("${event.seq}", line, summary.text.orEmpty(), summary.channel, event.atWall.takeIf { line == OwnerLine.COMMAND }), event.command)
    }

    // A "continue" adds nothing to what the owner asked for, so it stands among the task's steps, where they went on.
    private fun owner(words: TranscriptItem.OwnerWords, command: Int) = when (words.kind) {
        OwnerLine.COMMAND -> {
            continued(command)?.let { add(it, command) }
            add(words, command)
        }
        OwnerLine.CONTINUE ->
            add(TranscriptItem.Moment(words.key, if (words.channel == InputChannel.VOICE) TranscriptWords.CONTINUED_ALOUD else TranscriptWords.CONTINUED), command, Place.WORK)
        OwnerLine.ANSWER, OwnerLine.STEERING, OwnerLine.TOO_LATE -> add(words, command)
    }

    private fun kestrel(event: EventSummary, summary: TurnSummary) {
        val key = "${event.seq}"
        val text = summary.text.orEmpty()
        when (summary.kestrelLine) {
            KestrelLineKind.SAID -> if (whileHeld(event)) report(event, text) else add(said(key, text), event.command)
            KestrelLineKind.ASKED -> when {
                event.seq == onCard -> Unit
                text == ConversationTexts.CONTINUE_GOAL -> add(TranscriptItem.Moment(key, TranscriptWords.ASKED_TO_CONTINUE), event.command, Place.WORK)
                else -> add(asked(key, text), event.command)
            }
            KestrelLineKind.NOTE -> add(TranscriptItem.Note(key, text), event.command)
            KestrelLineKind.ANSWER -> {
                TranscriptItems.footer(event.command, source.runs)?.let { add(TranscriptItem.Footer("footer/${event.command}", it), event.command, Place.WORK) }
                add(answer(key, text, event.command, newest = event.seq == lastAnswer), event.command, Place.RESULT)
            }
            null -> Unit
        }
    }

    // Whether the task's newest run before [event] had ended held: only the conversation speaks then, to report.
    private fun whileHeld(event: EventSummary): Boolean =
        source.runs.lastOrNull { it.command == event.command && it.seq < event.seq }?.let { it.kind == EventKind.RUN_ENDED && it.summary?.end in HOLDING } == true

    // What Kestrel had done when its task was paused. While the task stays paused, the owner reads it under the task's state,
    // without that it stopped, which the state says, and how to go on, which the buttons below say, unless the task's plan says
    // better how far it is; once the task went on or ended, it is one of its moments.
    private fun report(event: EventSummary, text: String) {
        val words = ConversationTexts.withoutHowToGoOn(text).removePrefix(AgentTexts.STOPPED).trimStart().ifEmpty { return }
        val task = source.task
        val planned = records[event.command]?.checklist != null
        val now = !planned && task?.record == event.command && task.state == TaskState.PAUSED && source.runs.none { it.command == event.command && it.seq > event.seq }
        if (now) add(said("${event.seq}", TranscriptWords.soFar(words)), event.command, Place.RESULT) else add(TranscriptItem.Moment("${event.seq}", words), event.command, Place.WORK)
    }

    // A run's heading, and once per command that a pinned model fell back (spec 22.2.6).
    private fun started(event: EventSummary, summary: TurnSummary) {
        TranscriptWords.heading(summary.runKind, summary.cause, summary.text)?.let { add(TranscriptItem.RunHeading("${event.seq}", it), event.command, Place.WORK) }
        if (summary.choice == RunChoice.FELL_BACK && fellBack.add(event.command)) add(TranscriptItem.Notice("${event.seq}/fell-back", TranscriptWords.FELL_BACK), event.command, Place.RESULT)
    }

    // A row that expands to [expansion]'s items: the run's input, or Kestrel's message to the model.
    private fun expandable(event: EventSummary, text: String, expansion: (String, MutableList<TranscriptItem>) -> Unit) {
        val key = "${event.seq}"
        val open = key in source.expanded
        val items = mutableListOf<TranscriptItem>(TranscriptItem.Row(key, text, open, TranscriptWords.described(null, text, null, open)))
        if (open) expansion(key, items)
        add(items, event.command, Place.WORK)
    }

    private fun input(key: String, event: EventSummary, out: MutableList<TranscriptItem>) {
        val input = read(event, "$key/input", out) as? TurnEvent.RunInput ?: return
        for (part in input.parts) block(out, key, "input-${part.kind.wire}", TranscriptWords.part(part.kind), part.text)
    }

    // Spec 22.2.1 item 2 (plan 8C): the owner's files of an input or of guidance that arrived, each a row that opens it. They
    // come from the summary, so they show also while the input's details load.
    private fun references(key: String, references: List<GuidanceReference>, out: MutableList<TranscriptItem>) {
        references.forEachIndexed { index, reference -> out += TranscriptItem.Reference("$key/reference-$index", reference) }
    }

    private fun message(key: String, event: EventSummary, out: MutableList<TranscriptItem>) {
        val message = read(event, "$key/message", out) as? TurnEvent.MessageSent ?: return
        block(out, key, "message", TranscriptWords.MESSAGE, message.text)
    }

    private fun step(step: StepEvents, command: Int) {
        val run = step.run
        val live = source.live && run != null && run !in endedRuns
        val number = step.sent?.summary?.step ?: step.results.firstOrNull()?.summary?.step
        val sent = step.sent
        val response = step.response
        val failed = step.failed
        when {
            response == null && failed != null -> {
                val status = if (failed.summary?.failure == RequestFailure.CANCELLED) RowStatus.CANCELLED else RowStatus.FAILED
                addStep(step, command, 0, 0, number, note(TranscriptWords.requestFailed(failed.summary?.failure)), status, null, null, null)
            }
            // Spec 22.2.1: a request that got no response is a failed row once its run has ended.
            response == null && sent != null ->
                if (live) {
                    addStep(step, command, 0, 0, number, note(TranscriptWords.WAITING), RowStatus.WAITING, null, null, null, sent.atWall)
                } else {
                    addStep(step, command, 0, 0, number, note(TranscriptWords.NO_RESPONSE), RowStatus.FAILED, null, null, null)
                }
            response == null -> step.results.forEachIndexed { index, result ->
                addStep(step, command, index, step.results.size, number, line(result), status(result), millis(null, result), null, result)
            }
            else -> {
                val calls = response.summary?.calls ?: 0
                val cost = response.summary?.let { cost(it, unitOf(step)) }
                if (calls == 0) {
                    addStep(step, command, 0, 0, number, note(TranscriptWords.NO_USABLE_CALL), RowStatus.INVALID, millis(response, null), cost, null)
                } else {
                    for (index in 0 until calls) {
                        val result = step.results.getOrNull(index)
                        val status = result?.let(::status) ?: if (live) RowStatus.RUNNING else RowStatus.CANCELLED
                        val line = result?.let(::line) ?: StepWords.of(response.summary?.tools?.getOrNull(index), null, status)
                        val now = if (status == RowStatus.RUNNING) line.copy(what = TranscriptWords.ACTING) else line
                        addStep(step, command, index, calls, number, now, status, millis(response.takeIf { index == 0 }, result), cost.takeIf { index == 0 }, result)
                    }
                }
            }
        }
        // Spec 22.2.1: the checklist stands where the model first set it, which only a window that holds the turn's start knows.
        if (step.results.any { it.summary?.tool == Tools.UPDATE_CHECKLIST } && command in begun && checklisted.add(command)) {
            records[command]?.checklist?.let { checklist("checklist/$command", it, command) }
        }
    }

    private fun addStep(
        step: StepEvents,
        command: Int,
        index: Int,
        count: Int,
        number: Int?,
        line: StepLine,
        status: RowStatus,
        millis: Long?,
        cost: String?,
        result: EventSummary?,
        waitingSince: Long? = null,
    ) {
        val key = "${step.key}/$index"
        val open = key in source.expanded
        val row = TranscriptItem.Row(
            key, line.what, open, TranscriptWords.described(number, line.what, status, open), number, status, line.icon, line.failed, waitingSince = waitingSince,
        )
        val tool = step.response?.summary?.tools?.getOrNull(index) ?: result?.summary?.tool
        val foldable = count == 1 && tool in TranscriptItems.READING && status != RowStatus.RUNNING && status != RowStatus.WAITING
        val more = {
            if (!open) {
                emptyList()
            } else {
                listOf(TranscriptItem.Detail("$key/about", TranscriptWords.about(number, status, millis, cost))) + expansion(key, step, index, count, result)
            }
        }
        pieces += Piece.Step(row, more, step.run, foldable, command)
    }

    // An expanded step row (spec 22.2.1), below its number, status, time and cost: what the model sent, its thinking, the
    // safety check's decision, what the model got back, and the request's timing and cost on call 1.
    private fun expansion(key: String, step: StepEvents, index: Int, count: Int, result: EventSummary?): List<TranscriptItem> {
        val out = mutableListOf<TranscriptItem>()
        if (count > 1) {
            out += TranscriptItem.Detail("$key/call", TranscriptWords.callOf(index, count))
            if (index > 0) out += TranscriptItem.Detail("$key/first-only", TranscriptWords.FIRST_ONLY)
        }
        val response = step.response?.let { read(it, "$key/response", out) } as? TurnEvent.ResponseReceived
        if (response != null) {
            val call = response.calls.getOrNull(index)
            val unusable = response.unusable
            if (call != null) {
                block(out, key, "arguments", TranscriptWords.SENT, "${call.name} ${PRETTY.encodeToString(JsonObject.serializer(), call.arguments)}")
            } else if (unusable != null) {
                block(out, key, "unusable", TranscriptWords.UNUSABLE, unusable.text)
            }
            if (index == 0) {
                response.text?.let { modelText(out, key, it) }
                if (response.hidden) out += TranscriptItem.Detail("$key/hidden", TranscriptTexts.HIDDEN)
                when (response.thinking) {
                    ThinkingKind.SUMMARY -> thinking(out, key, response.summary.orEmpty())
                    ThinkingKind.UNREADABLE -> out += TranscriptItem.Detail("$key/thinking", TranscriptWords.THINKING_UNREADABLE)
                    ThinkingKind.NONE -> Unit
                }
            }
        }
        val callId = result?.summary?.call ?: response?.calls?.getOrNull(index)?.id
        callId?.let { decisions["${step.run}/$it"] }?.let { decided ->
            (read(decided, "$key/decision", out) as? TurnEvent.CallDecided)?.let { decision ->
                val lines = listOfNotNull(
                    TranscriptWords.decision(decision.decision, decision.answer) ?: decision.decision.wire,
                    decision.category?.let { "Category: $it" },
                    decision.text,
                )
                block(out, key, "decision", TranscriptWords.SAFETY, lines.joinToString("\n"), mono = false)
            }
        }
        val sent = result?.let { read(it, "$key/result", out) } as? TurnEvent.ResultSent
        if (sent != null) {
            block(out, key, "observation", TranscriptWords.GOT_BACK, listOfNotNull(sent.line, sent.body).joinToString("\n"))
            if (sent.screenshot) {
                out += TranscriptItem.Detail("$key/screenshot-sent", TranscriptWords.SCREENSHOT_SENT)
                if (source.screenshots(sent.run, sent.call)) out += TranscriptItem.Screenshot("$key/screenshot", sent.run, sent.call)
            }
        }
        if (index == 0) timing(out, key, step, result)
        return out
    }

    // When the model was asked, how long its reply and the action took, the request's tokens and cost, the history budget in
    // force, the compaction that the request needed, and the steps that it carried as their one-line summaries or left out
    // (spec 22.2.1; plan 9A).
    private fun timing(out: MutableList<TranscriptItem>, key: String, step: StepEvents, result: EventSummary?) {
        val sent = step.sent ?: return
        val request = read(sent, "$key/request", out) as? TurnEvent.RequestSent
        val reply = step.response?.summary
        val asked = sent.summary
        val lines = listOfNotNull(
            TranscriptWords.asked(request?.name ?: asked?.modelName ?: asked?.model.orEmpty(), asked?.role, sent.atWall, source.zone, source.form),
            reply?.millis?.let(TranscriptWords::reply),
            result?.summary?.millis?.let(TranscriptWords::action),
            reply?.let { TranscriptWords.tokens(it.inputTokens ?: 0, it.outputTokens ?: 0, it.cachedTokens ?: 0) },
            reply?.let { cost(it, unitOf(step)) },
            request?.budget?.let { TranscriptWords.budget(it, request.budgetChosen) },
            request?.compactedAt?.let { TranscriptWords.compacted(request.shortened, it) },
            request?.shrunk?.takeIf { it.isNotEmpty() }?.let(TranscriptWords::shrunk),
            request?.leftOut?.takeIf { it > 0 }?.let(TranscriptWords::leftOut),
        )
        block(out, key, "timing", TranscriptWords.TIMING, lines.joinToString("\n"), mono = false)
    }

    // A step's thinking, collapsed inside its row (spec 22.2.1).
    private fun thinking(out: MutableList<TranscriptItem>, key: String, text: String) {
        val toggle = "$key/thinking"
        val open = toggle in source.expanded
        out += TranscriptItem.Row(toggle, TranscriptWords.THINKING, open, TranscriptWords.described(null, TranscriptWords.THINKING, null, open), nested = true)
        if (open) block(out, toggle, "text", TranscriptWords.THINKING, text)
    }

    // The model's text as Markdown, or as chunks when it is longer than a Markdown item may be.
    private fun modelText(out: MutableList<TranscriptItem>, key: String, text: String) {
        if (text.length > Chunks.CHARS) {
            block(out, key, "text", TranscriptWords.MODEL_TEXT, text)
            return
        }
        out += TranscriptItem.Block("$key/text", TranscriptWords.MODEL_TEXT, text)
        out += TranscriptItem.ModelText("$key/text/0", source.markdown.of(text))
    }

    // Kestrel's words and a final answer as Markdown, or, longer than a Markdown item may be, as chunks of plain text.
    private fun said(key: String, text: String): List<TranscriptItem> =
        if (text.length <= Chunks.CHARS) listOf(TranscriptItem.KestrelWords(key, source.markdown.of(text))) else chunks(key, text)

    // The answer, without the words that the task's state above it says already.
    private fun answer(key: String, text: String, command: Int, newest: Boolean = false): List<TranscriptItem> {
        val words = if (state(command) == TaskState.COULD_NOT) AgentTexts.withoutCouldNot(text) else text
        return if (words.length <= Chunks.CHARS) listOf(TranscriptItem.Answer(key, source.markdown.of(words), newest)) else chunks(key, words)
    }

    // How command [command]'s task stands: as the conversation says while it is open; else by its record's end, or its last
    // run's. A run that ended held has ended for good once the conversation is no longer open. A record without a run and
    // without a trace of one was a reply only, such as to "remember", which may also have refused the wish.
    private fun state(command: Int): TaskState {
        source.task?.takeIf { source.live && it.record == command }?.let { return it.state }
        val record = records[command]
        val ran = source.runs.any { it.command == command } || record?.run { ledger.isNotEmpty() || data.isNotEmpty() || apps.isNotEmpty() || acted } == true
        val end = record?.end ?: TranscriptItems.ended(command, source.runs).lastOrNull()?.end
        return when {
            end == null || (source.live && record != null && record.end == null) -> if (source.live) TaskState.WORKING else TaskState.STOPPED
            !ran && end == EndReason.FINISHED -> TaskState.ANSWERED
            else -> TaskState.of(TaskOutcome.of(end))
        }
    }

    // What Kestrel did for command [command], in brief: the steps of its ended runs and, while one works, those that the window
    // shows of it, whose newest step has the highest number; null when it took none.
    private fun work(command: Int, state: TaskState): String? {
        val ends = TranscriptItems.ended(command, source.runs)
        val open = steps.values.filter { it.command == command && it.run !in endedRuns }.groupBy { it.run }.values
            .sumOf { steps -> steps.maxOf { step -> step.sent?.summary?.step ?: step.results.firstOrNull()?.summary?.step ?: 0 } }
        val count = ends.sumOf { it.steps ?: 0 } + open
        if (count == 0 && pieces.none { it.command == command && it.inWork }) return null
        return TranscriptWords.worked(count, ends.sumOf { it.millis ?: 0L }.takeUnless { state in OPEN_STATES })
    }

    private val Piece.at: Place get() = if (this is Piece.Items) place else Place.WORK
    private val Piece.inWork: Boolean get() = at == Place.WORK

    // Spec 22.2.1: each task's pieces in the order of its story, whatever order their events came in, also when the last
    // events of one task came after the next one's request.
    private fun tasks(): List<Piece> = pieces.groupBy { it.command }.flatMap { (command, own) ->
        val places = own.groupBy { it.at }
        val state = TranscriptItem.Task("${TranscriptItems.TASK}/$command", state(command))
        places[Place.TALK].orEmpty() + Piece.Items(listOf(state), command, Place.RESULT) + places[Place.RESULT].orEmpty() + steps(state, command, places[Place.WORK].orEmpty())
    }

    // The row of what Kestrel did for [task], with [work] below it while the row is open. The steps of a task that works
    // arrive at their end, which the list follows, so only those of one that does not have an end to close them from.
    private fun steps(task: TranscriptItem.Task, command: Int, work: List<Piece>): List<Piece> {
        val text = work(command, task.state) ?: return emptyList()
        val key = "${TranscriptItems.WORK}/$command"
        val open = key in source.expanded
        val row = Piece.Items(listOf(TranscriptItem.Work(key, text, open, TranscriptWords.described(null, text, null, open))), command, Place.WORK)
        if (!open) return listOf(row)
        val end = Piece.Items(listOf(TranscriptItem.WorkEnd("$key/end", key, task.key)), command, Place.WORK)
        return listOf(row) + work + listOfNotNull(end.takeIf { task.state != TaskState.WORKING })
    }

    private fun chunks(key: String, text: String): List<TranscriptItem> =
        Chunks.of(text).mapIndexed { index, chunk -> TranscriptItem.Chunk("$key/$index", chunk, mono = false, words = true) }

    // Kestrel's question as its card and its speech give it, without the model's Markdown marks (spec 22.2.5).
    private fun asked(key: String, text: String): TranscriptItem = TranscriptItem.KestrelQuestion(key, MarkdownBlocks.plain(text))

    // A block's title with its whole text for Copy, and its chunks (spec 22.2.4).
    private fun block(out: MutableList<TranscriptItem>, key: String, word: String, title: String, text: String, mono: Boolean = true) {
        out += TranscriptItem.Block("$key/$word", title, text)
        Chunks.of(text).forEachIndexed { index, chunk -> out += TranscriptItem.Chunk("$key/$word/$index", chunk, mono) }
    }

    // The run's event of [event] from the cache: null with "Loading…" while the cache does not hold it, or with its sentence
    // when its read failed; a bound's or a read's sentence when the details are not whole.
    private fun read(event: EventSummary, key: String, out: MutableList<TranscriptItem>): TurnEvent? {
        // [key] is `<row>/<what>`: the row reads this event while it is open.
        reads.getOrPut(key.substringBeforeLast('/')) { mutableSetOf() } += event.seq
        if (event.seq in source.failed) {
            out += TranscriptItem.Detail("$key/failed", TranscriptWords.READ_FAILED)
            return null
        }
        val details = source.details[event.seq]
        if (details == null) {
            out += TranscriptItem.Detail("$key/loading", TranscriptWords.LOADING)
            return null
        }
        val sentence = when (details) {
            is EventDetails.Readable -> details.cut.takeIf { it > 0 }?.let(TranscriptTexts::cut)
            EventDetails.Removed -> TranscriptTexts.REMOVED
            is EventDetails.TooLarge -> TranscriptTexts.TOO_LARGE
            EventDetails.Unreadable -> TranscriptWords.UNREADABLE
            EventDetails.Gone -> TranscriptWords.GONE
        }
        sentence?.let { out += TranscriptItem.Detail("$key/bound", it) }
        return ((details as? EventDetails.Readable)?.event as? TranscriptEvent.Run)?.event
    }

    private fun line(result: EventSummary): StepLine = StepWords.of(result.summary?.tool, result.summary?.text, status(result))

    // What became of a request that led to no step.
    private fun note(text: String): StepLine = StepLine(StepIcon.NOTE, text)

    private fun status(result: EventSummary): RowStatus = when (result.summary?.status) {
        CallStatus.DONE -> RowStatus.DONE
        CallStatus.FAILED -> RowStatus.FAILED
        CallStatus.REFUSED -> RowStatus.REFUSED
        CallStatus.NOT_RUN -> RowStatus.NOT_RUN
        CallStatus.INVALID -> RowStatus.INVALID
        CallStatus.CANCELLED -> RowStatus.CANCELLED
        null -> RowStatus.FAILED
    }

    // The step's time: its reply's latency and its action's time.
    private fun millis(response: EventSummary?, result: EventSummary?): Long? =
        listOfNotNull(response?.summary?.millis, result?.summary?.millis).takeIf { it.isNotEmpty() }?.sum()

    private fun unitOf(step: StepEvents): CostUnit = step.run?.let(units::get) ?: CostUnit.CREDITS

    private fun cost(summary: TurnSummary, unit: CostUnit): String =
        TranscriptWords.cost(unit, summary.credits ?: 0.0, (summary.inputTokens ?: 0L) + (summary.outputTokens ?: 0L), summary.costEstimated)

    private fun continued(command: Int): TranscriptItem? =
        source.continuedAtWall?.takeIf { command == continuedBefore && !continuedShown }?.let {
            continuedShown = true
            TranscriptItem.Continued(CONTINUED, it)
        }

    // The plan of a task that is done and checked says nothing that the answer does not, so it goes with the work.
    private fun checklist(key: String, checklist: GoalChecklist, command: Int) {
        val finished = state(command) == TaskState.DONE && checklist.done == checklist.items.size
        val item = TranscriptItem.Checklist(key, checklist.items.map { ChecklistRow(it.text, it.state) }, checklist.done, finished)
        add(item, command, if (finished) Place.WORK else Place.RESULT)
    }

    // A command from before plan 8A, drawn from its record.
    private fun record(record: CommandRecord) {
        val key = "record/${record.number}"
        val command = record.number
        owner(TranscriptItem.OwnerWords("$key/request", OwnerLine.COMMAND, record.typed(), record.channel, record.atWall), command)
        if (record.droppedLines > 0 || record.droppedData > 0) add(TranscriptItem.LeftOut("$key/left-out", record.droppedLines, record.droppedData), command)
        record.lines.forEachIndexed { index, line ->
            val at = "$key/$index"
            when (line.kind) {
                LineKind.KESTREL_SAID -> add(said(at, line.text), command)
                LineKind.KESTREL_ASKED -> add(asked(at, line.text), command)
                LineKind.OWNER_ANSWERED -> owner(TranscriptItem.OwnerWords(at, OwnerLine.ANSWER, line.text, line.channel), command)
                LineKind.OWNER_STEERED -> owner(TranscriptItem.OwnerWords(at, OwnerLine.STEERING, line.text, line.channel), command)
                LineKind.OWNER_TOO_LATE -> owner(TranscriptItem.OwnerWords(at, OwnerLine.TOO_LATE, line.text, line.channel), command)
                LineKind.OWNER_CONTINUED -> owner(TranscriptItem.OwnerWords(at, OwnerLine.CONTINUE, line.text, line.channel), command)
                LineKind.NOTE -> add(TranscriptItem.Note(at, line.text), command)
            }
        }
        record.checklist?.let { checklist("$key/checklist", it, command) }
        record.answer?.let { add(answer("$key/answer", it, command), command, Place.RESULT) }
    }

    // Folding (spec 22.2.1): FOLD_FROM or more foldable steps in a row of one run become one row, which expands to them.
    private fun folded(): List<TranscriptItem> {
        val pieces = tasks()
        val out = mutableListOf<TranscriptItem>()
        var from = 0
        while (from < pieces.size) {
            val piece = pieces[from]
            if (piece !is Piece.Step || !piece.foldable) {
                out += if (piece is Piece.Step) listOf<TranscriptItem>(piece.row) + piece.more() else (piece as Piece.Items).items
                from++
                continue
            }
            var to = from
            while (to < pieces.size && (pieces[to] as? Piece.Step)?.let { it.foldable && it.run == piece.run } == true) to++
            val run = pieces.subList(from, to).map { it as Piece.Step }
            if (run.size < TranscriptItems.FOLD_FROM) {
                run.forEach { out += it.row; out += it.more() }
            } else {
                val key = "fold/${run.first().row.key}"
                val open = key in source.expanded
                val text = TranscriptWords.fold(run.size)
                out += TranscriptItem.Row(key, text, open, TranscriptWords.described(null, text, null, open))
                if (open) run.forEach { out += it.row.copy(nested = true); out += it.more() }
            }
            from = to
        }
        return out
    }
}
