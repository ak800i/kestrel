package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.screen.model.MeasuredScroll
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollEvidence

/** Row identity comes from adapter positions or measured movement, never from labels (spec 11.4). */
internal class ScannedRows {
    /** One text of a row: its words, as the model reads them, and what Kestrel read of its formatting. */
    private data class Text(val raw: String, val shown: String, val checked: Boolean, val marks: Set<TextMark>)

    /** A row by its position: its texts in reading order, its checkbox's state, and its line when its texts are redacted. */
    private data class Row(val texts: List<Text>, val state: Boolean?, val redacted: String?, val edge: Boolean) {

        // The fuller of the two readings of one item, each text checked where either page checked it.
        fun join(other: Row, measured: Boolean): Row? {
            if (redacted != other.redacted) return null
            if (state != other.state && !(measured && ((state == null && edge) || (other.state == null && other.edge)))) return null
            val (whole, part) = if (texts.size >= other.texts.size) this to other else other to this
            if (measured && !part.edge && part.texts.size != whole.texts.size) return null
            var at = 0
            val joined = whole.texts.map { text ->
                val same = part.texts.getOrNull(at)?.takeIf { it.raw == text.raw } ?: return@map text
                at++
                if (text.checked && same.checked && text.marks != same.marks) return null
                text.copy(checked = text.checked || same.checked, marks = text.marks + same.marks)
            }
            if (at != part.texts.size) return null
            return whole.copy(texts = joined, state = state ?: other.state, edge = edge && other.edge)
        }

        val checked: Boolean get() = redacted == null && texts.all { it.checked }
    }

    private val rows = sortedMapOf<Int, Row>()
    private var broken: String? = null
    private var previous: ListPage? = null
    private var positioned: Boolean? = null

    /** Whether the next page can join only by a measured drag: the pages so far have rows without positions and still merge. */
    val needsMeasure: Boolean get() = broken == null && positioned == false

    /**
     * Adds the page [snapshot] of [list], whose [formatting] Kestrel read, with each text quoted by [quote]; [measured] is the
     * drag that reached it, which a page of a list without row positions needs, and [snapshot] is the screen that it measured.
     */
    fun add(snapshot: ScreenSnapshot, list: Int, table: ObservationTable, formatting: ListFormatting, quote: (String) -> String, measured: MeasuredScroll?) {
        if (broken != null) return
        val elements = snapshot.elements
        val texts = formatting.texts(table)
        val listed = ListRows.of(snapshot, list, RowEffect.READ, null)
        if (listed.isEmpty()) return stop("a page showed no rows")
        val indexed = listed.all { elements[it.index].listRow != null }
        if (positioned != null && positioned != indexed) return stop(NO_POSITIONS)
        positioned = indexed
        val viewport = elements[list]
        val bounds = listed.map { elements[it.index].bounds }
        val before = previous
        val follow = if (before == null || indexed) {
            Follow.At(0, null)
        } else {
            if (listed.any { elements[it.index].listRow != null }) return stop(NO_POSITIONS)
            when (val next = before.next(viewport, bounds, measured)) {
                is Follow.Conflict -> return stop(next.why)
                is Follow.At -> next
            }
        }
        val start = follow.start
        // A drag without scroll events left the list's content, and so what its last report said, as it was.
        val motion = when (val evidence = measured?.evidence) {
            is ScrollEvidence.Valid -> evidence.motion
            ScrollEvidence.Absent -> before?.motion
            else -> null
        }
        previous = ListPage(viewport, bounds, start, motion, follow.offsets)
        val page = sortedMapOf<Int, Row>()
        for ((order, row) in listed.withIndex()) {
            val position = if (indexed) elements[row.index].listRow!! else start + order
            val box = elements[row.index].bounds
            val edge = box.top <= viewport.bounds.top || box.bottom >= viewport.bounds.bottom
            val inside = (listOf(row.index) + ListRows.descendants(snapshot, row.index)).toSet()
            val entries = texts.filterValues { indices -> indices.any { it in inside } }
            val redacted = entries.keys.filter { it.redacted }.takeIf { it.isNotEmpty() }?.joinToString(" | ") { it.shownLabel }
            val shown = entries.values.flatten().filter { it in inside }.map { index ->
                val raw = elements[index].text.orEmpty()
                val checked = formatting.looked && index in formatting.checked
                Text(raw, if (redacted == null) quote(raw) else "", checked, formatting.marks[index].orEmpty())
            }
            if (page.put(position, Row(shown, row.checked, redacted, edge)) != null) return stop(NO_POSITIONS)
        }
        if (page.lastKey() - page.firstKey() + 1 != page.size) return stop(GAP)
        if (rows.isNotEmpty() && (page.firstKey() > rows.lastKey() + 1 || page.firstKey() < rows.firstKey())) return stop(GAP)
        for ((position, row) in page) {
            val known = rows[position]
            rows[position] = if (known == null) row else known.join(row, !indexed) ?: return stop(CHANGED)
        }
        // Every merged row is one of the list's items, the first of them at the lowest offset that the reported ranges allow.
        if (motion != null && motion.count >= 0 && (follow.offsets?.first ?: 0) + rows.size > motion.count) return stop(TOO_MANY)
    }

