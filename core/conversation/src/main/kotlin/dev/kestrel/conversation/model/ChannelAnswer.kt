package dev.kestrel.conversation.model

/**
 * The owner's answer to a question (design 5.3 of sub-project 7), as a channel's card or its reading of his words gave it.
 * Whether he gave it on Kestrel's own screen is not the answer's but its arrival's: a typed input's, whatever the answer's
 * kind (design 10.3). [Pick.number] is the number that he said or the choice that he tapped, from 1. toString prints no
 * words.
 */
sealed interface ChannelAnswer {
    data object Yes : ChannelAnswer

    data object No : ChannelAnswer

    data class Text(val text: String) : ChannelAnswer {
        override fun toString(): String = "Text(${text.length} chars)"
    }

    data class Pick(val number: Int) : ChannelAnswer

    /** Yes, and always for this app: the screenshot question's permanent approval, which only its card's button gives. */
    data object Always : ChannelAnswer

    data object Silence : ChannelAnswer

    /** A pause or a touch withdrew the question. */
    data object Interrupted : ChannelAnswer
}

/** What stands behind an answer when it arrives (spec 12.4): `AnswerGate` accepts it by this. */
enum class AnswerSource {
    /** Words that the microphone heard, which another app may have said. */
    SPOKEN,

    /** Words that the microphone heard after the question was spoken whole, with no other app's audio since its guard passed. */
    CLEARED,

    /** The owner's typed words. */
    TYPED,

    /** A button of the question's card. */
    CARD,
}
