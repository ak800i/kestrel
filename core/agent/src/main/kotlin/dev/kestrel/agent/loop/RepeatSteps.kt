package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.Observation
import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.Tools
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.ActionKind
import dev.kestrel.safety.Assessment
import dev.kestrel.safety.Category
import dev.kestrel.safety.Confirmation
import dev.kestrel.safety.ConfirmationBuilder
import dev.kestrel.safety.DeleteScope
import dev.kestrel.safety.Placeholders
import dev.kestrel.safety.Proposal
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.MeasuredScroll
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollEvidence
import dev.kestrel.screen.model.ScrollMeasure
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * `repeat` in a run (plan 9B, Task 15): [ListLoop] over the run's screen, each of whose actions is a step of the run
 * through [ScreenSteps], so that it passes the safety check as any tap does and counts against the task's steps; the first
 * action is the step of the call itself, as a tap's is (fix round 4). In
 * Standard and Relaxed, a delete of the loop is confirmed once for the loop, by a question that says that it repeats
 * ([question]); its yes covers the loop's later deletes, and nothing else ([covers]). The loop's record is the step's
 * result and the completion audit's evidence.
 */
internal class RepeatSteps(private val run: TaskRun) {
    private var active: AgentCall.Repeat? = null

    /** How the scroll that a read sends now should be measured: only for a list whose pages join by a measured drag (spec 11.4). */
    var scrollMeasure: ScrollMeasure? = null
        private set
    private var covered: Offered? = null
    private var offered: Offered? = null
    private var activeScreen: Screen? = null

    // Where the newest loop that acted on rows ended, so that a call right after it can go on from there.
    private var cursor: Cursor? = null

    suspend fun step(call: AgentCall.Repeat): Done {
        val entry = run.observation.table.entry(call.list)
        val listKey = entry?.key ?: return Done(call.tool, Outcome.Failed(NOT_A_LIST), entry)
        val first = run.fresh()
        val listIndex = first.elements.indexOfFirst { it.key == listKey }.takeIf { it >= 0 && ListRows.isList(first.elements[it]) }
            ?.let { ListRows.rowsList(first, it) } ?: return Done(call.tool, Outcome.Failed(NOT_A_LIST), entry)
        val spec = LoopSpec(call.effect, call.control, call.match, call.count, call.stopText, call.from)
        val continued = cursor?.takeIf { call.from == LoopStart.HERE && it.continues(call, first, listIndex, run.replies) }
        cursor = null
        active = call
        val screen = Screen(call, first.elements[listIndex], continued?.tracking ?: Tracking())
        activeScreen = screen
        val memory = continued?.memory ?: LoopMemory()
        val record = try {
            ListLoop(spec, screen, memory).run()
        } finally {
            active = null
            activeScreen = null
            covered = null
            offered = null
        }
        if (record.stop == LoopStop.STEERING) {
            if (record.handled.isEmpty()) throw SteeringGate.Withdrawn()
            run.steering.awaitInput()
        }
        val brief = if (call.effect == RowEffect.READ) "repeat read ${screen.pages.size} pages" else "repeat did ${record.handled.size} rows"
        val start = when {
            call.from != LoopStart.HERE || call.effect == RowEffect.READ -> ""
            continued != null -> "it went on after the rows that the repeat before it did; "
            else -> "it began at the rows that show, with no rows done before; "
        }
        val result = line(record, brief, start, read = call.effect == RowEffect.READ)
        // Each page is named by the loop's own step, the one that the checklist and finish take as the read's evidence, not
        // by the step at which its screen was read: the loop's later actions count as steps that prove nothing.
        val pages = screen.pages.mapIndexed { index, page -> page.earlier("Page ${index + 1} of ${screen.pages.size} of the read at step ${run.replies}") }
        // The screen that the loop ended on is the newest observation, after a measured drag the screen that the drag measured;
        // a read reads its rows too, unless it read that screen as its last page already.
        val end = screen.read()
        if (call.effect != RowEffect.READ) cursor = screen.list(end)?.let { Cursor(call, end, it, run.replies, memory, screen.tracking) }
        val formatting = if (call.effect == RowEffect.READ) screen.last(end) else null
        val rows = if (call.effect == RowEffect.READ) screen.rows.summary().let { if (it.length + pages.sumOf(String::length) <= PAGE_CHARS) it else TOO_LONG } else null
        val line = listOfNotNull(result, screen.formattingLine(), rows).plus(pages).joinToString("\n")
        // The audit reads the loop's record with the pages that it read: what Kestrel read is evidence (fix round 4). Only
        // a read and an opened row's return read pages, and neither changes anything.
        run.auditNote(Tools.REPEAT, line)
        return Done(
            call.tool, result = line, summary = "Step ${run.replies}: $brief.", last = brief, after = end, read = pages.isNotEmpty(), formatting = formatting,
            completes = record.handled.isNotEmpty() && record.stop in setOf(LoopStop.COUNT, LoopStop.STOP_TEXT, LoopStop.LIST_END),
        )
    }

