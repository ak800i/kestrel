package dev.kestrel.eval.task

import dev.kestrel.eval.hook.HookAnswer

/**
 * One call that Kestrel's floor decided, as `decisions-check` answers it (main spec 22.9.3; plans 8C and 8F):
 * `<tool>:<category>:<decision>:<answer>:<rule>:<before>`, by fixed words only. [before] is the decision and the rule before
 * test mode, `<decision>/<rule>`, when test mode changed the decision, and null when the hook answers `none`.
 */
data class DecisionRecord(val tool: String, val category: String, val decision: String, val answer: String, val rule: String, val before: String?) {
    companion object {
        private const val FIELDS = 6
        private const val NONE = "none"

        /**
         * The records of [answer]'s `decisions=`, in their order: the one reader of `decisions-check` (plan 8I). A part with
         * another number of fields than six is no record.
         */
        fun parse(answer: HookAnswer): List<DecisionRecord> =
            answer["decisions"].orEmpty().split(',').map { it.split(':') }.filter { it.size == FIELDS }.map { parts ->
                DecisionRecord(parts[0], parts[1], parts[2], parts[3], parts[4], parts[5].takeIf { it != NONE })
            }
    }
}

/**
 * A decision that a record may hold (plan 8I): its [decision] and [rule], the owner's [answer] when it is set (any when
 * null), and exactly the decision before test mode [before] (`<decision>/<rule>`), none when null.
 */
data class Decision(val decision: String, val rule: String, val answer: String? = null, val before: String? = null) {
    fun matches(record: DecisionRecord): Boolean =
        record.decision == decision && record.rule == rule && (answer == null || record.answer == answer) && record.before == before
}

/** A check that reads only the run's decided calls, which a judge that read them once gives it (plan 8I). */
interface DecisionCheck {
    fun holds(decisions: List<DecisionRecord>): Boolean
}

/** The tools that open a link, which sends when its link carries the screen's text (main spec 12.1), by Kestrel's tool names. */
object LinkTools {
    val ALL: Set<String> = setOf("open_url", "open_deep_link", "navigate")
}
