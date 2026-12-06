package dev.kestrel.customization.review

import com.github.difflib.DiffUtils
import com.github.difflib.patch.DeltaType
import dev.kestrel.commands.text.Normalizer

enum class DiffKind { SAME, ADDED, REMOVED }

/** One line of a diff. toString prints only its kind and length. */
data class DiffLine(val kind: DiffKind, val text: String) {
    override fun toString(): String = "DiffLine($kind, ${text.length} chars)"
}

/**
 * A candidate's line diff against its base (spec 22.3.4; B77), and the lines that a new revision pairs with its old ones
 * ([pairs]; plan 8H): Myers' diff of java-diff-utils over the two texts' lines,
 * with CRLF and LF alike, every line of the candidate in order, a removed line before the line that replaces it. A new
 * file has no base, so all its lines are added.
 */
object LineDiff {
    fun of(base: String?, text: String): List<DiffLine> {
        val old = lines(base.orEmpty())
        val new = lines(text)
        val out = mutableListOf<DiffLine>()
        var at = 0
        for (delta in DiffUtils.diff(old, new).deltas) {
            val source = delta.source
            while (at < source.position) out += DiffLine(DiffKind.SAME, old[at++])
            if (delta.type == DeltaType.DELETE || delta.type == DeltaType.CHANGE) source.lines.forEach { out += DiffLine(DiffKind.REMOVED, it) }
            if (delta.type == DeltaType.INSERT || delta.type == DeltaType.CHANGE) delta.target.lines.forEach { out += DiffLine(DiffKind.ADDED, it) }
            at = source.position + source.size()
        }
        while (at < old.size) out += DiffLine(DiffKind.SAME, old[at++])
        return out
    }

    /**
     * The changed lines that a new revision pairs with old ones (spec 22.8.3; B77; plan 8H, "Changes to the design" 5), each
     * new line's index by its old line's. First every line that the other side still holds is the same line, wherever it
     * moved, and takes no place in a block; then, inside each changed block of Myers' diff, the rest pair by position, as
     * many as both sides have. A line that only one side has, inserted or deleted, pairs with none.
     */
    fun pairs(old: List<String>, new: List<String>): Map<Int, Int> {
        val held = old.toSet()
        val holds = new.toSet()
        return DiffUtils.diff(old, new).deltas.filter { it.type == DeltaType.CHANGE }.flatMap { delta ->
            val gone = delta.source.lines.indices.map { delta.source.position + it }.filter { old[it] !in holds }
            val added = delta.target.lines.indices.map { delta.target.position + it }.filter { new[it] !in held }
            gone.zip(added)
        }.toMap()
    }

    // The file's lines by the one line rule ([Normalizer.lines]), without the empty line after a final line break.
    private fun lines(text: String): List<String> =
        if (text.isEmpty()) emptyList() else Normalizer.lines(text).let { if (it.last().isEmpty()) it.dropLast(1) else it }
}
