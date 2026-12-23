package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.Observation
import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.Tools
import dev.kestrel.safety.Category
import dev.kestrel.safety.Confirmation
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollMotion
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
    val measuringScroll: Boolean get() = active?.effect == RowEffect.READ
    private var covered: Category? = null

    suspend fun step(call: AgentCall.Repeat): Done {
        val entry = run.observation.table.entry(call.list)
        val listKey = entry?.key ?: return Done(call.tool, Outcome.Failed(NOT_A_LIST), entry)
        val first = run.fresh()
        val listIndex = first.elements.indexOfFirst { it.key == listKey }.takeIf { it >= 0 && ListRows.isList(first.elements[it]) }
            ?: return Done(call.tool, Outcome.Failed(NOT_A_LIST), entry)
        val className = first.elements[listIndex].className
        val spec = LoopSpec(call.effect, call.control, call.match, call.count, call.stopText)
        active = call
        val screen = Screen(call, listKey, className)
        val record = try {
            ListLoop(spec, screen).run()
        } finally {
            active = null
            covered = null
        }
        val brief = if (call.effect == RowEffect.READ) "repeat read ${screen.pages.size} pages" else "repeat did ${record.handled.size} rows"
        val result = line(record, brief)
        // Each page is named by the loop's own step, the one that the checklist and finish take as the read's evidence, not
        // by the step at which its screen was read: the loop's later actions count as steps that prove nothing.
        val pages = screen.pages.mapIndexed { index, page -> page.earlier("Page ${index + 1} of ${screen.pages.size} of the read at step ${run.replies}") }
        val end = run.fresh()
        // The screen that the loop ended on is the newest observation; a read reads its rows too, unless it read that screen
        // as its last page already.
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

    /** The question of a loop's first delete, which says that its yes covers the loop's deletes; [confirmation] unchanged otherwise. */
    fun question(confirmation: Confirmation): Confirmation {
        val call = active?.takeIf { confirmation.category == Category.DELETING } ?: return confirmation
        val rows = call.count?.let { "up to $it rows" } ?: "every matching row"
        val prefix = "This repeats it for $rows of the list. "
        return confirmation.copy(question = prefix + confirmation.question, spoken = prefix + confirmation.spoken)
    }

    /** The owner said yes to [confirmation] inside a loop: its category is covered for the rest of the loop. */
    fun confirmed(confirmation: Confirmation) {
        if (active != null && confirmation.category == Category.DELETING) covered = confirmation.category
    }

    /** Whether the loop's earlier yes covers [confirmation]: a delete inside the same loop. */
    fun covers(confirmation: Confirmation): Boolean = active != null && covered != null && confirmation.category == covered

    // The record in fixed words, with each item's key quoted as screen text.
    private fun line(record: LoopRecord, brief: String): String {
        val items = record.handled.joinToString("; ") { run.quoting.untrusted(it, ScreenText.VALUE_LIMIT) { text -> run.redactor.redact(text) } }
        val detail = record.detail?.let { " ($it)" }.orEmpty()
        return "$brief${if (items.isEmpty()) "" else ": $items"}; it stopped: ${record.stop.wire}$detail; " +
            "the list's end ${if (record.listEnd) "was reached" else "was not reached"}; ${record.actions} actions."
    }

    private inner class Screen(private val call: AgentCall.Repeat, private val listKey: String, private val className: String?) : LoopScreen {
        val pages = mutableListOf<Observation>()
        val rows = ScannedRows()
        private var motion: ScrollMotion? = null
        override val moved: Boolean get() = (motion?.delta ?: 0) > 0
        private val styles = ListTextStyles(run)

        // The newest screen whose rows the read took, how many it took, and at how many Kestrel could look for formatting.
        private var newest: ListFormatting? = null
        private var screens = 0
        private var looked = 0

        // The loop's actions so far: the first is the step of the call itself, as a tap is, and each later one a step of its own.
        private var actions = 0

        override suspend fun read(): ScreenSnapshot? = run.fresh()

        // The list by its key, or after a change of keys the front window's one list of the same class.
        override fun list(snapshot: ScreenSnapshot): Int? {
            val elements = snapshot.elements
            elements.indexOfFirst { it.key == listKey }.takeIf { it >= 0 }?.let { return it }
            return elements.indices.filter { elements[it].className == className && ListRows.isList(elements[it]) }.singleOrNull()
        }

        override suspend fun act(snapshot: ScreenSnapshot, control: Int): LoopScreen.Acted {
            val table = run.observe(snapshot, last = null, targetKey = null).table
            val number = table.entries.firstOrNull { it.key == snapshot.elements[control].key }?.number ?: return LoopScreen.Acted(ran = false, LoopStop.REFUSED)
            step()
            val done = run.screenStep(AgentCall.Tap(number, call.reason, call.category))
            if (done.held != null || !done.executed) return LoopScreen.Acted(ran = false, LoopStop.PAUSED)
            return LoopScreen.Acted(ran = !done.failed, if (done.failed) LoopStop.REFUSED else null)
        }

        override suspend fun scroll(snapshot: ScreenSnapshot, list: Int): LoopStop? {
            val observation = run.observe(snapshot, last = null, targetKey = null)
            val number = observation.table.byKey(snapshot.elements[list].key)?.number ?: return LoopStop.LIST_GONE
            if (call.effect == RowEffect.READ) {
                val formatting = take(snapshot, list, observation.table)
                pages += observation.withNotes(formatting.notes(observation.table, run::quoted))
            }
            step()
            val done = run.screenStep(AgentCall.Scroll(Direction.DOWN, number, call.reason, Category.READING))
            motion = done.motion
            return when {
                done.held != null -> LoopStop.PAUSED
                !done.executed || done.failed -> LoopStop.REFUSED
                done.outcome == Outcome.NothingChanged && !moved -> LoopStop.LIST_END
                else -> null
            }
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

        // The rows of one screen of the list and their formatting, read once per screen.
        private suspend fun take(snapshot: ScreenSnapshot, list: Int, table: ObservationTable): ListFormatting {
            val formatting = styles.read(snapshot, list, table)
            rows.add(snapshot, list, table, formatting, run::quoted, motion)
            motion = null
            newest = formatting
            screens++
            if (formatting.looked) looked++
            return formatting
        }

        /** Which screens of the read Kestrel looked at for formatting; a line without a mark there showed none that it read. */
        fun formattingLine(): String? = when {
            call.effect != RowEffect.READ || screens == 0 -> null
            looked == screens -> "Formatting (red text, strikethrough) was read on every screen of this read; a text without a mark showed none."
            looked == 0 -> "Formatting (red text, strikethrough) was not read on this list; its lines say nothing about it."
            else -> "Formatting (red text, strikethrough) was read on $looked of $screens screens of this read; lines without a mark on the others say nothing about it."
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
        const val NOT_A_LIST = "That element is no list."
        const val TOO_LONG = "No merged list of rows: it would not fit in one result beside the pages."
    }
}
