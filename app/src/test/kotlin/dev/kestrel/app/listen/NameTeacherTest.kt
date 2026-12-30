package dev.kestrel.app.listen

import dev.kestrel.voice.Recognizer
import dev.kestrel.voice.SpeechDetector
import dev.kestrel.voice.Transcript
import dev.kestrel.voice.Utterance
import dev.kestrel.voice.listen.Microphone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The lesson of "Teach Kestrel your voice" from the microphone's frames on, with made-up engines. */
@OptIn(ExperimentalCoroutinesApi::class)
class NameTeacherTest {
    private val ear = FakeNameEar()
    private val detector = FakeDetector()
    private val recognizer = FakeRecognizer()
    private val microphone = FakeMicrophone()
    private val stored = MutableStateFlow(LearnedName())
    private val own = MutableStateFlow(OwnName())
    private val store = object : NameStore {
        override val names = combine(stored, own) { learned, own -> CalledNames.of(learned, own, MODELS) }

        override suspend fun keepLearned(learned: LearnedName) {
            stored.value = learned
        }

        override suspend fun keepOwn(own: OwnName) {
            this@NameTeacherTest.own.value = own
        }
    }
    private val check = NameCheck({ setOf("banana") }, { setOf("montana") }, { null }, { it != "damaged" || throw IOException("tokens.txt") })
    private val log = mutableListOf<String>()
    private val turnedOn = CompletableDeferred<Unit>()
    private var busy = false
    private val free = CompletableDeferred<Unit>()

    // As Listening.reopen(): it waits while a call or a task has the phone.
    private suspend fun reopen(waits: () -> Unit) {
        if (busy) {
            waits()
            free.await()
            busy = false
        }
        lend {}
    }

    // As Listening.lend(): the owner's start cancels the borrower, whose cleanup it waits for.
    private suspend fun lend(use: suspend () -> Unit): Boolean {
        if (busy) return false
        log += "off"
        try {
            coroutineScope {
                val borrower = launch { use() }
                val start = launch {
                    turnedOn.await()
                    borrower.cancel()
                }
                borrower.join()
                start.cancel()
            }
        } finally {
            log += "on"
        }
        return true
    }

    private fun TestScope.teacher(open: suspend () -> NameEngines = { NameEngines(detector, ear, recognizer, listOf("Kestrel")) }): NameTeacher {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return NameTeacher(
            backgroundScope, store, check, { setOf("banana") }, { MODELS }, ::lend, ::reopen, open, { microphone },
            { block -> block().also { log += "released" } }, { what, _ -> log += what }, dispatcher, dispatcher,
        )
    }

    private val NameTeacher.now get() = lesson.value

    /** The owner says something that the recogniser writes as [transcript], and the keyword model as [pieces]. */
    private fun say(transcript: String, pieces: String = "", spotted: Boolean = false, level: Float = 0.1f) {
        recognizer.next += transcript
        detector.next = ear.speech(pieces, spotted = spotted, level = level)
        // One frame ends the utterance; the rest is the pause after it that a sentence may have.
        repeat(120) { microphone.frame(FloatArray(FRAME)) }
    }

    private fun sayAll(name: String, pieces: String) {
        for (prompt in NamePrompts.of(name)) say(prompt.text, if (prompt.named) pieces else "▁O PE N")
    }

    // Section 8.3: the lesson teaches the owner's own name, and what it learned of "Kestrel" stays.
    @Test
    fun aLessonTeachesTheOwnersOwnName() = runTest(UnconfinedTestDispatcher()) {
        val kestrel = LearnedName(MODELS, words = setOf("castro"))
        stored.value = kestrel
        val teacher = teacher()

        assertNull(teacher.call(" Tovari "))
        assertEquals(OwnName("Tovari"), own.value)
        assertEquals("Kestrel opens its session again, which knows the name", listOf("off", "on"), log)
        teacher.start(teach = true)
        assertEquals("Tovari", teacher.now.prompt?.text)
        sayAll("Tovaria", "▁T O V AR IA")

        assertEquals(NameCounts(NamePrompts.NAMED, 0, 0), teacher.now.result?.before)
        assertEquals(NamePrompts.NAMED, teacher.now.result?.after?.paused)
        assertEquals("Tovari", own.value.text)
        assertEquals(setOf("tovaria"), own.value.learned.words)
        assertEquals(kestrel, stored.value)

        // The same name again keeps what it learned.
        assertNull(teacher.call("tovari"))
        assertEquals(setOf("tovaria"), own.value.learned.words)
    }

    @Test
    fun aRefusedNameChangesNothing() = runTest(UnconfinedTestDispatcher()) {
        own.value = OwnName("Tovari")

        assertEquals(NameRefusal.ORDINARY_WORD, teacher().call("Banana"))
        assertEquals(OwnName("Tovari"), own.value)
        assertEquals(emptyList<String>(), log)
    }

