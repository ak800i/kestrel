package dev.kestrel.conversation.transcript

/** The transcript's sentences of its bounds and of the redaction (spec 22.2.2 and 22.2.3), which plan 8B's rows show. */
object TranscriptTexts {
    /** An event whose details the bound of its conversation removed; never "expired". */
    const val REMOVED = "The details of this step were removed to keep this conversation under 32 MB."

    /** A response in which Kestrel hid values ([dev.kestrel.agent.transcript.TurnEvent.ResponseReceived.hidden]). */
    const val HIDDEN = "Kestrel hid values like codes in what the model wrote."

    /** An event whose own bound left out [characters] of its details. */
    fun cut(characters: Int): String = "Kestrel left out $characters characters of this step to keep it under 256 KB."

    /** An event that was too large to keep even after its texts were cut ([EventDetails.TooLarge]); its summary stays. */
    const val TOO_LARGE = "The details of this step were too large to keep."
}
