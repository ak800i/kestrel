package dev.kestrel.agent.guidance

import dev.kestrel.agent.port.Answer

/** How a memory question ended (spec 22.5.5). toString prints only the kind. */
sealed interface MemoryOutcome {
    data class Written(val write: MemoryWrite.Done) : MemoryOutcome

    /** The owner said no, gave no answer, or edited a removal. */
    data object Declined : MemoryOutcome

    /** The item changed between the question and the owner's yes. */
    data object Changed : MemoryOutcome

    data class Refused(val reason: MemoryRefusal) : MemoryOutcome
}

/**
 * The one dialogue of a change of the owner's memory (spec 22.5.5; plan 8E), which the `memory` tool and Kestrel's own
 * "remember" and "forget" share: Kestrel's code checks the change, and a change that it refuses asks nothing; otherwise
 * [question] asks the owner in [MemoryTexts]' words, whole, which the caller must never shorten (D44: his yes authorizes
 * exactly that text); his yes applies exactly what the question showed, as [author]'s revision; his typed words (the text
 * channel's "Edit…") are the entry as he wants it at the question's own target ([MemoryCheck.Ready.edited]), which is
 * checked and asked about again, at most [MAX_EDITS] times; anything else declines. The ports' failures are the caller's.
 */
object MemoryDialogue {
    const val MAX_EDITS = 2

    suspend fun ask(writes: MemoryWrites, first: MemoryChange, author: MemoryAuthor, question: suspend (String) -> Answer): MemoryOutcome {
        var change = first
        repeat(MAX_EDITS + 1) {
            val ready = when (val check = writes.check(change)) {
                is MemoryCheck.Refused -> return MemoryOutcome.Refused(check.reason)
                is MemoryCheck.Ready -> check
            }
            when (val answer = question(MemoryTexts.question(ready))) {
                Answer.Yes -> return when (val write = writes.apply(ready, author)) {
                    is MemoryWrite.Done -> MemoryOutcome.Written(write)
                    MemoryWrite.Changed -> MemoryOutcome.Changed
                    is MemoryWrite.Refused -> MemoryOutcome.Refused(write.reason)
                }
                // A removal has no entry to edit, so the owner's words decline it.
                is Answer.Text -> change = ready.edited(answer.text) ?: return MemoryOutcome.Declined
                else -> return MemoryOutcome.Declined
            }
        }
        return MemoryOutcome.Declined
    }
}
