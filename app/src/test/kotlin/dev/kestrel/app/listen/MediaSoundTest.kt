package dev.kestrel.app.listen

import android.app.Activity
import android.content.Intent
import dev.kestrel.voice.listen.PlayedSound
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
    private val now = MutableStateFlow(HearingNow(recording = true))
    private val plays = HearingNow(recording = true, plays = true)

    private fun TestScope.follow() {
        sound.follow(backgroundScope, filter, on, now)
        runCurrent()
    }

    private fun yes() = sound.answered(Activity.RESULT_OK, Intent())

    @Test
    fun withTheFilterOffNothingIsEverAsked() = runTest {
        filter.value = false
        follow()
        now.value = plays
        runCurrent()

        assertEquals(0, offer.shown)
        assertEquals("no consent is touched", 0, consent.ends)
    }

    @Test
    fun theFirstMediaOffersTheQuestionOnceAndTheNextSongDoesNot() = runTest {
        follow()
        assertEquals("nothing plays", 0, offer.shown)

        repeat(3) {
            now.value = plays
            runCurrent()
            now.value = HearingNow(recording = true)
            runCurrent()
        }

        assertEquals(1, offer.shown)
    }

    @Test
    fun aYesTakesTheOfferAwayAndLastsOverManySongs() = runTest {
        follow()
        now.value = plays
        runCurrent()
        assertNotNull(sound.question())

        yes()
        runCurrent()
        assertEquals(false, offer.up)
        now.value = HearingNow(recording = true)
        runCurrent()
        now.value = plays
        runCurrent()

        assertEquals(1, offer.shown)
        assertEquals("the consent goes on", 0, consent.ends)
    }

    @Test
    fun aNoAndAnEndOfTheCaptureAreSaidQuietlyWithOneTapToAllowItAgain() = runTest {
        follow()
        now.value = plays
        runCurrent()

        sound.answered(Activity.RESULT_CANCELED, null)
        assertEquals("after the no", 2, offer.shown)

        yes()
        runCurrent()
        consent.given.value = false
        sound.lost()
        runCurrent()
        assertEquals("after Android ended it, once", 3, offer.shown)
        assertEquals(true, offer.up)
    }

    @Test
    fun turningTheFilterOrKestrelOffGivesTheConsentBackAndAnswersComeTooLate() = runTest {
        for (switch in listOf(filter, on)) {
            consent.ends = 0
            follow()
            now.value = plays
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
