package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.observe.TableEntry
import dev.kestrel.agent.port.BoxTrace
import dev.kestrel.agent.port.Capture
import dev.kestrel.agent.port.FormattingTrace
import dev.kestrel.agent.port.InkTrace
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree

/**
 * What Kestrel read of the formatting of a list's texts on one [snapshot] (spec 11.6): whether it looked at the page at
 * all ([looked]), the texts that it [checked], by their indices in the snapshot, and the [marks] that it found on them. A
 * text that it did not check has no answer, which is not the same as a text without marks. It says what the app drew,
 * never what the app means by it.
 */
internal class ListFormatting(
    val snapshot: ScreenSnapshot,
    val list: Int,
    val looked: Boolean,
    val checked: Set<Int> = emptySet(),
    val marks: Map<Int, Set<TextMark>> = emptyMap(),
    /** How many texts the pixels gave no answer for, by why, which only the run's log counts. */
    val unclear: Map<TextInk.Why, Int> = emptyMap(),
) {
    /** Whether this reading belongs to [other], the same screen in the same state. */
    fun of(other: ScreenSnapshot): Boolean = other.windows == snapshot.windows && other.elements == snapshot.elements

    /** The texts of the list's rows that an observation's [table] shows, by the entry that shows each, in reading order. */
    fun texts(table: ObservationTable): Map<TableEntry, List<Int>> = texts(snapshot, list).mapNotNull { index ->
        entry(snapshot, list, table, index)?.let { it to index }
    }.groupBy({ it.first }, { it.second })

    /**
     * The note of each entry of [table] whose texts this reading looked at, by its number: the marks of each text, and the
     * texts that it could not check. An entry whose texts were all checked and showed no mark has none. [quote] quotes a
     * text for the model; an entry with one text needs no quote. A redacted entry's texts are never quoted, because the
     * redactor read a secret across them that no single text shows, and none of them is read: its note says only that its
     * formatting was not checked.
     */
    fun notes(table: ObservationTable, quote: (String) -> String): Map<Int, String> {
        if (!looked) return emptyMap()
        return texts(table).mapNotNull { (entry, indices) ->
            if (entry.redacted) return@mapNotNull entry.number to "[$NOT_CHECKED]"
            val parts = indices.mapNotNull { index ->
                val said = when {
                    index !in checked -> NOT_CHECKED
                    else -> marks[index]?.takeIf { it.isNotEmpty() }?.let { TextMark.said(it) } ?: return@mapNotNull null
                }
                if (indices.size == 1) said else "$said: ${quote(snapshot.elements[index].text.orEmpty())}"
            }
            parts.takeIf { it.isNotEmpty() }?.let { entry.number to "[${it.joinToString("; ")}]" }
        }.toMap()
    }

    override fun toString(): String = "ListFormatting(looked=$looked, checked=${checked.size}, marked=${marks.size})"

    companion object {
        const val NOT_CHECKED = "formatting not checked"

        /** The texts of [list]'s rows whose formatting can be read: shown, not typed in, in the list's window. */
        fun texts(snapshot: ScreenSnapshot, list: Int): List<Int> {
            val elements = snapshot.elements
            return elements.indices.filter { index ->
                val element = elements[index]
                !element.text.isNullOrBlank() && !element.editable && element.windowId == elements[list].windowId &&
                    list in ScreenTree.ancestors(snapshot, index)
            }
        }

        /** The entry of [table] that shows the text of element [index]: its own, or the nearest one around it within [list]. */
        fun entry(snapshot: ScreenSnapshot, list: Int, table: ObservationTable, index: Int): TableEntry? =
            (listOf(index) + ScreenTree.ancestors(snapshot, index).takeWhile { it != list })
                .firstNotNullOfOrNull { table.byKey(snapshot.elements[it].key) }
    }
}

/**
 * Reads the formatting of a list's texts on the phone (spec 11.6): red text and strikethrough, which the tree does not hold.
 * It runs only where Kestrel may capture without asking ([FrontCheck.approvedTarget]), captures that window alone, and
 * reads only the boxes of eligible texts, which it chooses before it captures; the pixels never leave the phone, and only
 * the marks reach a model. A capture whose screen changed before the reading is not read.
 */
internal class ListTextStyles(private val run: TaskRun) {
    suspend fun read(snapshot: ScreenSnapshot, list: Int, table: ObservationTable): ListFormatting {
        val started = run.ports.clock.elapsedMillis()
        val chosen = choose(snapshot, list, table)
        val boxes = chosen.filterValues { it == null }.keys.associateWith { snapshot.elements[it].bounds }
        val look = look(snapshot, list, boxes)
        val reading = look.formatting
        val millis = run.ports.clock.elapsedMillis() - started
        run.formatting = run.formatting.let {
            it.copy(
                screens = it.screens + 1, looked = it.looked + (if (reading.looked) 1 else 0), texts = it.texts + boxes.size,
                checked = it.checked + reading.checked.size, marked = it.marked + reading.marks.size, millis = it.millis + millis,
            )
        }
        if (boxes.isNotEmpty()) {
            val unclear = reading.unclear.entries.joinToString { "${it.key.name.lowercase()} ${it.value}" }
            run.log(
                TaskLog.Kind.ACTION,
                "list formatting: ${if (reading.looked) "read" else "not read"}, ${reading.checked.size} of ${boxes.size} texts checked, " +
                    "${reading.marks.size} marked" + (if (unclear.isEmpty()) "" else ", unclear: $unclear") + " ($millis ms)",
            )
        }
        run.ports.requests.traced(trace(snapshot, list, table, chosen, look, started))
        return reading
    }

