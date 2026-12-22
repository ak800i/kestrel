package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.screen.model.ScreenSnapshot

/**
 * The rows of a list that `repeat` read, joined across its pages into one numbered list (spec 11.4). Pages join only by
 * the list's own row positions ([dev.kestrel.screen.model.ScreenElement.listRow]), which name an item whatever it shows:
 * two equal rows at two positions are two rows, and the same position on two pages is one row. A page joins only when its
 * positions continue the rows before it without a gap, and a row that two pages show must show the same texts, or a part
 * of them at a page's edge, in the same state. Otherwise there is no joined list, and [summary] says why.
 */
internal class ScannedRows {
    /** One text of a row: its words, as the model reads them, and what Kestrel read of its formatting. */
    private data class Text(val raw: String, val shown: String, val checked: Boolean, val marks: Set<TextMark>)

    /** A row by its position: its texts in reading order, its checkbox's state, and its line when its texts are redacted. */
    private data class Row(val texts: List<Text>, val state: Boolean?, val redacted: String?) {
        fun sameItem(other: Row): Boolean = state == other.state && redacted == other.redacted &&
            (inOrder(texts.map { it.raw }, other.texts.map { it.raw }) || inOrder(other.texts.map { it.raw }, texts.map { it.raw }))

        // The fuller of the two readings of one item, each text checked where either page checked it.
        fun join(other: Row): Row {
            val (whole, part) = if (texts.size >= other.texts.size) this to other else other to this
            val left = part.texts.toMutableList()
            return copy(
                texts = whole.texts.map { text ->
                    val same = left.indexOfFirst { it.raw == text.raw }.takeIf { it >= 0 }?.let(left::removeAt) ?: return@map text
                    text.copy(checked = text.checked || same.checked, marks = text.marks + same.marks)
                },
            )
        }

        // Whether [part] is [whole]'s texts with some left out, in the same order, as a row at a page's edge shows them.
        private fun inOrder(part: List<String>, whole: List<String>): Boolean {
            var at = 0
            for (text in part) {
                at = whole.subList(at, whole.size).indexOf(text).takeIf { it >= 0 }?.let { it + at + 1 } ?: return false
            }
            return true
        }

        val checked: Boolean get() = redacted == null && texts.all { it.checked }
    }

    private val rows = sortedMapOf<Int, Row>()
    private var broken: String? = null
    private var unpositioned = false

    /** Adds the page [snapshot] of [list], whose [formatting] Kestrel read, with each text quoted by [quote]. */
    fun add(snapshot: ScreenSnapshot, list: Int, table: ObservationTable, formatting: ListFormatting, quote: (String) -> String) {
        if (broken != null) return
        val elements = snapshot.elements
        val texts = formatting.texts(table)
        val listed = ListRows.of(snapshot, list, RowEffect.READ, null)
        // A list without positions can still be one page, whose rows its order tells apart; a second page cannot join it.
        val positioned = listed.all { elements[it.index].listRow != null }
        if ((!positioned && rows.isNotEmpty()) || unpositioned) return stop(NO_POSITIONS)
        unpositioned = !positioned
        val page = sortedMapOf<Int, Row>()
        for ((order, row) in listed.withIndex()) {
            val position = if (positioned) elements[row.index].listRow!! else order
            val inside = (listOf(row.index) + ListRows.descendants(snapshot, row.index)).toSet()
            val entries = texts.filterValues { indices -> indices.any { it in inside } }
            val redacted = entries.keys.filter { it.redacted }.takeIf { it.isNotEmpty() }?.joinToString(" | ") { it.shownLabel }
            val shown = entries.values.flatten().filter { it in inside }.map { index ->
                val raw = elements[index].text.orEmpty()
                val checked = formatting.looked && index in formatting.checked
                Text(raw, if (redacted == null) quote(raw) else "", checked, formatting.marks[index].orEmpty())
            }
            if (page.put(position, Row(shown, row.checked, redacted)) != null) return stop(NO_POSITIONS)
        }
        if (page.isEmpty()) return
        if (page.lastKey() - page.firstKey() + 1 != page.size) return stop(GAP)
        if (rows.isNotEmpty() && (page.firstKey() > rows.lastKey() + 1 || page.firstKey() < rows.firstKey())) return stop(GAP)
        for ((position, row) in page) {
            val known = rows[position]
            if (known != null && !known.sameItem(row)) return stop(CHANGED)
            rows[position] = known?.join(row) ?: row
        }
    }

    private fun stop(why: String) {
        broken = why
    }

    /** The joined rows with their formatting, or the sentence that says why no joined list could be made. */
    fun summary(): String {
        broken?.let { return "No merged list of rows: $it." }
        val shown = rows.values.filter { it.texts.isNotEmpty() || it.redacted != null }
        if (shown.isEmpty()) return "No merged list of rows: the pages showed no rows with text."
        fun numbers(rows: List<IndexedValue<Row>>) = rows.joinToString { (it.index + 1).toString() }
        val numbered = shown.withIndex().toList()
        return buildString {
            append("${shown.size} rows in reading order, joined across pages by the list's own row positions; ")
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
    }
}
