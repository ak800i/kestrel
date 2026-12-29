package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.Event
import dev.kestrel.app.orchestrator.Mode
import dev.kestrel.voice.NameEar
import dev.kestrel.voice.Recognizer
import dev.kestrel.voice.SpeechDetector
import dev.kestrel.voice.VoiceEngines
import dev.kestrel.voice.listen.Microphone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

/** What the page "Teach Kestrel your voice" shows and does (design spec, sections 8.3 and 15). */
interface NameTeaching {
    val knowledge: Flow<NameKnowledge>

    val lesson: StateFlow<NameLessonState>

    /** Starts a lesson, or with [teach] false only a check of how Kestrel hears its name. A running one starts over. */
    fun start(teach: Boolean)

    /** Takes the last answer back, so that the owner can say it again. */
    fun again()

    /** Ends the lesson and drops its recordings. */
    fun end()

    /** Goes back to Kestrel's defaults. */
    suspend fun forget()
}

/** The speech engines of a lesson and the recogniser's boost words, which the lesson uses until [close]. */
internal class NameEngines(val detector: SpeechDetector, val ear: NameEar, val recognizer: Recognizer, val boostWords: List<String>) {
    fun close() = closeAll(listOf(detector::close, ear::close, recognizer::close))

    companion object {
        /** Loads the engines from [engines], after one check of the models, and closes what had loaded when one fails. */
        suspend fun open(engines: VoiceEngines, boostWords: suspend () -> List<String>): NameEngines {
            val loaded = mutableListOf<AutoCloseable>()
            suspend fun <T : AutoCloseable> load(engine: suspend () -> T): T = engine().also { loaded += it }
            try {
                val checked = engines.check()
                return NameEngines(
                    load { engines.speechDetector(checked) },
                    load { engines.nameEar(checked) },
                    load { engines.recognizer(checked) },
                    boostWords(),
                )
            } catch (e: Throwable) {
                try {
                    closeAll(loaded.map { it::close })
                } catch (close: Exception) {
                    e.addSuppressed(close)
                }
                throw e
            }
        }
    }
}

/** Kestrel's listening, as a lesson needs it: the lesson has the microphone and the engines to itself. */
internal interface NameQuiet {
    /** Whether a task or a call has the phone, so that no lesson may start. */
    fun busy(): Boolean

    /**
     * Turns Kestrel off, waits until its voice session has closed, and returns what turns it on again as it was. Throws
     * [IllegalStateException] when the session does not close.
     */
    suspend fun begin(): () -> Unit

    /** Returns when the owner turned Kestrel on meanwhile. */
    suspend fun ended()
}

/** [NameQuiet] with Kestrel's own listening. */
internal class ListeningQuiet(private val listening: Listening) : NameQuiet {
    override fun busy(): Boolean = listening.state.value.let { it.stoppable || it.inCall }

    override suspend fun begin(): () -> Unit {
        val before = listening.state.value.mode
        if (before == Mode.OFF) return {}
        listening.send(Event.TurnOff)
        val closed = withTimeoutOrNull(CLOSE_MILLIS) {
            listening.kestrelOn.first { on -> !on }
            listening.sessionPhase.first { it == SessionPhase.CLOSED }
        }
        checkNotNull(closed) { "Kestrel's voice session did not close" }
        return { listening.send(Event.Start(paused = before == Mode.PAUSED)) }
    }

    override suspend fun ended() {
        listening.kestrelOn.first { it }
    }

    private companion object {
        // A native load cannot stop half-way, and the recogniser's takes a few seconds.
        const val CLOSE_MILLIS = 30_000L
    }
}

/**
 * Runs one lesson at a time in [scope] (design spec, section 8.3): turns Kestrel off through [quiet], loads the engines with
 * [open], and gives the frames of [microphone] to a [NameLesson], until [end] or a failure. Then it closes everything, the
 * recordings with it, and turns Kestrel on again, which then counts what it learned. The lesson works in [context], and the
 * close, which waits for calls in progress, in [closing]. [releasing] runs a block that loads and
 * closes engines, and gives their memory back after it. [store] keeps what Kestrel learned; [models] names the speech models.
 */
