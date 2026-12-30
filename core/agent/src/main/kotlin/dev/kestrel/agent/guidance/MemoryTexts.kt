package dev.kestrel.agent.guidance

import dev.kestrel.agent.observe.ScreenText

/**
 * The words of the memory's questions and results (spec 22.5.5 and 22.8.1; plan 8E), the one place that builds them for
 * the `memory` tool, Kestrel's own "remember" and "forget", and the suggestions' card and spoken question. The voice
 * channel adds its own "Say yes or no." to a yes-or-no question, as for every question of Kestrel's.
 */
object MemoryTexts {
    /**
     * The owner's question for a checked change, by what it does: "Remember this: '…'?", "Change '…' to '…'?" or
     * "Forget '…'?". It is never shortened (D44; review): the owner's yes authorizes exactly this text, the whole new entry
     * (at most 1,000 characters, which the writer checks in its written form) and the whole entry that it replaces or removes.
     */
    fun question(ready: MemoryCheck.Ready): String = when (val effect = ready.effect) {
        MemoryEffect.Add -> remember(ready.shown)
        is MemoryEffect.Replace -> "Change '${effect.previous}' to '${ready.shown}'?"
        is MemoryEffect.Remove -> "Forget '${ready.shown}'?"
    }

    /**
     * A suggestion's question and card line (spec 22.8.1), by its kind: the whole line that Accept writes
     * ([SuggestionRef.line]), never shortened, so that the owner's yes authorizes exactly the text that is written (plan
     * 8E's final fix round, the rule of [question]); a memory entry's is the memory question, "Remember this: '…'?" (plan
     * 8H, "Changes to the design" 13); a skill offer's is its fixed question (plan 8H, decision 15). Asked as
     * [dev.kestrel.agent.port.AnswerKind.MEMORY_FINAL], literally, but a skill offer's, which writes nothing.
     */
    fun suggestion(ref: SuggestionRef): String = when (ref) {
        is SuggestionRef.Route -> "Should I add this line under \"Routes\" in ${ref.appLabel}'s instructions? ${ref.line}"
        is SuggestionRef.Memory -> remember(ref.line)
        is SuggestionRef.SkillOffer -> ref.line
    }

    // The question of a new entry, whose [shown] form is the written line.
    private fun remember(shown: String) = "Remember this: '$shown'?"

    /** The `memory` tool's result for the owner's no. */
    const val DECLINED = "Not changed: the owner said no."

    /** The `memory` tool's result for a write that the file's change since the check refused. */
    const val CHANGED = "Not changed: the memory changed meanwhile; check it again."

    /** The `memory` tool's result for a store that failed to check or to write the change. */
    const val FAILED = "Not changed: Kestrel could not write the owner's memory."

    /** The `memory` tool's result after the owner's yes. */
    fun written(write: MemoryWrite.Done): String = "Changed with the owner's yes: ${write.path}."

    /**
     * What the change [ready] did to the memory, entry by entry, which the model and the completion audit read below
     * [written]: the owner may have edited the entry in his answer.
     */
    fun entries(ready: MemoryCheck.Ready): String = when (val effect = ready.effect) {
        MemoryEffect.Add -> "Added: ${ScreenText.quoteWhole(ready.shown)}"
        is MemoryEffect.Replace -> "Changed: ${ScreenText.quoteWhole(effect.previous)} to ${ScreenText.quoteWhole(ready.shown)}"
        is MemoryEffect.Remove -> "Removed: ${ScreenText.quoteWhole(ready.shown)}"
    }

    /** The report's line for the change [ready] (spec 14.5), without a word of the entry. */
    fun did(ready: MemoryCheck.Ready): String = when (ready.effect) {
        MemoryEffect.Add -> "saved a note to your memory"
        is MemoryEffect.Replace -> "changed an entry of your memory"
        is MemoryEffect.Remove -> "removed an entry from your memory"
    }

    /** The `memory` tool's result for a refusal of Kestrel's code. */
    fun refused(reason: MemoryRefusal): String = "Not changed: ${reason.reason}."
}
