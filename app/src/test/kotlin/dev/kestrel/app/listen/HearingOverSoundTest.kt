package dev.kestrel.app.listen

import android.content.Intent
import dev.kestrel.voice.listen.MicrophoneWay
import dev.kestrel.voice.listen.PlayedSound
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The part that hears over the phone's sound, which Listening follows up with its options (design spec, section 8.11). */
@OptIn(ExperimentalCoroutinesApi::class)
class HearingOverSoundTest {
    private val playing = MutableStateFlow(true)
    private val options = MutableStateFlow(ListeningOptions())
    private val on = MutableStateFlow(true)
    private var touched = 0
    private var offers = 0

    private val consent = object : OwnersConsent {
        override val given = MutableStateFlow(false)

        override fun question() = Intent()

        override fun accept(result: Int, data: Intent) = true.also { touched++ }

        override fun end() {
            touched++
        }

        override fun open(): PlayedSound = error("Not here")
    }

    private val offer = object : SoundOffer {
        override fun show() {
            offers++
        }

        override fun clear() {
            touched++
        }
    }

    private fun TestScope.part() = HearingOverSound(backgroundScope, backgroundScope, playing, consent, offer, { _, _ -> })

    @Test
    fun aRecordingBeforeListeningIsThereIsTheUsualOneAndTheOptionsCountOnceTheyCome() = runTest {
        val part = part()
        part.overMedia.started()
        runCurrent()
        assertEquals(MicrophoneWay.USUAL, part.overMedia.wanted)

        options.value = ListeningOptions(callMicrophone = true)
        part.follow(options, on)
        runCurrent()

        assertEquals(MicrophoneWay.CALL, part.overMedia.wanted)
    }

    @Test
    fun withBothSwitchesOffNothingIsFollowedAskedOrTouched() = runTest {
        val part = part()
        part.follow(options, on)
        part.overMedia.started()
        runCurrent()
        on.value = false
        runCurrent()

        assertEquals("the phone's sound", 0, playing.subscriptionCount.value)
        assertEquals("the consent and the notification", 0 to 0, touched to offers)
    }

    @Test
    fun theComparisonCountsInPlaceOfTheSwitchesUntilItGivesThemBack() = runTest {
        options.value = ListeningOptions(callMicrophone = true)
        val part = part()
        part.follow(options, on)
        part.overMedia.started()
        runCurrent()

        part.tryOut(SoundCase.BOTH_OFF.choice)
        runCurrent()
        assertEquals(MicrophoneWay.USUAL, part.overMedia.wanted)
        part.tryOut(SoundCase.FILTER.choice)
        runCurrent()
        assertEquals(FilterNow.ASKS, part.overMedia.now.value.filter)
        assertEquals("the page asks, not a notification", 0, offers)

        part.tryOut(null)
        runCurrent()
        assertEquals(MicrophoneWay.CALL, part.overMedia.wanted)
        assertEquals(FilterNow.OFF, part.overMedia.now.value.filter)
    }
}