    /** Leaves no merged list, because a drag's evidence was invalid ([why]): its pages stay, but no row count holds. */
    fun void(why: String) {
        if (broken == null) stop(why)
    }

    /** How many rows of the merged list stayed without a reading of their formatting, or null when there is no merged list. */
    fun unchecked(): Int? = if (broken != null) null else shownRows().count { !it.checked }

    private fun shownRows() = rows.values.filter { it.texts.isNotEmpty() || it.redacted != null }

    private fun stop(why: String) {
        broken = why
    }

    /** The joined rows with their formatting, or the sentence that says why no joined list could be made. */
    fun summary(): String {
        broken?.let { return "No merged list of rows: $it." }
        val shown = shownRows()
        if (shown.isEmpty()) return "No merged list of rows: the pages showed no rows with text."
        fun numbers(rows: List<IndexedValue<Row>>) = rows.joinToString { (it.index + 1).toString() }
        val numbered = shown.withIndex().toList()
        return buildString {
            append("${shown.size} rows in reading order, ")
            append(if (positioned == true) "joined across pages by the list's own row positions; " else "by measured row bounds; ")
            append("a row that two pages showed is counted once. Row numbers are not targets.")
            for (mark in TextMark.entries) {
                val with = numbered.filter { (_, row) -> row.texts.any { mark in it.marks } }
                if (with.isNotEmpty()) append("\nRows with ${mark.wire}: ${numbers(with)}")
            }
            val plain = numbered.filter { (_, row) -> row.checked && row.texts.all { it.marks.isEmpty() } }
            if (plain.isNotEmpty()) append("\nRows with no formatting detected: ${numbers(plain)}")
            val unchecked = numbered.filter { (_, row) -> !row.checked }
            if (unchecked.isNotEmpty()) append("\nRows whose formatting was not checked: ${numbers(unchecked)}")
            for ((index, row) in numbered) {
                append("\nRow ${index + 1}: ")
                if (row.redacted != null) {
                    append(row.redacted)
                    continue
                }
                append(
                    row.texts.joinToString(" · ") { text ->
                        val said = when {
                            !text.checked -> " [${ListFormatting.NOT_CHECKED}]"
                            text.marks.isNotEmpty() -> " [${TextMark.said(text.marks)}]"
                            else -> ""
                        }
                        text.shown + said
                    },
                )
            }
        }
    }

    override fun toString(): String = "ScannedRows(rows=${rows.size}, broken=${broken != null})"

    private companion object {
        const val NO_POSITIONS = "the list does not give each row a position of its own"
        const val GAP = "a page did not continue the rows before it without a gap"
        const val CHANGED = "a row showed other texts or another state on another page"
        const val TOO_MANY = "the pages hold more rows than the list reports"
    }
}
