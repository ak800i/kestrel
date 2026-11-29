package dev.kestrel.safety

/**
 * A screen's lines after the one pass ([Redactor.screen]): [lines] by the index of the input, each line's texts in its
 * order, without hidden characters and with their parts of every secret replaced.
 */
class ScreenRedaction internal constructor(private val inputs: List<ScreenLine>, val lines: List<List<String>>) {
    /** Whether the pass changed a text of the line at [index], so that a screenshot's mask covers it (design D20). */
    fun changed(index: Int): Boolean = lines[index] != inputs[index].parts.map { it.text }

    override fun toString(): String = "ScreenRedaction(lines=${lines.size})"
}
