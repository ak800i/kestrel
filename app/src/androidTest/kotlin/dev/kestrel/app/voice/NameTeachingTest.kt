package dev.kestrel.app.voice

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.MainActivity
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.debug.ClipMicrophone
import dev.kestrel.app.listen.LearnedName
import dev.kestrel.app.listen.NameLessonState
import dev.kestrel.app.listen.NamePhase
import dev.kestrel.app.listen.NamePrompts
import dev.kestrel.app.listen.SessionPhase
import dev.kestrel.app.orchestrator.Event
import dev.kestrel.app.orchestrator.Mode
import dev.kestrel.app.orchestrator.Work
import dev.kestrel.voice.models.Engine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * A lesson of the page "Teach Kestrel your voice" with the real engines (design spec, section 8.3). Kestrel's own voice says
 * "Kess till" for the name, which Kestrel's defaults never hear in the keyword spotter, through a stand-in microphone. It logs
 * counts and times only, and puts back what the device had learned.
 */
class NameTeachingTest {
    private val graph = VoiceTests.graph
    private val teacher = graph.nameTeacher
    private val clip = ClipMicrophone()
    private lateinit var learned: LearnedName

    @Before
    fun setUp() {
        VoiceTests.assumeModels(Engine.VAD, Engine.KWS, Engine.ASR, Engine.TTS)
        VoiceTests.grantListeningPermissions()
        learned = runBlocking { graph.settings.get(SettingKeys.LEARNED_NAME) }
        runBlocking { graph.settings.set(SettingKeys.LEARNED_NAME, LearnedName()) }
        VoiceTests.useMicrophone(clip)
    }

    @After
    fun tearDown() {
        teacher.end()
        VoiceTests.stopListening()
        runBlocking { graph.settings.set(SettingKeys.LEARNED_NAME, learned) }
    }

    @Test
    fun aLessonTeachesKestrelAPronunciationThatItMissed() {
        // Synthesised first, so that the voice's model does not load beside the lesson's.
        val clips = NamePrompts.ALL.map { VoiceTests.speech(it.text.replace("Kestrel", MISSED)) }
        teacher.start(teach = true)
        await("the engines", 60_000) { it.phase == NamePhase.TEACHING }
        for ((index, audio) in clips.withIndex()) {
            clip.play(audio)
            await("answer ${index + 1}", 30_000) { it.answers.size > index }
        }
        val said = SystemClock.elapsedRealtime()
        val state = await("the result", 180_000) { it.phase == NamePhase.CHECKING }
        val result = checkNotNull(state.result)
        VoiceTests.log(
            "name lesson: listening ${result.before.listening} to ${result.after.listening}, paused ${result.before.paused} to " +
                "${result.after.paused} of ${result.after.tries}; learned in ${SystemClock.elapsedRealtime() - said} ms",
        )

        assertEquals(0, result.before.paused)
        assertTrue("$result", result.after.paused >= result.after.tries - 1)
        assertEquals(0, result.falseAlarms)

        clip.play(clips.first())
        assertEquals(true, await("the check", 30_000) { it.check != null }.check?.paused)
        teacher.end()

        // The voice session takes it: "Kess till" on its own makes Kestrel answer "Yes?" and wait for a task.
        ActivityScenario.launch(MainActivity::class.java).use { VoiceTests.startListening(clip) }
        clip.play(clips.first())
        assertTrue("Kestrel did not answer the learned name", VoiceTests.waitUntil(20_000) { graph.listening.state.value.work == Work.AWAITING_TASK })
        // The spotter has loaded with the learned spellings, which stand in no file of Kestrel's but the encrypted database.
        val spellings = runBlocking { graph.settings.get(SettingKeys.LEARNED_NAME) }.spellings
        assertTrue(spellings.isNotEmpty())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val holding = listOf(context.noBackupFilesDir, context.filesDir, context.cacheDir).flatMap { it.walk().filter(File::isFile) }
            .filter { file -> file.length() < SMALL && file.readText().let { text -> spellings.any { it in text } } }
        assertEquals("Files that hold the learned spellings", emptyList<String>(), holding.map { it.name })
    }

    // Section 8.3: the lesson borrows the microphone and the engines, and Kestrel's own session waits for its cleanup.
    @Test
    fun aLessonBorrowsTheMicrophoneOfAKestrelThatListens() {
        val listening = graph.listening
        ActivityScenario.launch(MainActivity::class.java).use {
            VoiceTests.startListening(clip)
            teacher.start(teach = true)
            await("the engines", 60_000) { it.phase == NamePhase.TEACHING }
            assertEquals(Mode.LISTENING, listening.state.value.mode)
            assertEquals(SessionPhase.CLOSED, listening.sessionPhase.value)
            assertTrue(clip.recording)
            assertEquals(Mode.LISTENING, runBlocking { graph.settings.get(SettingKeys.LISTENING) }.mode)

            // Leaving the page.
            teacher.end()
            assertTrue("Kestrel did not listen again", VoiceTests.waitUntil(60_000) { listening.sessionPhase.value == SessionPhase.READY && clip.recording })

            teacher.start(teach = false)
            await("the engines", 60_000) { it.phase == NamePhase.CHECKING }
            listening.send(Event.Toggle)
            assertTrue("The tile did not end the lesson", VoiceTests.waitUntil(20_000) { teacher.lesson.value.phase == NamePhase.OFF })
            assertTrue("Kestrel did not listen again", VoiceTests.waitUntil(60_000) { listening.sessionPhase.value == SessionPhase.READY && clip.recording })
            assertEquals(Mode.LISTENING, listening.state.value.mode)
        }
    }

    private fun await(what: String, millis: Long, condition: (NameLessonState) -> Boolean): NameLessonState {
        assertTrue("No $what: ${teacher.lesson.value}", VoiceTests.waitUntil(millis) { condition(teacher.lesson.value) })
        return teacher.lesson.value
    }

    private companion object {
        const val MISSED = "Kess till"

        // The database and the models are larger; the models hold every word piece.
        const val SMALL = 200_000L
    }
}
