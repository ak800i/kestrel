package dev.kestrel.customization.review

import com.github.difflib.DiffUtils
import com.github.difflib.patch.DeltaType

enum class DiffKind { SAME, ADDED, REMOVED }

/** One line of a diff. toString prints only its kind and length. */
data class DiffLine(val kind: DiffKind, val text: String) {
    override fun toString(): String = "DiffLine($kind, ${text.length} chars)"
}

/**
 * A candidate's line diff against its base (spec 22.3.4; B77): Myers' diff of java-diff-utils over the two texts' lines,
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

    private fun lines(text: String): List<String> =
        if (text.isEmpty()) emptyList() else text.replace("\r\n", "\n").replace('\r', '\n').removeSuffix("\n").split('\n')
}
