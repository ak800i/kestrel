package dev.kestrel.app.orchestrator

/** What a transcript says to a standing "Ask Kestrel?" offer (design spec, section 22.7.2). */
internal enum class OfferAnswer {
    /** "Kestrel, yes" or "Kestrel, ask", which accepts it. */
    ACCEPT,

    /** An unnamed "yes", "ask", "do it" or "go ahead", which never accepts it: the offer stays and asks for the name. */
    NEEDS_NAME,

    /** "No", "dismiss", "cancel" or "stop", with or without the name. */
    DISMISS,
}

/**
 * Reads the answers to the "Ask Kestrel?" offer (design spec, section 22.7.2) on [AnswerWords], as [VoiceAnswers] reads
 * the conversation's. Only the name that starts the utterance accepts (section 8.3), which [Requests] decided already: a
 * [Request.Task] holds the words after it. A name elsewhere, as in "Yes, Kestrel.", is no name, and "Kestrel" alone is no
 * answer: it waits for a command, and the "yes" after it is that command. Anything else is no answer, and the offer ends
 * for it.
 */
internal object OfferAnswers {
    private val ACCEPT = setOf("yes", "ask")
    private val UNNAMED_YES = setOf("yes", "ask", "do it", "go ahead")
    private val DISMISS = setOf("no", "dismiss", "cancel", "stop")

    /** Every answer to an offer. */
    val FIXED: Set<String> = ACCEPT + UNNAMED_YES + DISMISS

    /**
     * The answer in the transcript [text], which Requests read as [request] after Kestrel heard the name or not
     * ([named]), or null for none.
     */
    fun read(text: String, named: Boolean, request: Request): OfferAnswer? {
        if (request is Request.Stop) return OfferAnswer.DISMISS
        val accepting = request is Request.Task
        val said = AnswerWords.phrase(if (request is Request.Task) request.text else text, named)
        return when {
            said in DISMISS -> OfferAnswer.DISMISS
            accepting && said in ACCEPT -> OfferAnswer.ACCEPT
            !accepting && said in UNNAMED_YES -> OfferAnswer.NEEDS_NAME
            else -> null
        }
    }
}
