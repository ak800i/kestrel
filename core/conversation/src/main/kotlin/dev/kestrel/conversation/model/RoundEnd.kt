package dev.kestrel.conversation.model

import dev.kestrel.agent.TaskReport

/**
 * The end of a round of the goal of [command]: its [report]; [answer], Kestrel's final words for it, which the record and
 * the outcome keep; and [reply], what of them is still to say: null when nothing is, as after a suggestion's question,
 * which said the answer before it asked; and [suggestions], the ids of the suggestions that a verified round made (spec 22.8.1;
 * plan 8E), empty for a round that was stopped or held, which the turn's transcript takes after its answer. Every owner's
 * word in them is in its record's form (design 8.2 of sub-project 7).
 */
data class RoundEnd(val command: Int, val report: TaskReport, val answer: String?, val reply: String?, val suggestions: List<String> = emptyList()) {
    override fun toString(): String =
        "RoundEnd(command=$command, report=$report, answer=${answer?.length}, reply=${reply?.length}, suggestions=${suggestions.size})"
}
