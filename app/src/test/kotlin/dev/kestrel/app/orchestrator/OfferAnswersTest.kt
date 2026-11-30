package dev.kestrel.app.orchestrator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The answers to the "Ask Kestrel?" offer (design spec, section 22.7.2), with the name as section 8.3 reads it. */
class OfferAnswersTest {
    private fun read(text: String) = OfferAnswers.read(text, named = false, checkNotNull(Requests.read(text, spotted = false)))

    @Test
    fun theNameAcceptsAndAnUnnamedYesOnlyAsksForIt() {
        for (said in listOf("Kestrel, yes.", "Kestrel, ask.", "Kestrel, yes please", "Kestral, ask")) {
            assertEquals(said, OfferAnswer.ACCEPT, read(said))
        }
        // A name that does not start the utterance is no name (section 8.3): "Yes, Kestrel." is an unnamed yes.
        for (said in listOf("Yes.", "Ask.", "Yes please.", "Do it.", "Go ahead.", "OK, yes", "Yes, Kestrel.")) {
            assertEquals(said, OfferAnswer.NEEDS_NAME, read(said))
        }
    }

    @Test
    fun noDismissCancelAndStopEndItWithOrWithoutTheNameAndOtherWordsAreNoAnswer() {
        for (said in listOf("No.", "No thanks.", "No, thank you.", "Dismiss.", "Cancel.", "Stop.", "Kestrel, no.", "Kestrel, stop.")) {
            assertEquals(said, OfferAnswer.DISMISS, read(said))
        }
        for (said in listOf("Kestrel, go ahead.", "Kestrel.", "Open the weather.", "Kestrel, open the weather.")) {
            assertNull(said, read(said))
        }
    }
}
