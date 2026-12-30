package dev.kestrel.app.listen

import dev.kestrel.voice.listen.MicrophoneWay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which way the microphone records while the phone plays (design spec, section 8.11). */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneOverMediaTest {
    private val options = MutableStateFlow(ListeningOptions())
    private val playing = MutableStateFlow(false)
    private val reported = mutableListOf<Throwable>()

    private fun TestScope.overMedia() = PhoneOverMedia(backgroundScope, options, playing, { _, error -> reported += error })

    @Test
    fun withTheSwitchOffTheMicrophoneRecordsAsUsualWhateverPlays() = runTest {
        assertEquals("off by default", false, ListeningOptions().callMicrophone)
        val overMedia = overMedia()
        overMedia.started()
        playing.value = true
        runCurrent()

        assertEquals(MicrophoneWay.USUAL, overMedia.wanted)
        assertEquals(HearingNow(recording = true, plays = true), overMedia.now.value)
    }

    @Test
    fun theCallMicrophoneIsWantedOnlyWhileThePhonePlaysAndAChangeOfTheSwitchCountsAtOnce() = runTest {
        options.value = ListeningOptions(callMicrophone = true)
        val overMedia = overMedia()
        overMedia.started()
        runCurrent()
        assertEquals("nothing plays", MicrophoneWay.USUAL, overMedia.wanted)

        playing.value = true
        runCurrent()
        assertEquals(MicrophoneWay.CALL, overMedia.wanted)

        options.value = ListeningOptions()
        assertEquals("the switch went off", MicrophoneWay.USUAL, overMedia.wanted)
    }

    @Test
    fun aRefusalIsReportedAndShownUntilTheMediaEnds() = runTest {
        options.value = ListeningOptions(callMicrophone = true)
        val overMedia = overMedia()
        overMedia.started()
        playing.value = true
        runCurrent()
        val failure = IllegalStateException("The microphone could not be opened")

        overMedia.refused(MicrophoneWay.CALL, failure)

        assertEquals(true, overMedia.now.value.refused)
        assertEquals(listOf<Throwable>(failure), reported)
        playing.value = false
        runCurrent()
        assertEquals(false, overMedia.now.value.refused)
    }

    @Test
    fun nothingIsFollowedOnceTheRecordingStopped() = runTest {
        val overMedia = overMedia()
        overMedia.started()
        runCurrent()
        assertEquals(1, playing.subscriptionCount.value)

        overMedia.stopped()
        runCurrent()

        assertEquals(0, playing.subscriptionCount.value)
        assertEquals(HearingNow(), overMedia.now.value)
    }
}