    // Section 8.3: during a call or a task the old names still listen, so the page says that the change waits, and Kestrel
    // opens its session again by itself.
    @Test
    fun aNameThatIsGivenDuringACallCountsByItselfAfterIt() = runTest(UnconfinedTestDispatcher()) {
        busy = true
        val teacher = teacher()

        assertNull(teacher.call("Montana"))
        assertEquals(OwnName("Montana", place = true), own.value)
        assertTrue(teacher.pending.value)
        assertEquals(emptyList<String>(), log)
        // A second change waits in the first one's place.
        assertNull(teacher.call("Tovari"))
        assertTrue(teacher.pending.value)
        free.complete(Unit)

        assertFalse(teacher.pending.value)
        assertEquals("One reopening for both changes", listOf("off", "on"), log)
        assertEquals(OwnName("Tovari"), own.value)
    }

    // A model's file that cannot be read must not end the app.
    @Test
    fun aNameThatKestrelCannotCheckIsRefused() = runTest(UnconfinedTestDispatcher()) {
        assertEquals(NameRefusal.FAILED, teacher().call("Damaged"))
        assertEquals(OwnName(), own.value)
        assertEquals(listOf("Giving Kestrel another name"), log)
    }

    @Test
    fun theDefaultsTakeTheOwnNameAwayAndEndItsLesson() = runTest(UnconfinedTestDispatcher()) {
        stored.value = LearnedName(MODELS, words = setOf("castro"))
        own.value = OwnName("Tovari", LearnedName(MODELS, words = setOf("tovaria")))
        val teacher = teacher()
        teacher.start(teach = false)

        teacher.forget()

        assertEquals(OwnName(), own.value)
        assertEquals(LearnedName(), stored.value)
        assertEquals(NameLessonState(), teacher.now)
        assertEquals(listOf("off", "on"), log.filter { it != "released" })
    }

    @Test
    fun aLessonTeachesKestrelAndDropsItsRecordings() = runTest(UnconfinedTestDispatcher()) {
        val teacher = teacher()
        teacher.start(teach = true)

        assertEquals("Kestrel", teacher.now.prompt?.text)
        say("Castro.", "▁GU ES S ▁TH ROW")
        assertEquals(NameAnswer(heard = false, paused = false, NameMiss.OTHER_WORD, "castro"), teacher.now.answers.single())
        teacher.again()
        assertEquals(0, teacher.now.answers.size)
        sayAll("Castro", "▁GU ES S ▁TH ROW")

        assertEquals(NamePhase.CHECKING, teacher.now.phase)
        assertEquals(NameCounts(NamePrompts.NAMED, 0, 0), teacher.now.result?.before)
        assertEquals(NameCounts(NamePrompts.NAMED, NamePrompts.NAMED, NamePrompts.NAMED), teacher.now.result?.after)
        assertEquals(setOf("castro"), stored.value.words)
        assertEquals(MODELS, stored.value.models)
        // What it learned counts at once for the checks.
        say("Castro.", "▁GU ES S ▁TH ROW")
        assertEquals(NameAnswer(heard = true, paused = true), teacher.now.check)

        teacher.end()
        assertEquals(NameLessonState(), teacher.now)
        assertFalse(microphone.recording)
        assertTrue(ear.closed && detector.closed && recognizer.closed)
        assertEquals(listOf("off", "on"), log.filter { it != "released" })
    }

    @Test
    fun itSaysWhyItDidNotHearTheName() = runTest(UnconfinedTestDispatcher()) {
        val teacher = teacher()
        teacher.start(teach = false)
        assertNull(teacher.now.prompt)

        say("Castle.")
        assertEquals(NameAnswer(heard = false, paused = false, NameMiss.ORDINARY_WORD, "castle"), teacher.now.check)
        say("")
        assertEquals(NameAnswer(heard = false, paused = false, NameMiss.NO_WORDS), teacher.now.check)
        say("Thank you.", level = 0.001f)
        assertEquals(NameAnswer(heard = false, paused = false, NameMiss.TOO_QUIET), teacher.now.check)
        // The recogniser alone is enough while Kestrel listens, and not while it is paused.
        say("Kestrel.")
        assertEquals(NameAnswer(heard = true, paused = false), teacher.now.check)
        assertEquals(LearnedName(), stored.value)
    }

    @Test
    fun aSoundWithoutSpeechIsSaid() = runTest(UnconfinedTestDispatcher()) {
        val teacher = teacher()
        teacher.start(teach = true)

        fun sound(frames: Int, level: Float) = repeat(frames) { microphone.frame(FloatArray(FRAME) { level }) }
        sound(50, 0.001f)
        assertFalse(teacher.now.faint)
        sound(4, 0.006f)
        sound(40, 0.001f)
        assertFalse("A click is no speech", teacher.now.faint)
        sound(20, 0.006f)
        sound(40, 0.001f)
        assertTrue(teacher.now.faint)
        say("Kestrel.", spotted = true)
        assertFalse(teacher.now.faint)
    }

