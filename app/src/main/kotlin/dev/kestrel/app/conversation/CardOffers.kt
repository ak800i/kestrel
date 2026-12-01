package dev.kestrel.app.conversation

import dev.kestrel.app.listen.OfferCards
import dev.kestrel.app.orchestrator.Event
import dev.kestrel.app.orchestrator.OfferEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The "Ask Kestrel?" offer's card (design spec, sections 22.7.2 and 22.7.3) through the card desk, on the path of every
 * other card ([cards]): Ask, Dismiss, and a touch anywhere else, which ends it. Each answer goes to the Orchestrator
 * through [send] as an event that names its offer, so that an answer to an offer that has ended changes nothing. [keys]
 * gives each card a key of Kestrel's own cards. One card shows at a time: a newer offer's withdraws an older one's. The
 * card that shows is the one whose answer is awaited: once answered or withdrawn, it is no longer shown.
 */
internal class CardOffers(
    private val cards: OwnerCards,
    private val scope: CoroutineScope,
    private val keys: () -> Int = OwnCardKeys::next,
    private val send: (Event) -> Unit,
) : OfferCards {
    private class Shown(val offer: Int, val job: Job)

    private val lock = Any()
    private var shown: Shown? = null

    override fun show(offer: Int, phrase: String) {
        val card = OwnerCard.offer(keys(), phrase)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val tap = cards.ask(card)
            send(
                when (tap.choice) {
                    CardChoice.Ask -> OfferEvent.Answered(offer, ask = true)
                    CardChoice.Elsewhere -> OfferEvent.Touched(offer)
                    else -> OfferEvent.Answered(offer, ask = false)
                },
            )
        }
        job.invokeOnCompletion { synchronized(lock) { if (shown?.job === job) shown = null } }
        val older = synchronized(lock) { shown.also { shown = Shown(offer, job) } }
        older?.job?.cancel()
        job.start()
    }

    override fun end(offer: Int) {
        val ending = synchronized(lock) { shown?.takeIf { it.offer == offer }?.also { shown = null } }
        ending?.job?.cancel()
    }

    override fun toString(): String = "CardOffers(shown=${synchronized(lock) { shown?.offer }})"
}