    /**
     * The question of a loop's first delete, which says which rows its yes covers ([confirmation] unchanged otherwise): the
     * set that the call describes, with its match quoted as screen text ("every row that contains 'Groceries'", or "every row
     * of the list" without one), and the rows of that set that [snapshot] shows, by the names that a delete names them by.
     */
    fun question(confirmation: Confirmation, snapshot: ScreenSnapshot): Confirmation {
        val call = active?.takeIf { confirmation.category == Category.DELETING } ?: return confirmation
        val match = call.match?.let { shown(it) }
        val rows = call.count?.let { if (it == 1) "1 row" else "up to $it rows" } ?: "every row"
        val verb = if (call.count == null || call.count == 1) "contains" else "contain"
        val set = match?.let { " that $verb '$it'" } ?: " of the list"
        val visible = activeScreen?.let { screen -> screen.list(snapshot)?.let { list -> visibleRows(snapshot, list) } }.orEmpty()
        // Only the rows that the question names by name count as shown; "and 2 more" shows none.
        val named = listOfNotNull(confirmation.content) + visible.take(LISTED)
        offered = Offered(match = call.match, names = named.map(Normalizer::normalize).toSet())
        val listed = when {
            visible.isEmpty() -> ""
            visible.size <= LISTED -> " The rows that show now: ${visible.joinToString(", ") { "'$it'" }}."
            else -> " The rows that show now: ${visible.take(LISTED).joinToString(", ") { "'$it'" }} and ${visible.size - LISTED} more."
        }
        val prefix = "This repeats it for $rows$set.$listed "
        return confirmation.copy(question = prefix + confirmation.question, spoken = prefix + confirmation.spoken, omits = confirmation.omits || visible.size > LISTED)
    }

    // The rows of [list] on [snapshot] that the active loop's call matches, by the names that a delete's question gives them.
    private fun visibleRows(snapshot: ScreenSnapshot, list: Int): List<String> {
        val call = active ?: return emptyList()
        val spec = LoopSpec(call.effect, call.control, call.match, call.count, call.stopText, call.from)
        return ListRows.of(snapshot, list, call.effect, call.control).filter(spec::matches)
            .mapNotNull { ConfirmationBuilder.rowShown(snapshot, it.index, run.safety) }.distinct()
    }

    // A text of the call, such as its match, as a question names screen text: the task's secrets hidden, a placeholder by its kind.
    private fun shown(text: String): String = Placeholders.forConfirmation(run.safety.hide(text))

    /** The owner said yes to [confirmation] inside a loop: the rows that its question described are covered for the rest of the loop. */
    fun confirmed(confirmation: Confirmation) {
        if (active != null && confirmation.category == Category.DELETING) covered = offered
    }

    /**
     * Whether the loop's earlier yes covers [confirmation]: a delete inside the same loop, which [refusal] lets through only for
     * the one row that holds its control, of a row that the yes covered: one that its question named, or one of the set that
     * it described, every row of the list or a row whose name holds the quoted match. A row whose name shows neither, such
     * as one whose match stands only in another of its texts, is asked about again.
     */
    fun covers(confirmation: Confirmation): Boolean {
        val yes = covered?.takeIf { active != null && confirmation.category == Category.DELETING } ?: return false
        val row = confirmation.content ?: return false
        return yes.match == null || Normalizer.normalize(row) in yes.names || LoopSpec.holdsWords(row, yes.match)
    }

