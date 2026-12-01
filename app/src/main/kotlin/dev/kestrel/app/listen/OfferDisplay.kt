package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.Event
import dev.kestrel.app.orchestrator.Feedback
import dev.kestrel.app.orchestrator.InputFocus
import dev.kestrel.app.orchestrator.Offer
import dev.kestrel.app.orchestrator.OfferEffect
import dev.kestrel.app.orchestrator.OfferEvent
import dev.kestrel.app.orchestrator.OfferNote

/**
 * What the owner sees of an "Ask Kestrel?" offer (design spec, section 22.7.2), apart from the rules that decide it: its
 * card through [cards], its words on the bar with the seconds left to its deadline through [countdown], and its notes in
 * the activity log through [note], without words. The card and the words show only while what has the focus, which
 * [focus] reads, is known and is no private input (section 13.5). It reports to the rules through [send] that the card
 * shows ([OfferEvent.Shown]), or that the card or the words cannot show or stopped showing ([OfferEvent.Hidden]), which
 * ends the offer there, so that no offer stands unseen. Only the controller's thread calls it.
 */
internal class OfferDisplay(
    private val cards: OfferCards,
    private val countdown: BarCountdown,
    private val focus: () -> InputFocus?,
    private val note: (OfferNote) -> Unit,
    private val send: (Event) -> Unit,
) {
    // The offer whose words the bar counts down.
    private var counting: Int? = null

    /** Carries out [effect]; the Orchestrator runs the offer's timers itself. */
    fun perform(effect: OfferEffect) {
        when (effect) {
            is OfferEffect.ShowCard -> show(effect.offer)
            is OfferEffect.Hide -> hide(effect.offer)
            is OfferEffect.Note -> note(effect.note)
            is OfferEffect.TimeDeadline, OfferEffect.TimeAnswer, OfferEffect.TimePause -> Unit
        }
    }

    // Shows [offer]'s card, when it may show, and reports whether it shows.
    private fun show(offer: Offer) {
        if (mayShow()) {
            cards.show(offer.number, offer.phrase.text)
            send(OfferEvent.Shown(offer.number))
        } else {
            send(OfferEvent.Hidden(offer.number))
        }
    }

    /**
     * Counts the offer's seconds down on the bar from the time left that the rules computed from its deadline, so that
     * the bar never shows more time than the timer has; every text of the offer starts the countdown again. Once the words
     * may no longer show, the countdown takes them off the bar at once and reports it.
     */
    fun countDown(shown: Feedback.Offer) {
        val number = shown.offer.number
        counting = number
        countdown.start(
            BarOwner.Offer(number),
            from = null,
            shown.millisLeft,
            text = { OfferTexts.bar(shown.bar, shown.offer.phrase.text, it) },
            shows = ::mayShow,
            hidden = { send(OfferEvent.Hidden(number)) },
        )
    }

    // Offer number [offer]'s card goes, and its countdown stops and takes its words off the bar at once: an offer's words
    // never linger once it no longer stands (section 22.7.2).
    private fun hide(offer: Int) {
        cards.end(offer)
        if (counting != offer) return
        counting = null
        countdown.withdraw()
    }

    // An unknown focus fails closed, as it does for the rules' exclusions.
    private fun mayShow(): Boolean {
        val read = focus() ?: return false
        return read.privateInput == null
    }
}