    @Test
    fun theDefaultsComeBackAlsoDuringALesson() = runTest(UnconfinedTestDispatcher()) {
        stored.value = LearnedName(MODELS, listOf("▁GU ES S ▁TH ROW"), words = setOf("castro"))
        val teacher = teacher()
        teacher.start(teach = false)
        say("Castro.", "▁GU ES S ▁TH ROW")
        assertEquals(true, teacher.now.check?.heard)

        teacher.forget()
        assertNull(teacher.now.check)
        say("Castro.", "▁GU ES S ▁TH ROW")

        assertEquals(false, teacher.now.check?.heard)
        assertEquals(LearnedName(), stored.value)
        assertEquals(listOf("off"), log)
    }

    @Test
    fun theDefaultsComeBackForAKestrelThatIsOnByStartingItAgain() = runTest(UnconfinedTestDispatcher()) {
        stored.value = LearnedName(MODELS, words = setOf("castro"))

        teacher().forget()

        assertEquals(LearnedName(), stored.value)
        assertEquals(listOf("off", "on"), log)
    }

    @Test
    fun tryAgainStartsOverWithTheSameEngines() = runTest(UnconfinedTestDispatcher()) {
        val teacher = teacher()
        teacher.start(teach = true)
        sayAll("Castro", "▁GU ES S ▁TH ROW")
        teacher.start(teach = true)

        assertEquals(NameLessonState(NamePhase.TEACHING), teacher.now)
        sayAll("Castro", "▁GU ES S ▁TH ROW")

        // What counted until now is what the first lesson taught.
        assertEquals(NamePrompts.NAMED, teacher.now.result?.before?.paused)
        assertEquals(setOf("castro"), stored.value.words)
        assertEquals(listOf("off"), log)
    }

    @Test
    fun noLessonStartsWhileATaskOrACallHasThePhone() = runTest(UnconfinedTestDispatcher()) {
        busy = true
        val teacher = teacher()
        teacher.start(teach = true)

        assertEquals(NameLessonState(failure = NameFailure.BUSY), teacher.now)
        assertEquals(emptyList<String>(), log)
    }

    @Test
    fun aFailureEndsTheLessonAndTurnsKestrelOnAgain() = runTest(UnconfinedTestDispatcher()) {
        val teacher = teacher()
        teacher.start(teach = true)
        recognizer.fails = true
        say("Kestrel.")

        assertEquals(NameLessonState(failure = NameFailure.FAILED), teacher.now)
        assertTrue(ear.closed && detector.closed && recognizer.closed && !microphone.recording)
        assertEquals("on", log.last { it == "on" || it == "off" })
    }

    @Test
    fun aMicrophoneThatDoesNotStartFailsTheLesson() = runTest(UnconfinedTestDispatcher()) {
        microphone.refuses = true
        val teacher = teacher()
        teacher.start(teach = true)

        assertEquals(NameFailure.FAILED, teacher.now.failure)
        assertTrue(ear.closed && recognizer.closed)
    }

    @Test
    fun leavingWhileTheEnginesLoadOpensNoMicrophone() = runTest(UnconfinedTestDispatcher()) {
        val teacher = teacher(open = { awaitCancellation() })
        teacher.start(teach = true)
        assertEquals(NamePhase.LOADING, teacher.now.phase)
        teacher.end()

        assertEquals(NameLessonState(), teacher.now)
        assertFalse(microphone.recording)
        assertEquals(listOf("off", "on"), log)
    }

    @Test
    fun turningKestrelOnEndsTheLesson() = runTest(UnconfinedTestDispatcher()) {
        val teacher = teacher()
        teacher.start(teach = true)
        turnedOn.complete(Unit)

        assertEquals(NameLessonState(), teacher.now)
        assertFalse(microphone.recording)
        assertEquals("on", log.last())
    }

    private class FakeDetector : SpeechDetector {
        var next: Utterance? = null
        var closed = false

        private var position = 0L

        override fun accept(samples: FloatArray): List<Utterance> {
            position += samples.size
            return listOfNotNull(next?.let { Utterance(position - it.samples.size, it.samples) }).also { next = null }
        }

        override fun finish(): List<Utterance> = emptyList()

        override val hearsSpeech = false

        override fun close() {
            closed = true
        }
    }

    private class FakeRecognizer : Recognizer {
        val next = ArrayDeque<String>()
        var fails = false
        var closed = false

        override fun transcribe(samples: FloatArray, boostWords: List<String>): Transcript {
            check(!fails) { "The recogniser failed" }
            return Transcript(next.removeFirst(), 1, 1f)
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeMicrophone : Microphone {
        private var onFrame: ((FloatArray) -> Unit)? = null
        var refuses = false
        val recording get() = onFrame != null
        override val silenced = MutableStateFlow(false)
        override val echoCancelling = false

        fun frame(samples: FloatArray) {
            onFrame?.invoke(samples)
        }

        override fun start(onFrame: (FloatArray) -> Unit, onError: (Exception) -> Unit) {
            check(!refuses) { "No microphone" }
            this.onFrame = onFrame
        }

        override fun stop(afterEnd: () -> Unit) {
            onFrame = null
            afterEnd()
        }
    }

    private companion object {
        const val MODELS = "a-b"
        const val FRAME = 320
    }
}
