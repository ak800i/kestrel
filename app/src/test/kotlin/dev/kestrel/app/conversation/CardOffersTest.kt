package dev.kestrel.app.conversation

import dev.kestrel.app.orchestrator.Event
import dev.kestrel.app.orchestrator.OfferEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The "Ask Kestrel?" offer's card through the card desk (design spec, sections 22.7.2 and 22.7.3). */
@OptIn(ExperimentalCoroutinesApi::class)
class CardOffersTest {
    private val sent = mutableListOf<Event>()

    private class FakeCards : OwnerCards {
        val asked = mutableListOf<OwnerCard>()
        val answer = CompletableDeferred<CardTap>()
        var withdrawn = 0

        override suspend fun ask(card: OwnerCard, onSpeak: () -> Unit, onReply: () -> Unit): CardTap {
            asked += card
            try {
                return answer.await()
            } catch (e: CancellationException) {
                withdrawn++
                throw e
            }
        }
    }

    @Test
    fun eachAnswerOfTheCardGoesToTheOrchestratorWithTheOffersNumber() = runTest {
        for ((choice, event) in listOf(
            CardChoice.Ask to OfferEvent.Answered(5, ask = true),
            CardChoice.Dismiss to OfferEvent.Answered(5, ask = false),
            CardChoice.Elsewhere to OfferEvent.Touched(5),
        )) {
            val cards = FakeCards()
            val offers = CardOffers(cards, backgroundScope, keys = { -9 }) { sent += it }

            offers.show(5, "Open the email from Ana")
            runCurrent()
            assertEquals(listOf(OwnerCard.offer(-9, "Open the email from Ana")), cards.asked)
            cards.answer.complete(CardTap(choice, 1))
            runCurrent()

            assertEquals(listOf(event), sent)
            sent.clear()
        }
    }

    @Test
    fun theEndOfItsOfferWithdrawsTheCardAndAnOlderOffersEndChangesNothing() = runTest {
        val cards = FakeCards()
        val offers = CardOffers(cards, backgroundScope, keys = { -9 }) { sent += it }
        offers.show(5, "Open the email from Ana")
        runCurrent()

        offers.end(4)
        runCurrent()
        assertEquals(0, cards.withdrawn)
        offers.end(5)
        runCurrent()

        assertEquals(1, cards.withdrawn)
        assertEquals(emptyList<Event>(), sent)
    }

    // One card shows at a time: a newer offer's card withdraws the older one's, whose end then withdraws nothing, and a
    // card that the owner answered is no longer shown.
    @Test
    fun aNewerOffersCardWithdrawsTheOlderOneAndAnAnsweredCardIsNoLongerShown() = runTest {
        val cards = FakeCards()
        val offers = CardOffers(cards, backgroundScope, keys = { -9 }) { sent += it }
        offers.show(5, "Open the email from Ana")
        runCurrent()

        offers.show(6, "Open the email from Ivo")
        runCurrent()
        assertEquals(listOf(OwnerCard.offer(-9, "Open the email from Ana"), OwnerCard.offer(-9, "Open the email from Ivo")), cards.asked)
        assertEquals(1, cards.withdrawn)
        offers.end(5)
        runCurrent()
        assertEquals(1, cards.withdrawn)
        assertEquals("CardOffers(shown=6)", offers.toString())

        cards.answer.complete(CardTap(CardChoice.Ask, 1))
        runCurrent()

        assertEquals(listOf(OfferEvent.Answered(6, ask = true)), sent)
        assertEquals("CardOffers(shown=null)", offers.toString())
    }
}
