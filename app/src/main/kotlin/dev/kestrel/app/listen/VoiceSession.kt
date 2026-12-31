package dev.kestrel.app.listen

import android.content.Context
import android.os.SystemClock
import dev.kestrel.app.orchestrator.Event
import dev.kestrel.commands.CommandVocabulary
import dev.kestrel.voice.CheckedModels
import dev.kestrel.voice.KeywordSpotter
import dev.kestrel.voice.Recognizer
import dev.kestrel.voice.SpeechDetector
import dev.kestrel.voice.VoiceEngines
import dev.kestrel.voice.VoiceOptions
import dev.kestrel.voice.listen.ListeningPipeline
import dev.kestrel.voice.listen.Microphone
import dev.kestrel.voice.listen.Recognition
import dev.kestrel.voice.listen.VoiceEvent
import dev.kestrel.voice.speak.Cue
import dev.kestrel.voice.speak.EchoFilter
import dev.kestrel.voice.speak.Spoke
import dev.kestrel.voice.speak.VoicePlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Kestrel's voice session (design spec, sections 7.2 and 8.1–8.5). It owns the speech [engines], [microphone], the
 * listening pipeline, the echo filter and the voice player, and turns what the pipeline hears into the Orchestrator's
 * events for [listener]. It listens as soon as the speech detector and the keyword spotter have loaded: the pipeline's
 * first utterances wait for the recogniser, and the first reply waits for the voice, while they load in the background
 * ([awaitEngines]). The microphone's thread feeds the pipeline and reports its errors to [listener]; transcription runs
 * one utterance at a time on [Dispatchers.Default], and the events go out from coroutines of the session. The engines'
 * boost words, Kestrel's names, the owner's names and the app names, and [screenWords], the labels on the screen before each
 * utterance, go together with the command vocabulary through [BoostWordBudget] (section 8.3).
 */