    // What one look at the screen gave: the reading, how its capture went, when it ended, and what each box gave.
    private class Look(
        val formatting: ListFormatting,
        val capture: String,
        val capturedAt: Long? = null,
        val boxes: Map<Int, Pair<String, InkTrace?>> = emptyMap(),
    )

    private suspend fun look(snapshot: ScreenSnapshot, list: Int, boxes: Map<Int, IntRect>): Look {
        val unread = ListFormatting(snapshot, list, looked = false)
        val notTaken = Look(unread, FormattingTrace.NOT_TAKEN)
        if (boxes.isEmpty()) return notTaken
        val target = run.frontCheck.approvedTarget(snapshot)?.takeIf { it.windowId == snapshot.elements[list].windowId } ?: return notTaken
        return run.advisory("list formatting", notTaken) {
            when (val capture = run.frontCheck.capture(target)) {
                is Capture.Captured -> capture.image.use {
                    val capturedAt = run.ports.clock.elapsedMillis()
                    val now = run.frontCheck.afterCapture(capturedAt)
                    if (now == null || !unread.of(now)) Look(unread, FormattingTrace.CHANGED, capturedAt) else styles(snapshot, list, boxes, capture, capturedAt)
                }
                else -> Look(unread, FormattingTrace.REFUSED)
            }
        }
    }

    // Each text of the list and why it may not be read, null for one that may: chosen from the tree before any capture, a
    // text in a row of the list, which its entry shows, whose box lies within the list, and which no password field,
    // data-sensitive element, redacted text or control outside the list's rows covers.
    private fun choose(snapshot: ScreenSnapshot, list: Int, table: ObservationTable): Map<Int, String?> {
        val elements = snapshot.elements
        val parents = ScreenTree.ancestors(snapshot, list)
        val covers = table.redactedBounds + elements.filterIndexed { index, element ->
            // Floating controls can cover text within the same window.
            element.password || element.dataSensitive ||
                (element.clickable && index != list && index !in parents && list !in ScreenTree.ancestors(snapshot, index))
        }.map { it.bounds }
        return ListFormatting.texts(snapshot, list).associateWith { index ->
            val box = elements[index].bounds
            when {
                ListFormatting.entry(snapshot, list, table, index) == null -> BoxTrace.NO_ENTRY
                box.isEmpty -> BoxTrace.EMPTY
                !elements[list].bounds.contains(box) -> BoxTrace.OUTSIDE_LIST
                covers.any { it.intersect(box) != null } -> BoxTrace.COVERED
                else -> null
            }
        }
    }

    // The boxes that the capture shows whole, uncovered and unmasked, read one by one.
    private fun styles(snapshot: ScreenSnapshot, list: Int, boxes: Map<Int, IntRect>, capture: Capture.Captured, capturedAt: Long): Look {
        val image = IntRect(0, 0, capture.image.width, capture.image.height)
        val checked = mutableSetOf<Int>()
        val marks = mutableMapOf<Int, Set<TextMark>>()
        val unclear = sortedMapOf<TextInk.Why, Int>()
        val traces = mutableMapOf<Int, Pair<String, InkTrace?>>()
        for ((index, box) in boxes) {
            val local = IntRect(box.left - capture.originX, box.top - capture.originY, box.right - capture.originX, box.bottom - capture.originY)
            val left = when {
                capture.blocked.any { it.intersect(box) != null } -> BoxTrace.BLOCKED
                capture.appPixels.none { it.contains(box) } -> BoxTrace.OUTSIDE_APP
                !image.contains(local) -> BoxTrace.OUTSIDE_IMAGE
                else -> null
            }
            val pixels = if (left == null) capture.image.pixels(local) else null
            if (pixels == null) {
                traces[index] = (left ?: BoxTrace.OUTSIDE_IMAGE) to null
                continue
            }
            val measured = TextInk.measure(pixels, local.width)
            traces[index] = BoxTrace.READ to measured.trace
            when (val reading = measured.reading) {
                is TextInk.Reading.Seen -> {
                    checked += index
                    if (reading.marks.isNotEmpty()) marks[index] = reading.marks
                }
                is TextInk.Reading.Unclear -> unclear.merge(reading.why, 1, Int::plus)
            }
        }
        return Look(ListFormatting(snapshot, list, looked = true, checked, marks, unclear), FormattingTrace.READ, capturedAt, traces)
    }

    // The measurements of one reading for a debug build's record: counts and coordinates, never a pixel or a text.
    private fun trace(snapshot: ScreenSnapshot, list: Int, table: ObservationTable, chosen: Map<Int, String?>, look: Look, started: Long): FormattingTrace {
        fun IntRect.wire() = listOf(left, top, right, bottom)
        return FormattingTrace(
            run.replies, snapshot.elements[list].bounds.wire(), look.capture, look.capturedAt?.let { it - started } ?: -1,
            chosen.map { (index, left) ->
                val (outcome, ink) = left?.let { it to null } ?: look.boxes[index] ?: (look.capture to null)
                BoxTrace(index, ListFormatting.entry(snapshot, list, table, index)?.number, snapshot.elements[index].bounds.wire(), left ?: outcome, ink)
            },
        )
    }
}
