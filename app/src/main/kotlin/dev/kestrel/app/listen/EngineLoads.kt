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
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference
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
    private val recognizing: BackgroundLoad<Recognizer>,
    private val voicing: BackgroundLoad<LoadedVoice>,
    val synthesizer: Deferred<Synthesizer>,
    val words: Deferred<List<String>>,
    private val job: Job,
) {
    val recognizer: Deferred<Recognizer> = recognizing.result
    val voice: Deferred<LoadedVoice> = voicing.result

    /**
     * Returns once the recogniser, the voice and the boost words are there. Throws the first failure of their loads, such
     * as `ModelsNotReadyException`, and a [kotlinx.coroutines.CancellationException] once [close] has stopped them.
     */
    suspend fun awaitReady() {
        awaitAll(recognizer, voice, words)
    }

    /** The voice once it has loaded; null while it loads, and after its load failed or was stopped. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun loadedVoice(): LoadedVoice? =
        if (voice.isCompleted && !voice.isCancelled) runCatching { voice.getCompleted() }.getOrNull() else null

    /**
     * Stops the loads that still run and waits for them: a native load cannot stop half-way, so this can take a few
     * seconds. Then closes every engine that loaded, also one whose load ended after the stop: the recogniser, the
     * spotter, the detector and the voice, in this order, each also when an earlier close failed. Returns the failures of
     * the closes.
     */
    suspend fun close(): List<Exception> {
        job.cancelAndJoin()
        return closeEngines(recognizing.engine(), spotter, detector, voicing.engine())
    }

    /**
     * An engine that loads in the background. `async` drops its value when it is cancelled just as its block returns, so
     * the load also keeps its engine here as soon as it has one, and the close after the stop finds it.
     */
    private class BackgroundLoad<T : Any>(val result: Deferred<T>, private val loaded: AtomicReference<T?>) {
        /** The engine once its load has returned, also after the stop; null while it loads, and after it failed. */
        fun engine(): T? = loaded.get()
    }

    companion object {
        /**
         * Checks the models once with [check], and throws `ModelsNotReadyException` before any load when the detector's,
         * the spotter's, the recogniser's or the voice's models are not ready, because the recogniser alone holds about
         * 700 MB and Kestrel must not listen without a voice (section 8.10). For the voice these are the models that are
         * not optional, Piper and espeak-ng's data; a missing Kokoro lets Piper speak. Then loads as [EngineLoads] says,
         * each loader with that one check, the background loads in [context]. The voice's loader also gets the
         * recogniser's load, so that Kokoro's one-time measure of its speed can wait for it (section 8.2). When the
         * detector's or the spotter's load fails, or the caller is cancelled, also during a native load that cannot stop
         * half-way and so returns its engine, this stops the background loads and closes every engine that loaded, as
         * [close] does, before the failure goes on with the closes' failures suppressed: a cancelled caller never gets
         * the engines.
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
            val recognizing = scope.loadInBackground { recognizer(checked) }
            val reading = scope.async { words() }
            var detector: SpeechDetector? = null
            var spotter: KeywordSpotter? = null
            var voicing: BackgroundLoad<LoadedVoice>? = null
            try {
                val detecting = speechDetector(checked).also { detector = it }
                val spotting = keywordSpotter(checked).also { spotter = it }
                // A native load cannot stop half-way, so a cancellation during it shows only here.
                currentCoroutineContext().ensureActive()
                // After the spotter, so that at most two large models load at once.
                val loadingVoice = scope.loadInBackground { voice(checked, recognizing.result) }.also { voicing = it }
                val synthesizer = scope.async { loadingVoice.result.await().synthesizer }
                return EngineLoads(detecting, spotting, recognizing, loadingVoice, synthesizer, reading, job)
            } catch (e: Throwable) {
                withContext(NonCancellable) {
                    job.cancelAndJoin()
                    closeEngines(recognizing.engine(), spotter, detector, voicing?.engine()).forEach(e::addSuppressed)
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
            BackgroundLoad(CompletableDeferred(recognizer), AtomicReference(recognizer)),
            BackgroundLoad(CompletableDeferred(voice), AtomicReference(voice)),
            CompletableDeferred(voice.synthesizer),
            CompletableDeferred(words),
            Job(),
        )

        private fun <T : Any> CoroutineScope.loadInBackground(load: suspend () -> T): BackgroundLoad<T> {
            val loaded = AtomicReference<T?>()
            return BackgroundLoad(async { load().also(loaded::set) }, loaded)
        }

        /**
         * The one rule of every close of a session's engines: closes those that loaded, the recogniser, the spotter, the
         * detector and the voice, in this order, each also after a close that failed, and returns the failures.
         */
        private fun closeEngines(
            recognizer: Recognizer?,
            spotter: KeywordSpotter?,
            detector: SpeechDetector?,
            voice: LoadedVoice?,
        ): List<Exception> = listOfNotNull(recognizer, spotter, detector, voice?.synthesizer).mapNotNull { engine ->
            try {
                engine.close()
                null
            } catch (e: Exception) {
                e
            }
        }
    }
}
