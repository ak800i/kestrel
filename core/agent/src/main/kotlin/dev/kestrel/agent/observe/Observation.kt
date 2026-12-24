package dev.kestrel.agent.observe

import dev.kestrel.agent.port.Expect
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollAxis
import dev.kestrel.screen.model.Signature

/**
 * What [ObservationBuilder] needs for one observation. [last] is the text of the "Last:" line without "Last: ", built
 * from texts that are already redacted; [previous] is the observation before, for the stars; [lastTargetKey] the key
 * that the last action targeted, which the cap never drops; [ocr] the OCR lines of `look_closer` (design D20), and
 * [maskedOcr] the OCR lines that the observation leaves out but a screenshot shows, which the redactor's one pass reads
 * with the others so that the table's masks cover them (spec 12.6); [ocrCopies] the lines that `look_closer` read twice
 * and gave once ([dev.kestrel.agent.port.EyesPort.once]), which the pass reads after the screen and the masks cover with
 * the lines that they overlap.
 */
data class ObservationInput(
    val step: Int,
    val snapshot: ScreenSnapshot,
    val appLabel: String?,
    val last: String? = null,
    val previous: Observation? = null,
    val lastTargetKey: String? = null,
    val ocr: List<OcrLine> = emptyList(),
    val maskedOcr: List<OcrLine> = emptyList(),
    val ocrCopies: List<OcrLine> = emptyList(),
) {
    override fun toString(): String =
        "ObservationInput(step=$step, elements=${snapshot.elements.size}, last=${last?.length ?: 0} chars, previous=${previous?.step}, ocr=${ocr.size})"
}

/**
 * One numbered line of an observation (design D8): what the tools need to act on it. [label] is the raw label of the
 * snapshot, which never goes into a request; [shownLabel] is the label as the observation showed it (redacted, quoted,
 * escaped and cut), which the result lines and summaries use, and `(no label)` without one. An OCR line has no [key].
 * [redacted] is true when the redactor changed any text of the line, so that a screenshot blacks it out (design D20;
 * review 3 M6).
 */
data class TableEntry(
    val number: Int,
    val key: String?,
    val label: String?,
    val shownLabel: String,
    /**
     * What names the element as the model sees it, unredacted (plan 8E): the rule that renders [shownLabel], such as a row's
     * texts joined by " · ", where [label] is the screen layer's name of the element. A model-written label, such as a
     * route's, is matched against it, never against [label].
     */
    val viewLabel: String?,
    val className: String?,
    val packageName: String?,
    val windowId: Int,
    val bounds: IntRect,
    val editable: Boolean,
    val password: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val scrollable: Boolean,
    val scrollAxis: ScrollAxis?,
    val ocr: Boolean,
    /** Whether the element is content that a vision parse found, whose words name no action (plan 9B, fix round 2). */
    val content: Boolean = false,
    val redacted: Boolean = false,
    /** Whether the element is a slider, which set_slider may move, and its value in percent (design D19 of sub-project 6). */
    val slider: Boolean = false,
    val sliderPercent: Int? = null,
    /**
     * The element's whole text, redacted, when its line cut it (plan 9B, A78): a field's value, or a label or a row's texts
     * joined by " · ". `look_closer` on the element reads it in pages. Null when the line shows the whole text, and for a
     * password or data-sensitive element or a row that holds one, whose text past the cut never leaves the phone (A79).
     */
    val fullText: String? = null,
) {
    /** What the element must still look like when the agent acts on it (design D32 item 27). */
    val expect: Expect get() = Expect(label, className, packageName, editable, password, checkable)

    override fun toString(): String =
        "TableEntry(number=$number, label=${label?.length ?: 0} chars, class=${className?.substringAfterLast('.')}, ocr=$ocr)"
}

/**
 * The numbers of one observation; they are valid only while it is the newest. [redactedBounds] holds the bounds of every
 * element and OCR line whose text the redactor changed, also of those that the cap left out, so that a screenshot's
 * masks cover every one of them (design D20; review 3-2 N1, review 4-2 I4). [frontWindowId] is the ID of the window that
 * the observation treats as in front, such as a dialog or a picker, or null when it shows none.
 */
class ObservationTable(
    val entries: List<TableEntry>,
    val redactedBounds: List<IntRect> = entries.filter { it.redacted }.map { it.bounds },
    val frontWindowId: Int? = null,
    /**
     * The keys of the elements whose texts the observation's redaction pass read and left unchanged: an element's own line,
     * and the elements inside a row whose line it left unchanged (spec 12.6). Only these texts may reach the model outside
     * their lines, as a tap's readout of digits does (plan 9B, A79).
     */
    val plainKeys: Set<String> = emptySet(),
) {
    private val byNumber = entries.associateBy { it.number }
    private val byKeys = entries.filter { it.key != null }.associateBy { it.key!! }

    val size: Int get() = entries.size

    fun entry(number: Int): TableEntry? = byNumber[number]

    fun byKey(key: String): TableEntry? = byKeys[key]

    override fun toString(): String = "ObservationTable(size=$size)"
}

