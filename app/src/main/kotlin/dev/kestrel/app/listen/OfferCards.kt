package dev.kestrel.app.listen

/**
 * The "Ask Kestrel?" offer's card (design spec, section 22.7.2), which Listening shows for the Orchestrator's
 * `OfferEffect.ShowCard` and ends for its `OfferEffect.Hide`. Its answers, Ask, Dismiss and a touch outside it, come back to the
 * Orchestrator as events that name the offer. Listening calls it on its controller's thread, so it must return quickly.
 */
internal interface OfferCards {
    /** Shows offer number [offer]'s card with [phrase] until it is answered or [end]ed. */
    fun show(offer: Int, phrase: String)

    /** Ends offer number [offer]'s card, if it still shows. */
    fun end(offer: Int)

    companion object {
        /** No card, for a Listening without a screen session's cards, as in the JVM tests. */
        val NONE: OfferCards = object : OfferCards {
            override fun show(offer: Int, phrase: String) = Unit

            override fun end(offer: Int) = Unit
        }
    }
}
