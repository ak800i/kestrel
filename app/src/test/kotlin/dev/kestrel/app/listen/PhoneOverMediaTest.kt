package dev.kestrel.app.listen

import dev.kestrel.voice.listen.MicrophoneWay
import dev.kestrel.voice.listen.PlayedSound
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Which way the microphone hears the owner while the phone plays (design spec, section 8.11). */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneOverMediaTest {
    private val choice = MutableStateFlow(OverSoundChoice())
    private val playing = MutableStateFlow(false)
    private val reported = mutableListOf<Throwable>()

    /** The owner said yes. Its capture gives what [arrives] says: a frame of [sample], nothing, or an error below 0. */
    private inner class FakeConsent : SoundConsent {
        override val given = MutableStateFlow(true)
        var refusal: Exception? = null
        var sample: Short = 1
        var arrives = 0
        var open = 0

        override fun open(): PlayedSound {
            refusal?.let { throw it }
            open++
            return PlayedSound(
                read = { samples, offset, count ->
                    samples.fill(sample, offset, offset + count)
                    val given = if (arrives > 0) count else arrives
                    if (arrives > 0) arrives--
                    given
                },
                release = { open-- },
            )
        }
    }

    private val consent = FakeConsent()

    private fun TestScope.overMedia() =
        PhoneOverMedia(backgroundScope, choice, playing, consent, { _, error -> reported += error }, StandardTestDispatcher(testScheduler))

    private fun TestScope.whilePlaying(callMicrophone: Boolean = false, filterMedia: Boolean = false): PhoneOverMedia {
        choice.value = OverSoundChoice(callMicrophone = callMicrophone, filter = filterMedia)
        return overMedia().also {
            it.started()
            playing.value = true
            runCurrent()
        }
    }

    // As the microphone takes [count] frames of the sound, and the next look at it.
    private fun TestScope.hears(sound: PlayedSound, count: Int) {
        repeat(count) {
            consent.arrives++
            sound.frame()
        }
        advanceTimeBy(501)
    }

    @Test
    fun withBothSwitchesOffTheMicrophoneRecordsAsUsualWhateverPlays() = runTest {
        assertEquals("off by default", false to false, ListeningOptions().let { it.callMicrophone to it.filterMedia })
        val overMedia = whilePlaying()

        assertEquals(MicrophoneWay.USUAL, overMedia.wanted)
        assertNull(overMedia.played)
        assertEquals("no sound is taken", 0, consent.open)
        assertEquals("the phone's sound is not even followed", 0, playing.subscriptionCount.value)
        assertEquals(HearingNow(recording = true), overMedia.now.value)
    }

    @Test
    fun theComparisonFollowsThePhonesSoundAlsoWithBothOff() = runTest {
        choice.value = OverSoundChoice(compares = true)
        val overMedia = overMedia()
        overMedia.started()
        playing.value = true
        runCurrent()

        assertEquals(HearingNow(recording = true, plays = true), overMedia.now.value)
        assertEquals(MicrophoneWay.USUAL, overMedia.wanted)
    }

    @Test
    fun theCallMicrophoneIsWantedOnlyWhileThePhonePlaysAndAChangeOfTheSwitchCountsAtOnce() = runTest {
        choice.value = OverSoundChoice(callMicrophone = true)
        val overMedia = overMedia()
        overMedia.started()
        runCurrent()
        assertEquals("nothing plays", MicrophoneWay.USUAL, overMedia.wanted)

        playing.value = true
        runCurrent()
        assertEquals(MicrophoneWay.CALL, overMedia.wanted)

        choice.value = OverSoundChoice()
        assertEquals("the switch went off", MicrophoneWay.USUAL, overMedia.wanted)
    }

    @Test
    fun aRefusalIsReportedAndShownUntilTheMediaEnds() = runTest {
        val overMedia = whilePlaying(callMicrophone = true)
        val failure = IllegalStateException("The microphone could not be opened")

        overMedia.refused(MicrophoneWay.CALL, failure)

        assertEquals(true, overMedia.now.value.refused)
        assertEquals(listOf<Throwable>(failure), reported)
        playing.value = false
        runCurrent()
        assertEquals(false, overMedia.now.value.refused)
    }

    @Test
    fun theFilterTakesTheSoundOnlyWhileMediaPlays() = runTest {
        val overMedia = whilePlaying(filterMedia = true)
        assertNotNull(overMedia.played)
        assertEquals("no sound has arrived yet", FilterNow.STARTS, overMedia.now.value.filter)
        hears(checkNotNull(overMedia.played), 10)
        assertEquals(FilterNow.WORKS, overMedia.now.value.filter)
        assertEquals("the usual recording", MicrophoneWay.USUAL, overMedia.wanted)

        playing.value = false
        runCurrent()

        assertNull(overMedia.played)
        assertEquals("the capture ended", 0, consent.open)
        assertEquals(FilterNow.OFF, overMedia.now.value.filter)
    }

    @Test
    fun withoutTheOwnersYesTheFilterAsksAndTakesNothing() = runTest {
        consent.given.value = false
        val overMedia = whilePlaying(callMicrophone = true, filterMedia = true)
        assertEquals(FilterNow.ASKS, overMedia.now.value.filter)
        assertEquals("the other way helps meanwhile", MicrophoneWay.CALL, overMedia.wanted)
        assertEquals(0, consent.open)

        consent.given.value = true
        runCurrent()
        hears(checkNotNull(overMedia.played), 10)
        assertEquals(FilterNow.WORKS, overMedia.now.value.filter)
        assertEquals(MicrophoneWay.USUAL, overMedia.wanted)
    }

    @Test
    fun withBothOnTheCallMicrophoneHelpsWhereAnAppKeepsItsSoundToItself() = runTest {
        val overMedia = whilePlaying(callMicrophone = true, filterMedia = true)
        val sound = checkNotNull(overMedia.played)
        assertEquals("the call microphone helps until the first sound", MicrophoneWay.CALL, overMedia.wanted)
        hears(sound, 10)
        assertEquals(MicrophoneWay.USUAL, overMedia.wanted)

        consent.sample = 0
        hears(sound, 300)
        assertEquals(FilterNow.SILENT, overMedia.now.value.filter)
        assertEquals(MicrophoneWay.CALL, overMedia.wanted)

        consent.sample = 1
        hears(sound, 10)
        assertEquals(FilterNow.WORKS, overMedia.now.value.filter)
        assertEquals(MicrophoneWay.USUAL, overMedia.wanted)
    }

    @Test
    fun aFailureOfTheFilterIsReportedAndLeavesTheListeningAsItIs() = runTest {
        val refused = SecurityException("Not allowed")
        val missing = UnsatisfiedLinkError("libkestrel_echo.so")
        consent.refusal = refused
        val overMedia = whilePlaying(filterMedia = true)
        assertEquals("Android refuses the capture", FilterNow.FAILED, overMedia.now.value.filter)

        for (failure in listOf({ consent.arrives = -6 }, { overMedia.filterFailed(missing) })) {
            consent.refusal = null
            consent.arrives = 0
            playing.value = false
            runCurrent()
            playing.value = true
            runCurrent()
            hears(checkNotNull(overMedia.played), 10)
            assertEquals("the next media tries again", FilterNow.WORKS, overMedia.now.value.filter)
            failure()
            overMedia.played?.frame()
            advanceTimeBy(501)
            assertEquals(FilterNow.FAILED, overMedia.now.value.filter)
            assertNull(overMedia.played)
            assertEquals("the capture ended", 0, consent.open)
        }
        assertEquals(listOf(refused.javaClass, IllegalStateException::class.java, missing.javaClass), reported.map { it.javaClass })
    }

    @Test
    fun nothingIsFollowedOrTakenOnceTheRecordingStopped() = runTest {
        val overMedia = whilePlaying(filterMedia = true)
        assertEquals(1, playing.subscriptionCount.value)

        overMedia.stopped()
        runCurrent()

        assertEquals(0, playing.subscriptionCount.value)
        assertEquals(0, consent.open)
        assertEquals(HearingNow(), overMedia.now.value)
    }
}