/**
 * An observation (design D8): its [text] as the model reads it, its numbers, and what the loop needs from it. [title]
 * is the screen's title, already redacted, without quotes; [keys] are the keys of the elements that it showed, for the
 * next observation's stars; [notifications] the number of hidden notifications (design D9); [shownAppLabel] is the
 * launcher label as the header showed it, redacted; [quoting] is how the observation quoted its untrusted text (design
 * D13 of sub-project 6), which "First screen:" uses too. [betweenScreens] says that Android gave its window list between two
 * screens (ScreenTree.betweenScreens), as the snapshots' check can end; such an observation is no [screen] of a routine.
 */
class Observation(
    val step: Int,
    val text: String,
    val table: ObservationTable,
    val packageName: String?,
    val appLabel: String?,
    val title: String?,
    val signature: Signature,
    val keys: Set<String>,
    val notifications: Int,
    val shownAppLabel: String? = appLabel,
    val quoting: Quoting,
    val betweenScreens: Boolean,
    /** The app windows' content before prompt formatting and capping, or null when no app was observed (spec 11.7). */
    val fingerprint: String?,
) {
    /** The screen that a routine's step records of this observation (section 11.9): its signature, or none between two screens. */
    val screen: Signature? get() = signature.takeUnless { betweenScreens }

    /**
     * This observation with a note at the end of each line that [notes] names by its number, such as the formatting that
     * Kestrel read of a list's texts (spec 11.3); the same observation when there are none.
     */
    fun withNotes(notes: Map<Int, String>): Observation {
        if (notes.isEmpty()) return this
        val noted = Normalizer.lines(text).joinToString("\n") { line ->
            LINE_NUMBER.find(line)?.let { notes[it.groupValues[1].toInt()] }?.let { "$line $it" } ?: line
        }
        return Observation(
            step, noted, table, packageName, appLabel, title, signature, keys, notifications, shownAppLabel, quoting, betweenScreens, fingerprint,
        )
    }

    /**
     * The text once a newer observation exists (design D3): the first line starts with [heading], "Earlier screen (step N)"
     * unless a caller names the screen otherwise, and "; its numbers are no longer valid.", and the numbers at the start of
     * each line, in "Focus:" and in the "Last:" line become `(n)`, while a `[n]` inside quoted screen text stays.
     */
    fun earlier(heading: String = "Earlier screen (step $step)"): String {
        val lines = Normalizer.lines(text)
        return lines.mapIndexed { index, line ->
            when {
                index == 0 -> relabel(line.replaceFirst(HEADER_NUMBER, "$heading; its numbers are no longer valid."))
                line.startsWith(LAST) -> relabel(line)
                else -> LINE_NUMBER.replace(line) { "(${it.groupValues[1]})${it.groupValues[2]}" }
            }
        }.joinToString("\n")
    }

    /** The one-line form of a task's first observation (design D3). */
    fun firstScreen(): String {
        val app = shownAppLabel?.let { quoting.bare(it, ScreenText.LABEL_LIMIT) }
            ?: packageName?.let { ScreenText.bare(it, ScreenText.LABEL_LIMIT) } ?: "an unknown app"
        return if (title == null) "First screen: $app." else "First screen: $app, ${quoting.quote(title, ScreenText.LABEL_LIMIT)}."
    }

    override fun toString(): String = "Observation(step=$step, length=${text.length}, entries=${table.size}, notifications=$notifications)"

    companion object {
        private val HEADER_NUMBER = Regex("^Observation \\d+")

        /** The start of the line that says what the last action did, which [ObservationBuilder] writes. */
        internal const val LAST = "Last: "

        private val LINE_NUMBER = Regex("^\\[(\\d+)](\\*?)")

        /**
         * `[n]` → `(n)` outside the quotes of [line]. An escaped `\"` neither starts nor ends a quote; the app's label in
         * the header is escaped without quotes.
         */
        private fun relabel(line: String): String {
            val out = StringBuilder(line.length)
            var quoted = false
            var index = 0
            while (index < line.length) {
                val char = line[index]
                when {
                    char == '\\' && index + 1 < line.length -> {
                        out.append(char).append(line[index + 1])
                        index += 2
                        continue
                    }
                    char == '"' -> quoted = !quoted
                    !quoted && char == '[' -> {
                        val match = Regex("\\[(\\d+)]").matchAt(line, index)
                        if (match != null) {
                            out.append('(').append(match.groupValues[1]).append(')')
                            index += match.value.length
                            continue
                        }
                    }
                }
                out.append(char)
                index++
            }
            return out.toString()
        }
    }
}