internal class VoiceSession private constructor(
    context: Context,
    private val engines: EngineLoads,
    private val microphone: Microphone,
    private val listener: SessionListener,
    private val screenWords: suspend () -> List<String>,
    private val names: CalledNames,
) : Session {
    /**
     * A session with engines that have all loaded, as the device tests build it: it speaks with [voice], and its boost
     * words are only "Kestrel".
     */
    constructor(
        context: Context,
        detector: SpeechDetector,
        spotter: KeywordSpotter,
        recognizer: Recognizer,
        voice: LoadedVoice,
        microphone: Microphone,
        listener: SessionListener,
    ) : this(
        context,
        EngineLoads.loaded(detector, spotter, recognizer, voice, listOf(BoostWordSource.NAME)),
        microphone,
        listener,
        screenWords = { emptyList() },
        names = CalledNames(),
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closed = AtomicBoolean(false)

    // Whether the pipeline may still pause. A pause that runs late, on a microphone's thread that did not end in time,
    // takes the lock too, so that it never overlaps the pipeline's close. Guarded by [pauseLock].
    private val pauseLock = Any()
    private var pipelineOpen = true
    private val player = VoicePlayer(context, engines.synthesizer)
    private val echo = EchoFilter(ownName = names.own?.lowercase())

    // The collector of the pipeline's events uses it one event at a time; the changes of recognition and the microphone's
    // start drop a start whose utterance ended without an event.
    private val starts = UtteranceStarts(SystemClock::uptimeMillis)
    private val pipeline = ListeningPipeline(
        detector = engines.detector,
        spotter = engines.spotter,
        // The first utterances wait in the pipeline's queue until the recogniser has loaded (section 8.5).
        recognizer = engines.recognizer,
        boostWords = { BoostWordBudget.combine(engines.words.await(), screenWords(), CommandVocabulary.BOOST) },
        // The keyword spotter hears Kestrel's own voice too; the echo filter knows what Kestrel said and when (8.4).
        isOwnVoice = { keyword -> echo.isOwnVoice(keyword, SystemClock.elapsedRealtime(), player.recent()) },
        scope = scope,
        recognitionContext = Dispatchers.Default.limitedParallelism(1),
        now = SystemClock::elapsedRealtime,
        pendingInput = listener::pendingInput,
    )

    init {
        // Collected once, from the start, so that no event is lost.
        scope.launch { pipeline.events.collect { forward(it) } }
        scope.launch { microphone.silenced.collect { listener.send(Event.MicBusy(it)) } }
    }

    // Null while the voice loads, so that "Try it" does not take the session's voice for one that it is not yet.
    override val voice: VoiceOptions?
        get() = engines.loadedVoice()?.options

    override suspend fun awaitEngines() = engines.awaitReady()

    override var recognition: Recognition
        get() = pipeline.recognition
        set(value) {
            // Before the write: the pipeline's report of speech that the change brings must come after the drop, and the
            // call needs the recognition from before the change (VoiceSessionFailuresTest checks the order).
            if (!pipeline.capturing) starts.recognitionChanged(pipeline.recognition, value)
            pipeline.recognition = value
        }

    override fun startMicrophone() {
        // A frame would reach a closed engine, and the recording would stay open with nobody to stop it.
        check(!closed.get()) { "The session is closed" }
        // Before the start, so that the drop never takes the start of speech that the new recording hears.
        starts.microphoneStarted()
        microphone.start(onFrame = pipeline::accept, onError = listener::microphoneFailed)
    }

    override fun stopMicrophone() {
        // After the microphone's last frame, because the pipeline serves one thread at a time: at once, or, when the
        // microphone's thread did not end in time, as that thread's last act (Microphone.stop).
        microphone.stop(afterEnd = ::pauseWhileOpen)
    }

    // After close() the speech detector is closed, and the pipeline holds nothing.
    private fun pauseWhileOpen() {
        synchronized(pauseLock) { if (pipelineOpen) pipeline.pause() }
    }

    override fun speak(text: String, may: () -> Boolean, cue: Cue?): Deferred<Spoke> = player.speak(text, may, cue)

    override fun stopSpeaking() = player.stop()

    override suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        val errors = mutableListOf<Exception>()
        // A close that stopped half-way would leave the engines open, with about 1 GB of native memory.
        withContext(NonCancellable) {
            // The microphone first: a recording whose reader stopped stays open, and the engines may close only after the
            // last frame (final review of plan 2B, section 2).
            errors.attempt { microphone.stop(afterEnd = ::pauseWhileOpen) }
            // A microphone's thread that did not end in time skips its pause from here on. The engines wait for a call
            // in progress when they close, and that thread hands on no frame after the stop.
            synchronized(pauseLock) { pipelineOpen = false }
            errors.attempt { pipeline.close() }
            // The player first, so that a reply that waits for the voice ends as stopped before the voice's load stops.
            errors.attempt { player.close() }
            // The loads that still run stop first. An engine waits for a call in progress when it closes, so the engines
            // close on a thread that may wait.
            withContext(Dispatchers.IO) { errors += engines.close() }
            // Waits for an event that is going out, so that nothing reaches the listener after close() returns.
            scope.coroutineContext.job.cancelAndJoin()
        }
        val first = errors.firstOrNull() ?: return
        errors.drop(1).forEach(first::addSuppressed)
        throw first
    }

    private fun forward(event: VoiceEvent) {
        when (event) {
            is VoiceEvent.Heard -> listener.send(
                // Whatever the owner calls Kestrel goes on as "Kestrel", beside what he said (section 8.3).
                Event.Heard(names.read(event.text, event.named, event.stopSpotted), event.named, starts.ended(), event.seconds, event.endedAt, event.closedAt, event.stopSpotted, said = event.text),
            )
            is VoiceEvent.Spotted -> listener.send(Event.Spotted(event.keyword))
            VoiceEvent.SpeechStarted -> {
                starts.speechStarted()
                listener.send(Event.Speaking)
            }
            // An utterance without a transcript gives the owner the whole wait for a task again, but it is not an empty
            // transcript, which counts towards the hint of section 14.6 (Rules, Event.NothingHeard).
            VoiceEvent.Dropped -> {
                starts.ended()
                listener.send(Event.NothingHeard)
            }
            is VoiceEvent.Failed -> {
                starts.ended()
                listener.transcriptionFailed(event.error)
                listener.send(Event.NothingHeard)
            }
        }
    }

    companion object {
        /**
         * Opens a session (sections 8.2, 8.5 and 8.10): one [check] of every model, then the engines as [EngineLoads]
         * loads them, each loader with that check. It returns as soon as the speech detector and the keyword
         * spotter have loaded, about a second; the recogniser, the voice that [loadVoice] loads (AppGraph's loads the
         * owner's choice) and the session's [boostWords] go on loading, and [Session.awaitEngines] says when they are
         * there or why they failed. Throws `ModelsNotReadyException` before any engine loads when a model of the detector,
         * the spotter, the recogniser or the Piper voice is missing or damaged. [loadVoice] also gets the recogniser's
         * load, for Kokoro's one-time measure of its speed. When the detector's or the spotter's load fails, or the
         * caller is cancelled, also during a native load that cannot stop half-way, [EngineLoads.start] closes the engines
         * that had loaded and throws, so no session reaches a cancelled caller. The session keeps the words, so that a
         * change of the installed apps counts from the next time that Kestrel turns on. [screenWords] gives the labels on
         * the screen before each utterance, and [names] what the owner calls Kestrel and how he says it. The other loaders are parameters only for the tests.
         */
        suspend fun open(
            context: Context,
            engines: VoiceEngines,
            microphone: Microphone,
            listener: SessionListener,
            boostWords: suspend () -> List<String> = { listOf(BoostWordSource.NAME) },
            screenWords: suspend () -> List<String> = { emptyList() },
            names: CalledNames = CalledNames(),
            check: suspend () -> CheckedModels = { engines.check() },
            loadSpeechDetector: suspend (CheckedModels) -> SpeechDetector = { engines.speechDetector(it) },
            loadKeywordSpotter: suspend (CheckedModels) -> KeywordSpotter = { engines.keywordSpotter(it, names.spoken) },
            loadVoice: suspend (CheckedModels, Job) -> LoadedVoice = { checked, _ ->
                VoiceOptions().let { LoadedVoice(engines.synthesizer(it, checked), it) }
            },
            loadRecognizer: suspend (CheckedModels) -> Recognizer = { engines.recognizer(it) },
        ): VoiceSession {
            val loads = EngineLoads.start(
                check = check,
                speechDetector = loadSpeechDetector,
                keywordSpotter = loadKeywordSpotter,
                voice = loadVoice,
                recognizer = loadRecognizer,
                words = boostWords,
            )
            try {
                return VoiceSession(context, loads, microphone, listener, screenWords, names)
            } catch (e: Throwable) {
                withContext(NonCancellable + Dispatchers.IO) { loads.close().forEach(e::addSuppressed) }
                throw e
            }
        }
    }
}

/** Runs [step], and keeps its exception instead of throwing it, so that the next steps still run. */
private suspend fun MutableList<Exception>.attempt(step: suspend () -> Unit) {
    try {
        step()
    } catch (e: Exception) {
        add(e)
    }
}
