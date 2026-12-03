package dev.kestrel.agent.guidance

import dev.kestrel.commands.text.Normalizer

/**
 * The `memory` tool's recall (spec 22.5.5; plan 8E): the pinned entries, private ones included, whose decoded text holds
 * at least half of the query's words, folded as the matcher folds them, best first (ties in the store's order), at most
 * [MAX_MATCHES]; the step shows as many of them as fit the search's budget, under Kestrel's own header, each indented.
 */
object MemoryRecall {
    const val MAX_MATCHES = 10

    /** The result when nothing matches. */
    const val NONE = "No entry of the owner's memory matches."

    fun matches(files: List<MemoryFile>, query: String): List<MemoryEntry> {
        val words = Normalizer.words(query).toSet()
        if (words.isEmpty()) return emptyList()
        return files.flatMap { it.entries }
            .map { entry -> entry to (Normalizer.words(entry.decoded).toSet() intersect words).size }
            .filter { (_, hits) -> hits > 0 && hits * 2 >= words.size }
            .sortedByDescending { it.second }
            .take(MAX_MATCHES)
            .map { it.first }
    }

    /** The first [shown] of [matches], as the step's text, before its redaction as it enters. */
    fun text(matches: List<MemoryEntry>, shown: Int): String =
        GuidanceText.under(GuidanceText.RECALL_HEADER, matches.take(shown).joinToString("\n") { "- " + it.decoded })
}
