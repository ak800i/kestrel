package dev.kestrel.app.listen

import android.app.Activity
import android.content.Intent
import dev.kestrel.voice.listen.PlayedSound
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** When Kestrel asks for the phone's own sound (design spec, section 8.11): never by surprise, and once for each reason. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MediaSoundTest {
    private inner class FakeConsent : OwnersConsent {
        override val given = MutableStateFlow(false)
        var takes = true
        var ends = 0

        override fun question() = Intent("question")

        override fun accept(result: Int, data: Intent) = takes.also { given.value = it }

        override fun end() {
            ends++
            given.value = false
        }

        override fun open(): PlayedSound = error("Not here")
    }

    private inner class FakeOffer : SoundOffer {
        var shown = 0
        var up = false

        override fun show() {
            shown++
            up = true
        }

        override fun clear() {
            up = false
        }
    }

    private val consent = FakeConsent()
    private val offer = FakeOffer()
    private val sound = MediaSound(consent, offer)
    private val filter = MutableStateFlow(true)
    private val on = MutableStateFlow(true)
    private val plays = MutableStateFlow(false)

    private fun TestScope.follow() {
        sound.follow(backgroundScope, combine(filter, plays) { filter, plays -> SoundNeed(filter, filter && plays) }, on)
        runCurrent()
    }

    private fun yes() = sound.answered(Activity.RESULT_OK, Intent())

    @Test
    fun withTheFilterOffNothingIsEverAsked() = runTest {
        filter.value = false
        follow()
        plays.value = true
        runCurrent()

        yes()
        runCurrent()
        assertEquals("an answer after the filter went off is ignored", false, consent.given.value)
        assertEquals(0, offer.shown)
        assertEquals("no consent is touched", 0, consent.ends)
    }

    @Test
    fun theFirstMediaOffersTheQuestionOnceAndTheNextSongDoesNot() = runTest {
        follow()
        assertEquals("nothing plays", 0, offer.shown)

        repeat(3) {
            plays.value = true
            runCurrent()
            plays.value = false
            runCurrent()
        }

        assertEquals(1, offer.shown)
    }

    @Test
    fun aYesTakesTheOfferAwayAndLastsOverManySongs() = runTest {
        follow()
        plays.value = true
        runCurrent()
        assertNotNull(sound.question())

        yes()
        runCurrent()
        assertEquals(false, offer.up)
        plays.value = false
        runCurrent()
        plays.value = true
        runCurrent()

        assertEquals(1, offer.shown)
        assertEquals("the consent goes on", 0, consent.ends)
    }

    @Test
    fun aNoAndAnEndOfTheCaptureAreSaidQuietlyWithOneTapToAllowItAgain() = runTest {
        follow()
        plays.value = true
        runCurrent()

        sound.answered(Activity.RESULT_CANCELED, null)
        assertEquals("after the no", 2, offer.shown)

        yes()
        runCurrent()
        plays.value = false
        runCurrent()
        consent.given.value = false
        runCurrent()
        assertEquals("after Android ended it, once", 3, offer.shown)
        assertEquals(true, offer.up)
    }

    @Test
    fun turningTheFilterOrKestrelOffGivesTheConsentBackAndAnswersComeTooLate() = runTest {
        for (switch in listOf(filter, on)) {
            consent.ends = 0
            follow()
            plays.value = true
            yes()
            runCurrent()

            switch.value = false
            runCurrent()
            assertEquals(1, consent.ends)
            assertEquals(false, offer.up)
            switch.value = true
            runCurrent()
        }
        on.value = false
        runCurrent()
        assertNull("no question while Kestrel is off", sound.question())
        yes()
        assertEquals(false, consent.given.value)
    }
}