    // What a loop's question offered: the call's match, and the folded names of the rows that it named.
    private class Offered(val match: String?, val names: Set<String>)

    /**
     * Why the safety check's [assessment] of an action inside a loop is refused (plan 9B, A79): a delete of a loop removes the
     * one row that holds its control, so a delete of a selection of rows, of the open item, or of what Kestrel cannot tell is
     * refused in every mode, before any question; null outside a loop and for any other action.
     */
    fun refusal(assessment: Assessment): String? =
        ListLoop.NOT_ONE_ROW.takeIf { active != null && assessment.category == Category.DELETING && assessment.deleteScope !is DeleteScope.Row }

    /**
     * Where a loop that acted on rows ended (plan 9B, A77 and A78): its call, what the screen showed of its list when it ended,
     * the step that it ended at, what it knew of the rows that it did, and the places of its list's rows. A call from the
     * rows that show goes on from it only when it is the very next step, on the same list with the same effect, control and
     * match, and the screen shows the same [Shown]: so that no other action, and no change that the app made by itself,
     * can have changed what the loop knew.
     */
    private class Cursor(private val call: AgentCall.Repeat, end: ScreenSnapshot, list: Int, private val step: Int, val memory: LoopMemory, val tracking: Tracking) {
        private val window = end.elements[list].windowId
        private val listKey = end.elements[list].key
        private val shown = Shown.of(end, list)

        fun continues(next: AgentCall.Repeat, snapshot: ScreenSnapshot, list: Int, nextStep: Int): Boolean =
            nextStep == step + 1 && next.effect == call.effect && next.control == call.control && next.match == call.match &&
                snapshot.elements[list].key == listKey && snapshot.elements[list].windowId == window && Shown.of(snapshot, list) == shown

        override fun toString(): String = "Cursor(step=$step, effect=${call.effect})"
    }

    /**
     * What a screen shows of a loop's list, for [Cursor]: the list's bounds; each element of its rows with its bounds, its
     * texts, its state and the row's position in the list, so that rows in other places, at other positions or in another
     * state differ, also where the operation leaves them out of a row's key; and the screen's context around the list in its
     * window, each other element by its class, view ID, texts and state, with the window's title, so that another tab or
     * screen that shows the same list view with the same rows differs.
     */
    private data class Shown(val window: String?, val list: IntRect, val rows: List<Part>, val context: List<Part>) {
        data class Part(
            val bounds: IntRect?,
            val className: String?,
            val viewId: String?,
            val texts: List<String?>,
            val checked: Boolean,
            val selected: Boolean,
            val position: Int?,
        ) {
            override fun toString(): String = "Part(texts=${texts.count { it != null }}, checked=$checked, selected=$selected, position=$position)"
        }

        override fun toString(): String = "Shown(rows=${rows.size}, context=${context.size})"

        companion object {
            fun of(snapshot: ScreenSnapshot, list: Int): Shown {
                val elements = snapshot.elements
                val windowId = elements[list].windowId
                val listed = ListRows.of(snapshot, list, RowEffect.READ, null)
                val inRows = listed.flatMap { row -> listOf(row.index) + ListRows.descendants(snapshot, row.index) }
                val rows = inRows.map { part(elements[it], withBounds = true) }
                val inside = (inRows + list + ListRows.descendants(snapshot, list)).toSet()
                val context = elements.indices.filter { elements[it].windowId == windowId && it !in inside }.map { part(elements[it], withBounds = false) }
                return Shown(snapshot.windows.firstOrNull { it.id == windowId }?.title, elements[list].bounds, rows, context)
            }

            // The context leaves out bounds, so that a toolbar that collapses as the list moves changes nothing.
            private fun part(element: ScreenElement, withBounds: Boolean) = Part(
                element.bounds.takeIf { withBounds }, element.className, element.viewId,
                listOf(element.text, element.contentDescription, element.stateDescription), element.checked, element.selected, element.listRow,
            )
        }
    }

