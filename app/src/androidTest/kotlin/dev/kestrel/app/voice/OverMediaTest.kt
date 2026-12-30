package dev.kestrel.app.voice

import android.Manifest
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.MainActivity
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.listen.FilterNow
import dev.kestrel.app.listen.HearingNow
import dev.kestrel.app.listen.ListeningOptions
import dev.kestrel.app.listen.ListeningService
import dev.kestrel.app.listen.MediaSoundActivity
import dev.kestrel.app.listen.OverSoundChoice
import dev.kestrel.app.listen.PhoneOverMedia
import dev.kestrel.app.listen.SessionPhase
import dev.kestrel.app.listen.SoundConsent
import dev.kestrel.app.listen.SpeakerMedia
import dev.kestrel.app.orchestrator.Event
import dev.kestrel.devicetest.DeviceAutomation
import dev.kestrel.voice.listen.MicCapture
import dev.kestrel.voice.listen.MicrophoneWay
import dev.kestrel.voice.listen.PlayedSound
import dev.kestrel.voice.models.Engine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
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
    private val choice = MutableStateFlow(OverSoundChoice())
    private val errors = CopyOnWriteArrayList<Throwable>()
    private val noConsent = object : SoundConsent {
        override val given = MutableStateFlow(false)

        override fun open(): PlayedSound = error("No consent")
    }
    private val overMedia = PhoneOverMedia(scope, choice, SpeakerMedia.follow(context), noConsent, { _, error -> errors += error })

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
        choice.value = OverSoundChoice(callMicrophone = true)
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

    /**
     * The whole way of the filter, with Kestrel's own listening: the owner's yes, which the shell gives here in place of
     * Android's question, the service's type, the media's sound, and the end of all of it.
     */
    @Test
    fun theFilterGetsTheSoundWhileMediaPlaysAndGivesTheConsentBackWhenKestrelGoesOff() {
        VoiceTests.assumeModels(Engine.VAD, Engine.KWS, Engine.ASR, Engine.TTS)
        VoiceTests.grantListeningPermissions()
        val graph = VoiceTests.graph
        val listening = graph.listening
        val stored = runBlocking { graph.settings.get(SettingKeys.LISTENING_OPTIONS) }
        fun hearing(what: String, condition: (HearingNow) -> Boolean) =
            assertTrue("$what: ${graph.overSound.overMedia.now.value}", VoiceTests.waitUntil(10_000) { condition(graph.overSound.overMedia.now.value) })
        try {
            DeviceAutomation.shell("appops set dev.kestrel PROJECT_MEDIA allow")
            runBlocking { graph.settings.set(SettingKeys.LISTENING_OPTIONS, ListeningOptions(filterMedia = true)) }
            ActivityScenario.launch(MainActivity::class.java).use {
                listening.send(Event.Toggle)
                assertTrue("The voice session did not open", VoiceTests.waitUntil(60_000) { listening.sessionPhase.value == SessionPhase.READY })
                withMedia {
                    hearing("no consent yet") { it.filter == FilterNow.ASKS }
                    val before = media()
                    context.startActivity(MediaSoundActivity.intent(context))
                    hearing("the filter works") { it.filter == FilterNow.WORKS }
                    assertEquals("the media's volume, place and mode", before, media())
                    assertEquals("the usual recording", MicrophoneWay.USUAL, graph.overSound.overMedia.now.value.way)
                    val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    assertTrue("the service's type", checkNotNull(serviceTypes()) and type == type)
                    // It has had the time to notice zeros, which the emulator would give without the sound.
                    Thread.sleep(7_000)
                    assertEquals(FilterNow.WORKS, graph.overSound.overMedia.now.value.filter)
                }
                hearing("nothing plays") { it.filter == FilterNow.OFF }
                assertTrue("the consent lasts for the next song", graph.overSound.allowed.value)
                withMedia { hearing("the next song") { it.filter == FilterNow.WORKS } }
            }
        } finally {
            try {
                VoiceTests.stopListening()
            } finally {
                DeviceAutomation.shell("appops set dev.kestrel PROJECT_MEDIA default")
                runBlocking { graph.settings.set(SettingKeys.LISTENING_OPTIONS, stored) }
            }
        }
        assertTrue("the consent is given back", VoiceTests.waitUntil(5_000) { !graph.overSound.allowed.value })
        assertFalse(DeviceAutomation.shell("dumpsys media_projection").contains("dev.kestrel"))
    }

    private fun serviceTypes(): Int? {
        var types: Int? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { types = ListeningService.running()?.foregroundServiceType }
        return types
    }

    /** With both switches off nothing differs from the recording without this part (design spec, section 8.1). */
    @Test
    fun withTheSwitchesOffTheRecordingIsTheUsualOneAndNothingElseRuns() {
        // The library of an earlier test's filter would still be mapped, so this counts only when the class runs this first.
        val library = "libkestrel_echo.so"
        val mapped = File("/proc/self/maps").readText().contains(library)
        ActivityScenario.launch(MainActivity::class.java).use {
            fun recorded(capture: MicCapture): List<Any> {
                val frames = AtomicInteger()
                capture.start(onFrame = { frames.incrementAndGet() }, onError = { errors += it })
                try {
                    return withMedia {
                        assertTrue(VoiceTests.waitUntil(5_000) { frames.get() > 50 })
                        val mine = recordings(MediaRecorder.AudioSource.VOICE_RECOGNITION).single()
                        val threads = Thread.getAllStackTraces().keys.map { it.name }.filter { "Kestrel microphone" in it }
                        assertFalse(capture.privacySensitive)
                        assertFalse("the phone's sound is not followed", overMedia.now.value.plays)
                        listOf(mine.clientAudioSource, mine.clientFormat.toString(), mine.clientEffects.map { it.type }, capture.echoCancelling, threads)
                    }
                } finally {
                    capture.stop()
                }
            }
            val before = recorded(MicCapture(context))
            assertEquals("the same recording, effects and threads", before, recorded(MicCapture(context, overMedia = overMedia)))
        }
        assertEquals("the filter's library is loaded", mapped, File("/proc/self/maps").readText().contains(library))
        assertEquals(emptyList<Throwable>(), errors)
    }
}
