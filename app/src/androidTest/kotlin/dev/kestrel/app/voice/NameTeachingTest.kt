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
import dev.kestrel.app.listen.OwnName
import dev.kestrel.app.listen.SessionPhase
import dev.kestrel.app.orchestrator.Event
import dev.kestrel.app.orchestrator.Mode
import dev.kestrel.app.orchestrator.Work
import dev.kestrel.voice.models.Engine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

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
    private lateinit var own: OwnName

    @Before
    fun setUp() {
        VoiceTests.assumeModels(Engine.VAD, Engine.KWS, Engine.ASR, Engine.TTS)
        VoiceTests.grantListeningPermissions()
        learned = runBlocking { graph.settings.get(SettingKeys.LEARNED_NAME) }
        own = runBlocking { graph.settings.get(SettingKeys.OWN_NAME) }
        runBlocking {
            graph.settings.set(SettingKeys.LEARNED_NAME, LearnedName())
            graph.settings.set(SettingKeys.OWN_NAME, OwnName())
        }
        VoiceTests.useMicrophone(clip)
    }

    @After
    fun tearDown() {
        graph.listening.transcripts = null
        teacher.end()
        VoiceTests.stopListening()
        runBlocking {
            graph.settings.set(SettingKeys.LEARNED_NAME, learned)
            graph.settings.set(SettingKeys.OWN_NAME, own)
        }
    }

    @Test
    fun aLessonTeachesKestrelAPronunciationThatItMissed() {
        // Synthesised first, so that the voice's model does not load beside the lesson's.
        val clips = NamePrompts.of(MISSED).map { VoiceTests.speech(it.text) }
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
        assertEquals("Files that hold the learned spellings", emptyList<String>(), filesThatHold(spellings))
    }

    // Section 8.3: the name that the owner gave Kestrel wakes it from the pause and turns it off, "Kestrel" still counts, and
    // the name stands in no file of Kestrel's but the encrypted database.
    @Test
    fun kestrelAnswersToTheNameThatItsOwnerGaveIt() {
        val listening = graph.listening
        val said = listOf("$OWN.", "Stop listening, $OWN.", "$OWN, wake up.", "Kestrel.", "Never mind.", "Stop $OWN.").map(VoiceTests::speech)
        ActivityScenario.launch(MainActivity::class.java).use {
            VoiceTests.startListening(clip)
            assertEquals(null, runBlocking { teacher.call(OWN) })
            // The session opens again by itself, and then knows the name.
            assertTrue(
                "Kestrel did not listen for its new name",
                VoiceTests.waitUntil(60_000) { graph.listeningNames.value.shown == OWN && listening.sessionPhase.value == SessionPhase.READY && clip.recording },
            )
            assertFalse(teacher.pending.value)

            fun say(index: Int, what: String, reached: () -> Boolean) {
                // While Kestrel answers, it hears no words.
                assertTrue("Kestrel speaks on", VoiceTests.waitUntil(20_000) { listening.state.value.speeches == 0 })
                clip.play(said[index])
                assertTrue(what, VoiceTests.waitUntil(20_000) { reached() })
            }
            val heard = CopyOnWriteArrayList<Event.Heard>()
            listening.transcripts = { event -> heard.add(event) }
            say(0, "The name alone was not answered") { listening.state.value.work == Work.AWAITING_TASK }
            // The rules get Kestrel's name, and beside it what he said.
            assertEquals(true, heard.single().let { it.text.startsWith("Kestrel") && it.said.startsWith(OWN) })
            say(1, "Kestrel did not pause") { listening.state.value.mode == Mode.PAUSED }
            say(2, "The name did not wake Kestrel") { listening.state.value.mode == Mode.LISTENING }
            assertTrue(VoiceTests.waitUntil(20_000) { listening.state.value.work == Work.IDLE })
            say(3, "\"Kestrel\" no longer counts") { listening.state.value.work == Work.AWAITING_TASK }
            say(4, "The wait did not end") { listening.state.value.work == Work.IDLE }
            assertEquals("Files that hold the name", emptyList<String>(), filesThatHold(listOf(OWN, OWN.lowercase(), OWN.uppercase())))
            say(5, "\"Stop $OWN\" did not turn Kestrel off") { listening.state.value.mode == Mode.OFF }
        }
    }

    private fun filesThatHold(texts: List<String>): List<String> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return listOf(context.noBackupFilesDir, context.filesDir, context.cacheDir, File(context.dataDir, "shared_prefs"))
            .flatMap { it.walk().filter(File::isFile) }
            .filter { file -> file.length() < SMALL && file.readText().let { text -> texts.any { it in text } } }.map { it.name }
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

        // The first suggestion, which the recogniser writes as it is for Kestrel's own voice.
        const val OWN = "Montana"

        // The database and the models are larger; the models hold every word piece.
        const val SMALL = 200_000L
    }
}
