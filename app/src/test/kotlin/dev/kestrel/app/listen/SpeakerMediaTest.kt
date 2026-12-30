package dev.kestrel.app.listen

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import dev.kestrel.app.listen.SpeakerMedia.Reading
import dev.kestrel.app.listen.SpeakerMedia.playing
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** When the phone's own loudspeaker plays what Kestrel has to hear over (design spec, section 8.11). */
@OptIn(ExperimentalCoroutinesApi::class)
class SpeakerMediaTest {
    private val media = listOf(AudioAttributes.USAGE_MEDIA)
    private val speaker = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)

    @Test
    fun onlyMediaOnThePhonesOwnSpeakerOutsideACallCounts() {
        assertEquals(Reading(media = true, loudspeaker = true), SpeakerMedia.read(media, AudioManager.MODE_NORMAL, speaker))
        assertEquals("Kestrel's own voice", Reading(media = false, loudspeaker = true), SpeakerMedia.read(listOf(AudioAttributes.USAGE_ASSISTANT), AudioManager.MODE_NORMAL, speaker))
        for (mode in listOf(AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)) {
            assertEquals("mode $mode", false, SpeakerMedia.read(media, mode, speaker).loudspeaker)
        }
        for (output in listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_WIRED_HEADPHONES)) {
            assertEquals("output $output", false, SpeakerMedia.read(media, AudioManager.MODE_NORMAL, listOf(output)).loudspeaker)
        }
    }

    @Test
    fun thePauseBetweenTwoSongsCountsAsPlayingAndACallEndsItAtOnce() = runTest {
        val readings = MutableStateFlow(Reading(media = true, loudspeaker = true))
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { readings.playing().collect { seen += it } }
        runCurrent()

        readings.value = Reading(media = false, loudspeaker = true)
        advanceTimeBy(SpeakerMedia.LINGER_MILLIS - 1)
        readings.value = Reading(media = true, loudspeaker = true)
        runCurrent()
        assertEquals("the pause between two songs", listOf(true), seen)

        readings.value = Reading(media = true, loudspeaker = false)
        runCurrent()
        assertEquals("a call or earbuds", listOf(true, false), seen)

        readings.value = Reading(media = true, loudspeaker = true)
        runCurrent()
        readings.value = Reading(media = false, loudspeaker = true)
        advanceTimeBy(SpeakerMedia.LINGER_MILLIS + 1)
        assertEquals("the end of the music", listOf(true, false, true, false), seen)
    }
}
