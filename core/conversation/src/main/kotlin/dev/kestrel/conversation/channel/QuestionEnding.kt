package dev.kestrel.conversation.channel

/** How the owner can answer a question that Kestrel speaks. */
enum class AnswerWay {
    /** Kestrel listens for the answer. */
    VOICE,

    /** Only the card's buttons count: a confirmation's or the screenshot question's while another app's audio plays. */
    CARD,

    /** Nothing listens; the card has "Speak", which starts listening for the answer. */
    CARD_OR_SPEAK,
}

/**
 * How a spoken question of a kind ends (spec 12.4): it names only the ways of answering that work at that moment, so that
 * Kestrel never says "Say confirm" while nothing listens.
 */
object QuestionEnding {
    const val SAY_CONFIRM = "Say confirm or cancel."
    const val SAY_YES = "Say yes or no."
    const val TAP_CONFIRM = "Tap Confirm or Cancel."
    const val TAP_CONFIRM_OR_SPEAK = "Tap Confirm or Cancel, or tap Speak to answer aloud."
    const val TAP_YES = "Tap Yes or No."
    const val TAP_SPEAK = "Tap Speak to answer aloud."

    fun of(kind: QuestionKind, way: AnswerWay): String? = when (way) {
        AnswerWay.VOICE -> when (kind) {
            QuestionKind.CONFIRM -> SAY_CONFIRM
            QuestionKind.DELETE_HISTORY -> SAY_YES
            else -> null
        }
        AnswerWay.CARD -> if (kind == QuestionKind.CONFIRM) TAP_CONFIRM else TAP_YES
        AnswerWay.CARD_OR_SPEAK -> if (kind == QuestionKind.CONFIRM) TAP_CONFIRM_OR_SPEAK else TAP_SPEAK
    }

    /** [spoken], the question's words, with the ending that fits [way]. */
    fun ended(spoken: String, kind: QuestionKind, way: AnswerWay): String = listOfNotNull(spoken, of(kind, way)).joinToString(" ")
}