    /**
     * What a loop's screen tracks of its list across its scrolls: where the rows of an opening loop lie in the list ([places]),
     * which no read's merge needs, the newest measured drag until its page is taken ([pending]), and the drag whose page the
     * rows took last ([lastDrag]). A loop that goes on from another takes it over.
     */
    private class Tracking {
        val places = RowPlaces()
        var pending: MeasuredScroll? = null
        var lastDrag: Long? = null
    }

    // The record in fixed words, with each item's key quoted as screen text, after what the loop began from ([start]).
    private fun line(record: LoopRecord, brief: String, start: String, read: Boolean): String {
        val items = record.handled.joinToString("; ") { run.quoting.untrusted(it, ScreenText.VALUE_LIMIT) { text -> run.redactor.redact(text) } }
        val detail = record.detail?.let { " ($it)" }.orEmpty()
        val rewound = if (record.rewound > 0) "it first scrolled up ${record.rewound} ${if (record.rewound == 1) "time" else "times"} to the list's top; " else ""
        // A read that reached the list's end leaves the list there, and one fling, not a scroll per page, brings back its top.
        val back = if (record.listEnd && read) " To go back to the list's top, scroll up with far." else ""
        return "$brief${if (items.isEmpty()) "" else ": $items"}; $start${rewound}it stopped: ${record.stop.wire}$detail; " +
            "the list's end ${if (record.listEnd) "was reached" else "was not reached"}; ${record.actions} actions.$back"
    }