internal class NameTeacher(
    private val scope: CoroutineScope,
    override val knowledge: Flow<NameKnowledge>,
    private val models: suspend () -> String,
    private val store: suspend (LearnedName) -> Unit,
    private val quiet: NameQuiet,
    private val open: suspend () -> NameEngines,
    private val microphone: () -> Microphone,
    private val releasing: suspend (suspend () -> Unit) -> Unit,
    private val report: (String, Throwable) -> Unit,
    private val context: CoroutineContext = Dispatchers.Default,
    private val closing: CoroutineContext = Dispatchers.IO,
) : NameTeaching {
    private val current = MutableStateFlow(NameLessonState())
    override val lesson: StateFlow<NameLessonState> = current.asStateFlow()

    // Guarded by this object. [running] is the lesson whose engines have loaded.
    private var job: Job? = null
    private var running: NameLesson? = null

    override fun start(teach: Boolean) {
        synchronized(this) {
            val before = job
            val lesson = running
            when {
                lesson != null -> lesson.restart(teach)
                // Its engines still load.
                before?.isActive == true -> Unit
                else -> job = scope.launch {
                    // The engines and the microphone of a lesson that is still closing.
                    before?.join()
                    run(teach, currentCoroutineContext().job)
                }
            }
        }
    }

    override fun again() = synchronized(this) { running?.again() ?: Unit }

    override fun end() = synchronized(this) {
        running = null
        job?.cancel()
        current.value = NameLessonState()
    }

    override suspend fun forget() {
        store(LearnedName())
        val lesson = synchronized(this) { running }
        if (lesson != null) return lesson.forget()
        if (quiet.busy()) return
        // An open voice session keeps the spellings that it loaded with, so it starts again.
        try {
            quiet.begin()()
        } catch (e: IllegalStateException) {
            report("Restarting Kestrel with its own spellings", e)
        }
    }

    private suspend fun run(teach: Boolean, self: Job) {
        if (quiet.busy()) return show(NameLessonState(failure = NameFailure.BUSY), self)
        try {
            show(NameLessonState(NamePhase.LOADING), self)
            val turnOn = quiet.begin()
            try {
                releasing { teach(teach, self) }
            } finally {
                turnOn()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Teaching Kestrel its name", e)
            show(NameLessonState(failure = NameFailure.FAILED), self)
        }
    }

    private suspend fun teach(teach: Boolean, self: Job) {
        val models = models()
        val learned = knowledge.first().name
        val microphone = microphone()
        val failure = CompletableDeferred<Exception>()
        val engines = open()
        // The lesson's worker is a child, so that a failure of the recogniser ends the lesson too.
        coroutineScope {
            val lesson = NameLesson(engines, models, learned, teach, store, this, context)
            try {
                microphone.start(lesson::accept) { failure.complete(it) }
                synchronized(this@NameTeacher) {
                    self.ensureActive()
                    running = lesson
                }
                launch { microphone.silenced.collect(lesson::blocked) }
                launch { lesson.state.collect { show(it, self) } }
                launch {
                    quiet.ended()
                    end()
                }
                throw failure.await()
            } finally {
                synchronized(this@NameTeacher) { if (running === lesson) running = null }
                // The microphone first, because its thread feeds the engines, and the worker before they close.
                withContext(NonCancellable + closing) {
                    try {
                        microphone.stop()
                    } finally {
                        lesson.close()
                        engines.close()
                    }
                }
            }
        }
    }

    // A lesson that ended shows nothing any more.
    private fun show(state: NameLessonState, self: Job) = synchronized(this) { if (self.isActive) current.value = state }
}

/** Runs every one of [steps], and then throws the first failure. */
private fun closeAll(steps: List<() -> Unit>) {
    val errors = steps.mapNotNull { runCatching(it).exceptionOrNull() }
    val first = errors.firstOrNull() ?: return
    errors.drop(1).forEach(first::addSuppressed)
    throw first
}
