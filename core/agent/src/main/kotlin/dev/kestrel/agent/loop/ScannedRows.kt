package dev.kestrel.agent.loop

import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.screen.model.ScreenSnapshot

/** Fuse adjacent views only when their overlap is unambiguous. Equal neighbours are separate occurrences. */
internal class ScannedRows {
    private class Row(val texts: List<String>, val labels: List<String>, val marks: Set<String>) {
        fun merge(other: Row): Row {
            val fuller = if (texts.size > other.texts.size) this else other
            return Row(fuller.texts, fuller.labels, marks + other.marks)
        }
    }

    private val rows = mutableListOf<Row>()
    private var previousSize = 0
    private var uncertain = false

    fun add(snapshot: ScreenSnapshot, list: Int, table: ObservationTable, styles: Map<Int, String>) {
        if (uncertain) return
        val elements = snapshot.elements
        val page = ListRows.of(snapshot, list, RowEffect.READ, null).map { row ->
            val entries = (listOf(row.index) + ListRows.descendants(snapshot, row.index)).mapNotNull { table.byKey(elements[it].key) }
            val labels = entries.map { it.shownLabel }.filter { it.startsWith('"') }
            if (labels.isEmpty() || row.texts.isEmpty() || entries.any { it.password || it.editable }) {
                uncertain = true
                return
            }
            Row(row.texts, labels, entries.mapNotNull { styles[it.number] }.toSet())
        }
        if (rows.isNotEmpty()) {
            val overlap = (2..minOf(page.size, previousSize)).singleOrNull { size -> matches(page, size) }
            if (overlap == null) {
                uncertain = true
                return
            }
            val start = rows.size - overlap
            for (i in 0 until overlap) rows[start + i] = rows[start + i].merge(page[i])
            rows += page.drop(overlap)
        } else {
            rows += page
        }
        previousSize = page.size
    }

    // The top of the new page and the bottom of the previous one can show only part of a row.
    private fun matches(page: List<Row>, size: Int): Boolean {
        var exact = 0
        for (i in 0 until size) {
            val old = rows[rows.size - size + i].texts
            val new = page[i].texts
            when {
                old == new -> exact++
                i == 0 && old.containsAll(new) -> continue
                i == size - 1 && new.containsAll(old) -> continue
                else -> return false
            }
        }
        return exact >= 2
    }

    fun summary(): String? {
        if (uncertain || rows.isEmpty()) return null
        val groups = rows.withIndex().groupBy { it.value.marks }
        return buildString {
            append("${rows.size} rows in reading order, combining overlapping pages. Row numbers are not targets.")
            for ((marks, group) in groups) {
                val style = if (marks.isEmpty()) "no formatting detected" else marks.joinToString()
                append("\n${group.size} rows with $style: ${group.joinToString { (it.index + 1).toString() }}")
            }
            for ((index, row) in rows.withIndex()) {
                append("\nRow ${index + 1}: ")
                if (row.marks.isNotEmpty()) append("[${row.marks.joinToString()}] ")
                append(row.labels.joinToString(" | "))
            }
        }
    }
}
