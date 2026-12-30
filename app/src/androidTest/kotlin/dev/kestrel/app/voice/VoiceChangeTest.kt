package dev.kestrel.app.voice

import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.MainActivity
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.debug.ClipMicrophone
import dev.kestrel.app.listen.KokoroSpeed
import dev.kestrel.app.listen.SessionPhase
import dev.kestrel.app.listen.VoiceOptionsSetting
import dev.kestrel.app.orchestrator.Mode
import dev.kestrel.app.settings.StoredSettingsData
import dev.kestrel.voice.VoiceChoice
import dev.kestrel.voice.models.Engine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A new voice on the page "Voice and speech" while Kestrel listens (design spec, section 8.4): the session loads it by itself. */
class VoiceChangeTest {
    private val graph = VoiceTests.graph
    private val clip = ClipMicrophone()
    private lateinit var voice: VoiceOptionsSetting
    private lateinit var speed: KokoroSpeed

    @Before
    fun setUp() {
        VoiceTests.assumeModels(Engine.VAD, Engine.KWS, Engine.ASR, Engine.TTS, optional = setOf("tts-kokoro"))
        VoiceTests.grantListeningPermissions()
        runBlocking {
            voice = graph.settings.get(SettingKeys.VOICE)
            speed = graph.settings.get(SettingKeys.KOKORO_SPEED)
            graph.settings.set(SettingKeys.VOICE, VoiceOptionsSetting(VoiceChoice.PIPER))
            graph.settings.set(SettingKeys.KOKORO_SPEED, KokoroSpeed())
        }
        VoiceTests.useMicrophone(clip)
    }

    @After
    fun tearDown() {
        VoiceTests.stopListening()
        runBlocking {
            graph.settings.set(SettingKeys.VOICE, voice)
            graph.settings.set(SettingKeys.KOKORO_SPEED, speed)
        }
    }

    @Test
    fun aNewVoiceLoadsWithoutTurningKestrelOff() {
        val data = StoredSettingsData(graph, InstrumentationRegistry.getInstrumentation().targetContext)
        ActivityScenario.launch(MainActivity::class.java).use {
            VoiceTests.startListening(clip)

            runBlocking { data.setVoiceOptions(VoiceOptionsSetting(VoiceChoice.KOKORO)) }

            // A session measures Kokoro's speed when it loads it for the first time, whether the device is fast enough or not.
            fun measured() = runBlocking { graph.settings.get(SettingKeys.KOKORO_SPEED) }.factor > 0f
            assertTrue("The session did not load Kokoro", VoiceTests.waitUntil(180_000) { measured() })
            assertTrue("Kestrel did not listen again", VoiceTests.waitUntil(60_000) { graph.listening.sessionPhase.value == SessionPhase.READY && clip.recording })
            assertEquals(Mode.LISTENING, graph.listening.state.value.mode)
            assertFalse(graph.voiceRenewal.pending.value)
        }
    }
}
