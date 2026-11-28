package dev.kestrel.app.listen

import dev.kestrel.voice.CheckedModels
import dev.kestrel.voice.KeywordSpotter
import dev.kestrel.voice.Recognizer
import dev.kestrel.voice.SpeechDetector
import dev.kestrel.voice.Synthesizer
import dev.kestrel.voice.models.Engine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * The speech engines of one voice session (design spec, sections 8.2 and 8.5). [start] checks every model once, starts
 * the recogniser's load at once in the background, loads the speech detector and then the keyword spotter, and starts
 * the voice's load in the background once the spotter has loaded: each load runs on one core, and the A71 has two fast
 * cores, so at most two large models load at the same time. It returns as soon as the detector and the spotter have
 * loaded, which is all that listening needs; the [recognizer], the [voice] with its [synthesizer], and the session's
 * boost words [words] go on loading, and [awaitReady] returns once they are there. [close] stops the loads that still
 * run and closes every engine that loaded.
 */
internal class EngineLoads private constructor(
    val detector: SpeechDetector,
    val spotter: KeywordSpotter,
    val recognizer: Deferred<Recognizer>,
    val voice: Deferred<LoadedVoice>,
    val synthesizer: Deferred<Synthesizer>,
    val words: Deferred<List<String>>,
    private val job: Job,
) {
    private val remaining = AtomicInteger(BACKGROUND_PARTS)
    private val ready = CompletableDeferred<Unit>()

    init {
        for (part in listOf(recognizer, voice, words)) {
            part.invokeOnCompletion { cause ->
                when {
                    cause != null -> ready.completeExceptionally(cause)
                    remaining.decrementAndGet() == 0 -> ready.complete(Unit)
                }
            }
        }
    }

    /**
     * Returns once the recogniser, the voice and the boost words are there. Throws the first failure of their loads, such
     * as `ModelsNotReadyException`, and a [kotlinx.coroutines.CancellationException] once [close] has stopped them.
     */
    suspend fun awaitReady() = ready.await()

    /** The voice once it has loaded; null while it loads, and after its load failed or was stopped. */
    fun loadedVoice(): LoadedVoice? = loadedOrNull(voice)

    /**
     * Stops the loads that still run and waits for them: a native load cannot stop half-way, so this can take a few
     * seconds, and an engine whose load ends after the stop is closed at once. Then closes every engine that loaded: the
     * recogniser, the spotter, the detector and the voice, in this order, each also when an earlier close failed. Returns
     * the failures of the closes.
     */
    suspend fun close(): List<Exception> {
        job.cancelAndJoin()
        return closeEach(listOfNotNull(loadedOrNull(recognizer), spotter, detector, loadedOrNull(voice)?.synthesizer))
    }

    companion object {
        // The parts that load in the background and that [awaitReady] waits for: the recogniser, the voice and the words.
        private const val BACKGROUND_PARTS = 3

        /**
         * Checks the models once with [check], and throws `ModelsNotReadyException` before any load when the detector's,
         * the spotter's, the recogniser's or the voice's models are not ready, because the recogniser alone holds about
         * 700 MB and Kestrel must not listen without a voice (section 8.10). For the voice these are the models that are
         * not optional, Piper and espeak-ng's data; a missing Kokoro lets Piper speak. Then loads as [EngineLoads] says,
         * each loader with that one check, the background loads in [context]. The voice's loader also gets the
         * recogniser's load, so that Kokoro's one-time measure of its speed can wait for it (section 8.2). When the
         * detector's or the spotter's load fails, or the caller is cancelled, this stops the background loads and closes
         * every engine that loaded before the failure goes on.
         */
        suspend fun start(
            check: suspend () -> CheckedModels,
            speechDetector: suspend (CheckedModels) -> SpeechDetector,
            keywordSpotter: suspend (CheckedModels) -> KeywordSpotter,
            voice: suspend (CheckedModels, Job) -> LoadedVoice,
            recognizer: suspend (CheckedModels) -> Recognizer,
            words: suspend () -> List<String>,
            context: CoroutineContext = Dispatchers.IO,
        ): EngineLoads {
            val checked = check()
            for (engine in listOf(Engine.VAD, Engine.KWS, Engine.ASR, Engine.TTS)) checked.requireReady(engine)
            val job = SupervisorJob()
            val scope = CoroutineScope(job + context)
            val recognizing = scope.loadAsync({ it.close() }) { recognizer(checked) }
            val reading = scope.async { words() }
            var detector: SpeechDetector? = null
            try {
                val detecting = speechDetector(checked)
                detector = detecting
                val spotter = keywordSpotter(checked)
                // After the spotter, so that at most two large models load at once.
                val voicing = scope.loadAsync({ it.synthesizer.close() }) { voice(checked, recognizing) }
                val synthesizer = scope.async { voicing.await().synthesizer }
                return EngineLoads(detecting, spotter, recognizing, voicing, synthesizer, reading, job)
            } catch (e: Throwable) {
                withContext(NonCancellable) {
                    job.cancelAndJoin()
                    closeEach(listOfNotNull(loadedOrNull(recognizing), detector)).forEach(e::addSuppressed)
                }
                throw e
            }
        }

        /** Engines that have all loaded, for a session that the device tests build from them. */
        fun loaded(
            detector: SpeechDetector,
            spotter: KeywordSpotter,
            recognizer: Recognizer,
            voice: LoadedVoice,
            words: List<String>,
        ): EngineLoads = EngineLoads(
            detector,
            spotter,
            CompletableDeferred(recognizer),
            CompletableDeferred(voice),
            CompletableDeferred(voice.synthesizer),
            CompletableDeferred(words),
            Job(),
        )
    }
}

/**
 * Loads an engine in the background. `async` drops its value when it is cancelled just as its block returns, so an engine
 * whose load ended at that moment is closed here with [close], instead of staying in native memory.
 */
private fun <T> CoroutineScope.loadAsync(close: (T) -> Unit, load: suspend () -> T): Deferred<T> = async {
    val engine = load()
    coroutineContext.job.invokeOnCompletion { cause -> if (cause != null) runCatching { close(engine) } }
    engine
}

/** The value of [part] when it has loaded; null while it loads, and after its load failed or was stopped. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun <T> loadedOrNull(part: Deferred<T>): T? =
    if (part.isCompleted && !part.isCancelled) runCatching { part.getCompleted() }.getOrNull() else null

/** Closes each of [engines] in their order, also after a close that failed, and returns the failures. */
private fun closeEach(engines: List<AutoCloseable>): List<Exception> = engines.mapNotNull { engine ->
    try {
        engine.close()
        null
    } catch (e: Exception) {
        e
    }
}
