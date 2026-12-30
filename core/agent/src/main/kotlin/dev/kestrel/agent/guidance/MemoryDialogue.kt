package dev.kestrel.agent.guidance

import dev.kestrel.agent.port.Answer

/** How a memory question ended (spec 22.5.5). toString prints only the kind. */
sealed interface MemoryOutcome {
    /** The owner said yes to [ready], and [write] is what the store did. */
    data class Written(val ready: MemoryCheck.Ready, val write: MemoryWrite.Done) : MemoryOutcome

    /** The owner said no, gave no answer, or edited a removal. */
    data object Declined : MemoryOutcome

    /** The item changed between the question and the owner's yes. */
    data object Changed : MemoryOutcome

    data class Refused(val reason: MemoryRefusal) : MemoryOutcome

    /** The store failed to check the change or to write it, so nothing changed. */
    data object Failed : MemoryOutcome
}

/**
 * The one dialogue of a change of the owner's memory (spec 22.5.5; plan 8E), which the `memory` tool and Kestrel's own
 * "remember" and "forget" share: Kestrel's code checks the change ([check]), and a change that it refuses asks nothing;
 * otherwise [question] asks the owner in [MemoryTexts]' words, whole, which the caller must never shorten (D44: his yes
 * authorizes exactly that text); his yes applies exactly what the question showed ([apply], which the caller binds to its
 * author); his typed words (the text channel's "Edit…") are the entry as he wants it at the question's own target
 * ([MemoryCheck.Ready.edited]), which is checked and asked about again, at most [MAX_EDITS] times; anything else
 * declines. A question is `editable` while the owner may still edit, so that the last round offers no "Edit…" whose words
 * would only decline. [check] and [apply] reach the store, and the caller turns their failure into null, which ends the
 * dialogue as [MemoryOutcome.Failed]; [question] is the owner's channel, whose failure is the caller's, as for every
 * question.
 */
object MemoryDialogue {
    const val MAX_EDITS = 2

    suspend fun ask(
        first: MemoryChange,
        check: suspend (MemoryChange) -> MemoryCheck?,
        apply: suspend (MemoryCheck.Ready) -> MemoryWrite?,
        question: suspend (text: String, editable: Boolean) -> Answer,
    ): MemoryOutcome {
        var change = first
        for (round in 0..MAX_EDITS) {
            val ready = when (val checked = check(change)) {
                null -> return MemoryOutcome.Failed
                is MemoryCheck.Refused -> return MemoryOutcome.Refused(checked.reason)
                is MemoryCheck.Ready -> checked
            }
            val editable = round < MAX_EDITS
            when (val answer = question(MemoryTexts.question(ready), editable)) {
                Answer.Yes -> return when (val write = apply(ready)) {
                    null -> MemoryOutcome.Failed
                    is MemoryWrite.Done -> MemoryOutcome.Written(ready, write)
                    MemoryWrite.Changed -> MemoryOutcome.Changed
                    is MemoryWrite.Refused -> MemoryOutcome.Refused(write.reason)
                }
                // A removal has no entry to edit, so the owner's words decline it, as they do in a round without "Edit…".
                is Answer.Text -> change = ready.edited(answer.text)?.takeIf { editable } ?: return MemoryOutcome.Declined
                else -> return MemoryOutcome.Declined
            }
        }
        return MemoryOutcome.Declined
    }
}