    private inner class Screen(private val call: AgentCall.Repeat, private val origin: ScreenElement, val tracking: Tracking) : LoopScreen {
        val pages = mutableListOf<Observation>()
        val rows = ScannedRows()
        override val moved: Boolean get() = ((tracking.pending?.evidence as? ScrollEvidence.Valid)?.motion?.delta ?: 0) > 0
        private val styles = ListTextStyles(run)

        // The newest screen whose rows the read took, how many it took, at how many Kestrel could look for formatting, and how
        // many of their texts it could not check.
        private var newest: ListFormatting? = null
        private var screens = 0
        private var looked = 0
        private var uncheckedTexts = 0

        // The loop's actions so far: the first is the step of the call itself, as a tap is, and each later one a step of its own.
        private var actions = 0

        // After a measured drag, the screen that the drag measured, so that its rows join by that measurement alone.
        override suspend fun read(): ScreenSnapshot = tracking.pending?.after ?: run.fresh()

        // The list in the loop's window by its key, or after a change of keys the window's one list of the same class, view ID
        // and axis; a list on another screen, such as an opened row's, is not the loop's list, also with the same key.
        override fun list(snapshot: ScreenSnapshot): Int? {
            val elements = snapshot.elements
            elements.indexOfFirst { it.key == origin.key && it.windowId == origin.windowId }.takeIf { it >= 0 }?.let { return it }
            return elements.indices.filter { index ->
                val element = elements[index]
                element.windowId == origin.windowId && element.className == origin.className && element.viewId == origin.viewId &&
                    element.scrollAxis == origin.scrollAxis && ListRows.isList(element)
            }.singleOrNull()
        }

        // An opening loop's rows by their places: a page that a measured drag reached joins by the drag, and the page read
        // again after a row was opened and left keeps its places only when its rows are where they were.
        override fun places(snapshot: ScreenSnapshot, list: Int): List<Int>? {
            if (call.effect != RowEffect.OPEN_AND_RETURN) return null
            val drag = tracking.pending
            val placed = if (drag == null) {
                if (tracking.places.needsMeasure) tracking.places.again(snapshot, list) else tracking.places.add(snapshot, list, null)
            } else {
                tracking.pending = null
                tracking.lastDrag = drag.id
                tracking.places.add(snapshot, list, drag)
            }
            return placed?.places
        }

        // The tap passes every check of a tap on the fresh screen. On that screen, again after the owner's yes and on the screen
        // that the press lands on, its control must also belong to the chosen row, and the safety check must rate the tap as
        // it did when the loop chose the row: a delete of the row that holds the control now, or no delete (A79).
        override suspend fun act(snapshot: ScreenSnapshot, target: RowTarget): LoopScreen.Acted {
            val control = target.row.control ?: return LoopScreen.Acted(ran = false, LoopStop.REFUSED)
            val controlKey = snapshot.elements[control].key
            val table = run.observe(snapshot, last = null, targetKey = null).table
            val number = table.entries.firstOrNull { it.key == controlKey }?.number ?: return LoopScreen.Acted(ran = false, LoopStop.REFUSED)
            step()
            val still = { screen: ScreenSnapshot ->
                val now = list(screen)?.let { target.heldBy(screen, it, controlKey) }
                val pressed = now?.control
                pressed != null && deletion(screen, pressed, now.index) == target.deletion
            }
            val done = try {
                run.screenStep(AgentCall.Tap(number, call.reason, call.category), still)
            } catch (_: SteeringGate.Withdrawn) {
                return LoopScreen.Acted(ran = false, LoopStop.STEERING)
            }
            if (done.held != null || !done.executed) return LoopScreen.Acted(ran = false, LoopStop.PAUSED)
            return LoopScreen.Acted(ran = !done.failed, if (done.failed) LoopStop.REFUSED else null)
        }

        // The safety check's rating of a tap on the control with the call's declared category, as the tap itself would get it,
        // with the scope of its delete: the row [row] alone, or anything else.
        override fun deletion(snapshot: ScreenSnapshot, control: Int, row: Int): Deletion {
            val proposal = Proposal(Tools.TAP, ActionKind.TAP, call.category, targetKey = snapshot.elements[control].key, frontAppLabel = run.observation.appLabel)
            val rating = run.rating(proposal, snapshot)
            return when {
                rating.category != Category.DELETING -> Deletion.NONE
                (rating.deleteScope as? DeleteScope.Row)?.row == row -> Deletion.ROW
                else -> Deletion.OTHER
            }
        }

        override suspend fun scroll(snapshot: ScreenSnapshot, list: Int): LoopStop? {
            val observation = run.observe(snapshot, last = null, targetKey = null)
            val number = observation.table.byKey(snapshot.elements[list].key)?.number ?: return LoopStop.LIST_GONE
            page(snapshot, list, observation)
            step()
            scrollMeasure = when {
                call.effect == RowEffect.READ && rows.needsMeasure -> ScrollMeasure(tracking.lastDrag)
                call.effect == RowEffect.OPEN_AND_RETURN && tracking.places.needsMeasure -> ScrollMeasure(tracking.lastDrag)
                else -> null
            }
            val done = try {
                run.screenStep(AgentCall.Scroll(Direction.DOWN, number, call.reason, Category.READING))
            } finally {
                scrollMeasure = null
            }
            tracking.pending = done.measured
            val evidence = done.measured?.evidence
            // Evidence that contradicts itself proves no movement, so it ends the merged list and never the list.
            if (evidence is ScrollEvidence.Invalid) rows.void(evidence.why)
            return when {
                done.held != null -> LoopStop.PAUSED
                !done.executed || done.failed -> LoopStop.REFUSED
                done.outcome != Outcome.NothingChanged || moved -> null
                evidence is ScrollEvidence.Invalid -> LoopStop.NO_PROGRESS
                else -> LoopStop.LIST_END
            }
        }

        // A read's last page, at a list that shows its end without another scroll.
        override suspend fun ended(snapshot: ScreenSnapshot, list: Int) = page(snapshot, list, run.observe(snapshot, last = null, targetKey = null))

        // A read takes the rows and the formatting of each page that it leaves or ends on, once.
        private suspend fun page(snapshot: ScreenSnapshot, list: Int, observation: Observation) {
            if (call.effect != RowEffect.READ) return
            val formatting = take(snapshot, list, observation.table)
            pages += observation.withNotes(formatting.notes(observation.table, run::quoted))
        }

        /**
         * What Kestrel read of the formatting of [end], the screen that the read ended on, which the newest observation
         * shows: the last page's reading when the read ended on that page, as at the list's end, or else a reading of
         * [end], whose rows join the others once, as after the count, the stop text or a bound.
         */
        suspend fun last(end: ScreenSnapshot): ListFormatting? {
            val list = list(end) ?: return null
            newest?.takeIf { !moved && it.list == list && it.of(end) }?.let { return it }
            return take(end, list, run.table(end, emptyList(), emptyList(), emptyList()))
        }

        // The rows of one screen of the list and their formatting, read once per screen, and only for a read that asked for it:
        // reading it captures the screen, which a read of the text alone does not need.
        private suspend fun take(snapshot: ScreenSnapshot, list: Int, table: ObservationTable): ListFormatting {
            val formatting = if (call.formatting) styles.read(snapshot, list, table) else ListFormatting(snapshot, list, looked = false)
            rows.add(snapshot, list, table, formatting, run::quoted, tracking.pending)
            tracking.pending?.let { tracking.lastDrag = it.id }
            tracking.pending = null
            newest = formatting
            screens++
            if (formatting.looked) looked++
            uncheckedTexts += formatting.texts(table).values.sumOf { texts -> texts.count { !formatting.looked || it !in formatting.checked } }
            return formatting
        }

        /**
         * What the read says of formatting as a whole: true for every text only when each row of the merged list, or without
         * one each text of its screens, was checked; otherwise which reading can still check the rest.
         */
        fun formattingLine(): String? {
            if (call.effect != RowEffect.READ || screens == 0) return null
            if (!call.formatting) return "$FORMATTING was not read: this read asked for the text only, so its lines say nothing about formatting."
            if (looked == 0) return "$FORMATTING was not read on this list; its lines say nothing about it."
            val rowsLeft = rows.unchecked()
            val left = rowsLeft ?: uncheckedTexts
            if (left == 0) return "$FORMATTING was read for every text of this read; a text without a mark showed none."
            val what = if (rowsLeft != null) (if (left == 1) "row" else "rows") else (if (left == 1) "text" else "texts")
            return "$FORMATTING was read on $looked of $screens screens of this read, but $left $what stayed unchecked: a text without a mark " +
                "showed none, and one marked \"${ListFormatting.NOT_CHECKED}\" says nothing. Only another list read (repeat with effect read) " +
                "that shows those rows can check them; scrolling or looking at the screen cannot."
        }

        // A loop that acts on rows begins at the list's top; these scrolls read no page and measure nothing, so each is a fling,
        // which carries the list many pages up in one action where a page-long scroll would take an action per page.
        override suspend fun scrollUp(snapshot: ScreenSnapshot, list: Int): LoopStop? {
            val number = run.observe(snapshot, last = null, targetKey = null).table.byKey(snapshot.elements[list].key)?.number ?: return LoopStop.LIST_GONE
            step()
            val done = run.screenStep(AgentCall.Scroll(Direction.UP, number, call.reason, Category.READING, far = true))
            return when {
                done.held != null -> LoopStop.PAUSED
                !done.executed || done.failed -> LoopStop.REFUSED
                done.outcome == Outcome.NothingChanged -> LoopStop.LIST_END
                else -> null
            }
        }

        override suspend fun back() {
            // An opened row is read before the loop goes back, so that the loop returns what each row showed (fix round 4).
            if (call.effect == RowEffect.OPEN_AND_RETURN) run.fresh().let { pages += run.observe(it, last = null, targetKey = null) }
            step()
            run.screenStep(AgentCall.Back(call.reason))
        }

        override suspend fun interrupted(): LoopStop? {
            currentCoroutineContext().ensureActive()
            return LoopStop.PAUSED.takeIf { run.gate() }
        }

        // The call's own step pays for the first action; each later action needs a step that the round's limits still allow.
        override fun stepsLeft(): Int = if ((actions > 0 && run.nextStepReachesLimit()) || pages.sumOf { it.text.length } >= PAGE_CHARS) 0 else 1

        override fun elapsedMillis(): Long = run.ports.clock.elapsedMillis()

        private fun step() {
            if (actions++ > 0) run.loopStep()
        }
    }

    private companion object {
        const val PAGE_CHARS = 16_000

        // How many of the rows that show a loop's question names; it counts the rest.
        const val LISTED = 5
        const val FORMATTING = "Formatting (red text, strikethrough)"
        const val NOT_A_LIST = "That element is no list."
        const val TOO_LONG = "No merged list of rows: it would not fit in one result beside the pages."
    }
}
