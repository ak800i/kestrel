package dev.kestrel.eval.run

import dev.kestrel.eval.hook.HookAnswer

/**
 * What a run's working memory did (plan 9A, Task 7; decision 2's measure), as Kestrel's agent-task answers it right after
 * the run's switches: the requests that a compaction changed, the facts that it shrank or left out, how many of those the
 * run read again by the same data tool with the same arguments, and the steps that brought a shrunk screen's content
 * again. Counts only, never a text.
 */
data class MemoryCounts(val compactions: Int, val factsShrunk: Int, val factsReread: Int, val reopenedShrunk: Int) {
    private val values: List<Int> get() = listOf(compactions, factsShrunk, factsReread, reopenedShrunk)

    /** The counts as `name=value` pairs, in agent-task's order. */
    fun wire(): String = FIELDS.zip(values).joinToString(" ") { (name, value) -> "$name=$value" }

    /** The counts of this run and [other] together: a run of several commands, each with its own working memory. */
    operator fun plus(other: MemoryCounts): MemoryCounts =
        MemoryCounts(compactions + other.compactions, factsShrunk + other.factsShrunk, factsReread + other.factsReread, reopenedShrunk + other.reopenedShrunk)

    companion object {
        /** The counts' names in agent-task's answer and in a run's line, in their order. */
        val FIELDS = listOf("compactions", "factsShrunk", "factsReread", "reopenedShrunk")

        /** The counts that [answer] holds, or null when it lacks one of them or one is not a count, as an older build's answer. */
        fun of(answer: HookAnswer?): MemoryCounts? {
            val (compactions, shrunk, reread, reopened) = FIELDS.map { name -> answer?.get(name)?.toIntOrNull()?.takeIf { it >= 0 } ?: return null }
            return MemoryCounts(compactions, shrunk, reread, reopened)
        }
    }
}
