package dev.kestrel.app.listen

import dev.kestrel.voice.CheckedModels
import dev.kestrel.voice.KeywordHit
import dev.kestrel.voice.KeywordSpotter
import dev.kestrel.voice.ModelsNotReadyException
import dev.kestrel.voice.Recognizer
import dev.kestrel.voice.SpeechDetector
import dev.kestrel.voice.Synthesizer
import dev.kestrel.voice.Transcript
import dev.kestrel.voice.Utterance
import dev.kestrel.voice.VoiceEngines
import dev.kestrel.voice.VoiceOptions
import dev.kestrel.voice.models.Engine
import dev.kestrel.voice.models.Model
import dev.kestrel.voice.models.ModelFile
import dev.kestrel.voice.models.ModelFiles
import dev.kestrel.voice.models.ModelManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The staged, parallel loads of a voice session's engines after one check of the models (design spec, section 8.5). */
@OptIn(ExperimentalCoroutinesApi::class)
class EngineLoadsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val log = mutableListOf<String>()

    // Each load waits for its gate, so that a test decides when it ends; a completed gate lets it end at once.
    private var detectorGate = CompletableDeferred(Unit)
    private var spotterGate = CompletableDeferred(Unit)
    private var recognizerGate = CompletableDeferred(Unit)
    private var voiceGate = CompletableDeferred(Unit)
    private var spotterFailure: Exception? = null
    private var voiceFailure: Exception? = null

    // Loads that cannot stop half-way, as native loads do.
    private var recognizerIgnoresCancellation = false
    private var spotterIgnoresCancellation = false
    private var recognizerCloseFailure: Exception? = null

    @Test
    fun theRecognizerLoadsBesideTheDetectorAndTheVoiceOnlyAfterTheSpotter() = runTest {
        detectorGate = CompletableDeferred()
        spotterGate = CompletableDeferred()
        recognizerGate = CompletableDeferred()
        voiceGate = CompletableDeferred()

        val starting = startInBackground(checkOf())
        runCurrent()
        assertEquals(listOf("check", "start detector", "start recognizer"), log)

        detectorGate.complete(Unit)
        runCurrent()
        assertEquals(listOf("check", "start detector", "start recognizer", "detector", "start spotter"), log)

        spotterGate.complete(Unit)
        runCurrent()
        // Listening needs only these two; the recogniser and the voice go on loading, at most two large loads at once.
        val loads = starting.await()
        assertEquals(listOf("check", "start detector", "start recognizer", "detector", "start spotter", "spotter", "start voice"), log)
        assertFalse(loads.recognizer.isCompleted)
        assertFalse(loads.voice.isCompleted)

        recognizerGate.complete(Unit)
        voiceGate.complete(Unit)
        runCurrent()
        loads.awaitReady()
        assertEquals(listOf("Kestrel"), loads.words.await())
        val voice = loads.loadedVoice()
        assertNotNull(voice)
        assertSame(voice?.synthesizer, loads.synthesizer.await())
        loads.close()
    }

    @Test
    fun aMissingRecognizerModelFailsBeforeAnyEngineLoads() = runTest {
        val parakeet = Model(
            "asr-parakeet-v3", Engine.ASR, "Parakeet", "CC-BY-4.0", "https://example.org",
            listOf(ModelFile("asr-parakeet-v3/encoder.int8.onnx", 3, "abc")),
        )

        val error = runCatching { start(checkOf(parakeet)) }.exceptionOrNull()

        assertTrue("$error", error is ModelsNotReadyException)
        assertEquals(Engine.ASR, (error as ModelsNotReadyException).engine)
        assertEquals(listOf("check"), log)
    }

    @Test
    fun aMissingPiperModelFailsBeforeAnyEngineLoads() = runTest {
        val piper = Model(
            "tts-piper-ljspeech", Engine.TTS, "Piper", "MIT", "https://example.org",
            listOf(ModelFile("tts-piper-ljspeech/en_US-ljspeech-medium.onnx", 3, "abc")),
        )

        val error = runCatching { start(checkOf(piper)) }.exceptionOrNull()

        assertTrue("$error", error is ModelsNotReadyException)
        assertEquals(Engine.TTS, (error as ModelsNotReadyException).engine)
        assertEquals(listOf("check"), log)
    }

    @Test
    fun aSpotterThatFailsClosesTheDetectorAndTheRecognizerThatLoaded() = runTest {
        detectorGate = CompletableDeferred()
        spotterFailure = IllegalStateException("The spotter did not load")

        val starting = startInBackground(checkOf())
        runCurrent()
        // The recogniser loaded while the detector loaded.
        assertTrue("recognizer" in log)
        detectorGate.complete(Unit)
        runCurrent()

        val error = runCatching { starting.await() }.exceptionOrNull()
        assertEquals("The spotter did not load", error?.message)
        assertEquals(listOf("close recognizer", "close detector"), log.filter { it.startsWith("close") })
    }

    @Test
    fun aVoiceThatFailsAfterTheStartReachesAwaitReadyAndTheCloseClosesTheOthers() = runTest {
        voiceFailure = IllegalStateException("The voice did not load")
        val loads = start(checkOf())
        runCurrent()

        val error = runCatching { loads.awaitReady() }.exceptionOrNull()
        val synthesizerError = runCatching { loads.synthesizer.await() }.exceptionOrNull()
        val closing = loads.close()

        assertEquals("The voice did not load", error?.message)
        assertEquals("The voice did not load", synthesizerError?.message)
        assertEquals(emptyList<Exception>(), closing)
        assertEquals(listOf("close recognizer", "close spotter", "close detector"), log.filter { it.startsWith("close") })
    }

    @Test
    fun closeStopsALoadThatWaitsAndClosesEveryEngineThatLoaded() = runTest {
        recognizerGate = CompletableDeferred()
        val loads = start(checkOf())
        runCurrent()

        loads.close()

        assertTrue(loads.recognizer.isCancelled)
        assertEquals(listOf("close spotter", "close detector", "close voice"), log.filter { it.startsWith("close") })
        val ready = runCatching { loads.awaitReady() }.exceptionOrNull()
        assertTrue("$ready", ready is CancellationException)
    }

    @Test
    fun anEngineThatEndsItsLoadAfterTheCloseIsClosedInItsPlaceAndItsFailureReturned() = runTest {
        recognizerGate = CompletableDeferred()
        recognizerIgnoresCancellation = true
        recognizerCloseFailure = IllegalStateException("The recogniser did not close")
        val loads = start(checkOf())
        runCurrent()

        // Kestrel turns off while the recogniser loads: the close waits for the load, which cannot stop half-way.
        val closing = async { loads.close() }
        runCurrent()
        assertFalse(closing.isCompleted)
        recognizerGate.complete(Unit)
        runCurrent()

        assertEquals(listOf(recognizerCloseFailure), closing.await())
        assertEquals(listOf("close recognizer", "close spotter", "close detector", "close voice"), log.filter { it.startsWith("close") })
    }

    @Test
    fun aStartWhoseCallerIsCancelledWhileTheSpotterLoadsClosesTheDetectorAndTheRecognizer() = runTest {
        spotterGate = CompletableDeferred()

        val starting = startInBackground(checkOf())
        runCurrent()
        assertTrue("recognizer" in log)
        assertTrue("start spotter" in log)
        starting.cancel()
        runCurrent()

        val error = runCatching { starting.await() }.exceptionOrNull()
        assertTrue("$error", error is CancellationException)
        assertEquals(listOf("close recognizer", "close detector"), log.filter { it.startsWith("close") })
        assertFalse("start voice" in log)
    }

    @Test
    fun aStartWhoseCallerIsCancelledDuringALoadThatCannotStopClosesEveryEngineAndReturnsNone() = runTest {
        spotterGate = CompletableDeferred()
        spotterIgnoresCancellation = true

        val starting = startInBackground(checkOf())
        runCurrent()
        // The caller is cancelled while the spotter loads; the load cannot stop, so it returns the spotter.
        starting.cancel()
        runCurrent()
        assertFalse(starting.isCompleted)
        spotterGate.complete(Unit)
        runCurrent()

        val error = runCatching { starting.await() }.exceptionOrNull()
        assertTrue("$error", error is CancellationException)
        assertEquals(listOf("close recognizer", "close spotter", "close detector"), log.filter { it.startsWith("close") })
        assertFalse("start voice" in log)
    }

    /**
     * One check of [models], whose files are all missing, by engines of their own. The tests make it before the loads
     * start, so that [EngineLoads.start]'s check returns at once.
     */
    private suspend fun checkOf(vararg models: Model): CheckedModels {
        val dir = folder.newFolder()
        val files = ModelFiles(File(dir, "models"), ModelManifest(format = 1, models = models.toList()), File(dir, "hashes.json"))
        return VoiceEngines(files, File(dir, "work")).check()
    }

    /**
     * Starts the loads in a coroutine of their own, so that the test can look at them while they run, and so that a failure
     * stays in the result instead of failing the test's scope.
     */
    private fun TestScope.startInBackground(checked: CheckedModels): Deferred<EngineLoads> =
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).async { start(checked) }

    private suspend fun TestScope.start(checked: CheckedModels): EngineLoads = EngineLoads.start(
        check = {
            log += "check"
            checked
        },
        speechDetector = {
            log += "start detector"
            detectorGate.await()
            log += "detector"
            FakeDetector()
        },
        keywordSpotter = {
            log += "start spotter"
            if (spotterIgnoresCancellation) withContext(NonCancellable) { spotterGate.await() } else spotterGate.await()
            spotterFailure?.let { throw it }
            log += "spotter"
            FakeSpotter()
        },
        voice = { _, _ ->
            log += "start voice"
            voiceGate.await()
            voiceFailure?.let { throw it }
            log += "voice"
            LoadedVoice(FakeVoice(), VoiceOptions())
        },
        recognizer = {
            log += "start recognizer"
            if (recognizerIgnoresCancellation) withContext(NonCancellable) { recognizerGate.await() } else recognizerGate.await()
            log += "recognizer"
            FakeRecognizer()
        },
        words = { listOf("Kestrel") },
        context = StandardTestDispatcher(testScheduler),
    )

    private inner class FakeDetector : SpeechDetector {
        override fun accept(samples: FloatArray): List<Utterance> = emptyList()

        override fun finish(): List<Utterance> = emptyList()

        override val hearsSpeech = false

        override fun close() {
            log += "close detector"
        }
    }

    private inner class FakeSpotter : KeywordSpotter {
        override fun accept(samples: FloatArray): List<KeywordHit> = emptyList()

        override fun close() {
            log += "close spotter"
        }
    }

    private inner class FakeRecognizer : Recognizer {
        override fun transcribe(samples: FloatArray, boostWords: List<String>) = Transcript("", pieces = 0, lastWordEnd = 0f)

        override fun close() {
            log += "close recognizer"
            recognizerCloseFailure?.let { throw it }
        }
    }

    private inner class FakeVoice : Synthesizer {
        override val sampleRate = 22_050

        override fun synthesize(text: String) = FloatArray(0)

        override fun close() {
            log += "close voice"
        }
    }
}
