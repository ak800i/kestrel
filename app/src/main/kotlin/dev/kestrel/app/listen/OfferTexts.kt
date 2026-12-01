package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.OfferBar

/**
 * The "Ask Kestrel?" offer's words (design spec, section 22.7.2), which its card and the feedback bar both show: the
 * phrase as the recogniser wrote it, so that the owner sees what the agent would get.
 */
internal object OfferTexts {
    /** The offer's question, which its card shows and its bar starts with. */
    fun question(phrase: String): String = "Ask Kestrel: \"$phrase\"?"

    /** The bar of an offer of [phrase] that says [bar], with the whole [seconds] left to its deadline. */
    fun bar(bar: OfferBar, phrase: String, seconds: Int): String = when (bar) {
        OfferBar.ASK -> "${question(phrase)} Tap Ask or say 'Kestrel, yes'. $seconds"
        OfferBar.NEEDS_NAME -> "Say 'Kestrel, yes' or tap Ask. $seconds"
        OfferBar.NAMED -> "Yes? Say 'yes' or tap Ask. $seconds"
        OfferBar.BUTTON_ONLY -> "Another app plays audio, so tap Ask. $seconds"
    }
}
