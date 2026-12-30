package dev.kestrel.app.voice

import android.Manifest
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.MainActivity
import dev.kestrel.app.listen.HearingNow
import dev.kestrel.app.listen.ListeningOptions
import dev.kestrel.app.listen.PhoneOverMedia
import dev.kestrel.app.listen.SpeakerMedia
import dev.kestrel.devicetest.DeviceAutomation
import dev.kestrel.voice.listen.MicCapture
import dev.kestrel.voice.listen.MicrophoneWay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

/**
 * Hearing the owner while the phone's loudspeaker plays (design spec, section 8.11), on an emulator, whose microphone hears
 * nothing of its loudspeaker: what Android does with the recordings and with the media, not how well Kestrel hears.
 */
class OverMediaTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val audio = context.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val options = MutableStateFlow(ListeningOptions())
    private val errors = CopyOnWriteArrayList<Throwable>()
    private val overMedia = PhoneOverMedia(scope, options, SpeakerMedia.follow(context), { _, error -> errors += error })

    @Before
    fun onAnEmulatorWithTheMicrophone() {
        VoiceTests.assumeEmulator()
        DeviceAutomation.automation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
    }

    @After
    fun end() = scope.cancel()

    /** A quiet tone as an app's media, a second that repeats. */
    private fun <T> withMedia(use: () -> T): T {
        val rate = 48_000
        val tone = ShortArray(rate) { (sin(2 * PI * 440 * it / rate) * 3_000).toInt().toShort() }
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(tone.size * 2)
            .build()
        try {
            track.write(tone, 0, tone.size)
            track.setLoopPoints(0, tone.size, -1)
            track.play()
            return use()
        } finally {
            track.release()
        }
    }

    private fun recordings(source: Int) = audio.activeRecordingConfigurations.filter { it.clientAudioSource == source }

    private fun waitFor(what: String, condition: () -> Boolean) = assertTrue("$what: ${overMedia.now.value}", VoiceTests.waitUntil(8_000, condition))

    // What the owner would notice of his music: its volume, its place and the phone's audio mode.
    private fun media(): List<Any> {
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        return listOf(audio.mode, audio.getStreamVolume(AudioManager.STREAM_MUSIC), audio.getAudioDevicesForAttributes(attributes).map { it.type }, audio.communicationDevice?.type ?: 0)
    }

    @Test
    fun theCallMicrophoneTakesOverWhileMediaPlaysWithoutAGapAndLeavesTheMediaAlone() {
        options.value = ListeningOptions(callMicrophone = true)
        val frames = AtomicInteger()
        ActivityScenario.launch(MainActivity::class.java).use {
            val capture = MicCapture(context, overMedia = overMedia)
            val before = media()
            capture.start(onFrame = { frames.incrementAndGet() }, onError = { errors += it })
            val started = SystemClock.elapsedRealtime()
            try {
                waitFor("the usual recording") { frames.get() > 10 }
                assertEquals("nothing plays yet", MicrophoneWay.USUAL, overMedia.now.value.way)
                withMedia {
                    waitFor("the call microphone") { overMedia.now.value.way == MicrophoneWay.CALL }
                    assertEquals("Android's recordings", 1, recordings(MediaRecorder.AudioSource.VOICE_COMMUNICATION).size)
                    assertFalse("other listeners keep their sound", capture.privacySensitive)
                    assertFalse(capture.silenced.value)
                    assertEquals("the media's volume, place and mode", before, media())
                }
                waitFor("the usual recording again") { overMedia.now.value == HearingNow(recording = true) }
                val seconds = (SystemClock.elapsedRealtime() - started) / 1_000f
                VoiceTests.log("Two changes of the microphone: ${frames.get()} frames in $seconds s")
                assertEquals("no frame is lost", seconds * 50, frames.get().toFloat(), 15f)
            } finally {
                capture.stop()
            }
        }
        assertEquals(emptyList<Throwable>(), errors)
        waitFor("no recording stays") { recordings(MediaRecorder.AudioSource.VOICE_COMMUNICATION).isEmpty() }
    }

    @Test
    fun withTheSwitchOffTheUsualRecordingGoesOnWhileMediaPlays() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val capture = MicCapture(context, overMedia = overMedia)
            capture.start(onFrame = {}, onError = { errors += it })
            try {
                withMedia {
                    waitFor("the media is seen") { overMedia.now.value.plays }
                    Thread.sleep(1_000)
                    assertEquals(MicrophoneWay.USUAL, overMedia.now.value.way)
                    assertEquals(emptyList<Any>(), recordings(MediaRecorder.AudioSource.VOICE_COMMUNICATION))
                }
            } finally {
                capture.stop()
            }
        }
        assertEquals(emptyList<Throwable>(), errors)
    }
}
