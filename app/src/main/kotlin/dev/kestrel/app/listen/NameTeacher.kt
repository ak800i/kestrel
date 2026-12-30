package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.NameSound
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
import kotlin.coroutines.CoroutineContext

/** What the page "Teach Kestrel your voice" shows and does (design spec, sections 8.3 and 15). */
interface NameTeaching {
    val names: Flow<CalledNames>

    val lesson: StateFlow<NameLessonState>

    /** Whether Kestrel still listens for the names from before a change, because a call, a task or a reply needs its session. */
    val pending: StateFlow<Boolean>

    /** Starts a lesson, or with [teach] false only a check of how Kestrel hears its name. A running one starts over. */
    fun start(teach: Boolean)

    /** Takes the last answer back, so that the owner can say it again. */
    fun again()

    /** Ends the lesson and drops its recordings. */
    fun end()

    /**
     * Gives Kestrel the name [text] beside "Kestrel", in place of the one that it had, and says why not when [NameCheck]
     * refuses it. Nothing of the lessons for "Kestrel" goes.
     */
    suspend fun call(text: String): NameRefusal?

    /** Goes back to "Kestrel" alone, as Kestrel hears it by default. */
    suspend fun forget()
}

/** Where Kestrel keeps its names (design spec, section 13.4). */
internal interface NameStore {
    val names: Flow<CalledNames>

    /** Keeps what a lesson taught of "Kestrel". */
    suspend fun keepLearned(learned: LearnedName)

    /** Keeps the owner's own name for Kestrel, and what a lesson taught of it. */
    suspend fun keepOwn(own: OwnName)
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

/**
 * Runs one lesson at a time in [scope] (design spec, section 8.3), as the borrower of Kestrel's microphone and engines
 * (`Listening.lend`): [lend] runs its block with them, cancels it when the owner starts Kestrel, and returns false when a task
 * or a call has the phone. The lesson loads the engines with [open] and gives the frames of [microphone] to a [NameLesson],
 * until [end], a failure or the owner's start. Then it closes everything, the recordings with it, and Kestrel listens again
 * as before, with what it learned. It teaches the owner's own name for Kestrel when he gave it one, and otherwise
 * "Kestrel". The lesson works in [context], and the
 * close, which waits for calls in progress, in [closing]. [releasing] runs a block that loads and
 * closes engines, and gives their memory back after it. [store] keeps Kestrel's names and what it learned; [models] names the
 * speech models, [check] checks a new name, and [ordinaryWords] are the words that a lesson never learns for it. [reopen]
 * opens the voice session again, so that it knows a change of the names, and calls its block when it has to wait
 * (`Listening.reopen`).
 */
internal class NameTeacher(
    private val scope: CoroutineScope,
    private val store: NameStore,
    private val check: NameCheck,
    private val ordinaryWords: suspend () -> Set<String>,
    private val models: suspend () -> String,
    private val lend: suspend (suspend () -> Unit) -> Boolean,
    private val reopen: suspend (waits: () -> Unit) -> Unit,
    private val open: suspend () -> NameEngines,
    private val microphone: () -> Microphone,
    private val releasing: suspend (suspend () -> Unit) -> Unit,
    private val report: (String, Throwable) -> Unit,
    private val context: CoroutineContext = Dispatchers.Default,
    private val closing: CoroutineContext = Dispatchers.IO,
) : NameTeaching {
    override val names: Flow<CalledNames> get() = store.names

    private val current = MutableStateFlow(NameLessonState())
    override val lesson: StateFlow<NameLessonState> = current.asStateFlow()
    private val waiting = MutableStateFlow(false)
    override val pending: StateFlow<Boolean> = waiting.asStateFlow()

    // Guarded by this object. [running] is the lesson whose engines have loaded, and [reopening] the newest change's reopening.
    private var job: Job? = null
    private var reopening: Job? = null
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

    override suspend fun call(text: String): NameRefusal? {
        try {
            check.refusal(text)?.let { return it }
            // The same name again keeps what Kestrel learned of it.
            if (CalledNames.nameKey(text) == store.names.first().ownKey) return null
            store.keepOwn(OwnName(text.trim(), place = check.isPlace(text)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Giving Kestrel another name", e)
            return NameRefusal.FAILED
        }
        listenAgain()
        return null
    }

    override suspend fun forget() {
        val own = store.names.first().own
        store.keepLearned(LearnedName())
        store.keepOwn(OwnName())
        val lesson = synchronized(this) { running }
        // A lesson for "Kestrel" goes on with its defaults, and one for a name that is gone ends.
        if (lesson != null && own == null) lesson.forget() else listenAgain()
    }

    // An open voice session keeps the names that it loaded with. It opens again when a lesson that runs has ended, and
    // otherwise by itself, at once or when nothing needs it any more; [pending] says so until then.
    private fun listenAgain() = synchronized(this) {
        reopening?.cancel()
        waiting.value = false
        if (job?.isActive == true) {
            end()
        } else {
            reopening = scope.launch {
                val self = currentCoroutineContext().job
                reopen { showWaiting(true, self) }
                showWaiting(false, self)
            }
        }
    }

    // A reopening that a newer change replaced shows nothing any more.
    private fun showWaiting(on: Boolean, self: Job) = synchronized(this) { if (self.isActive) waiting.value = on }

    private suspend fun run(teach: Boolean, self: Job) {
        try {
            show(NameLessonState(NamePhase.LOADING), self)
            val lent = lend { releasing { teach(teach, self) } }
            // The lesson itself ends only by a cancellation or a failure, so here the owner has started Kestrel.
            show(NameLessonState(failure = NameFailure.BUSY.takeUnless { lent }), self)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Teaching Kestrel its name", e)
            show(NameLessonState(failure = NameFailure.FAILED), self)
        }
    }

    private suspend fun teach(teach: Boolean, self: Job) {
        val microphone = microphone()
        val failure = CompletableDeferred<Exception>()
        val engines = open()
        // The lesson's worker is a child, so that a failure of the recogniser ends the lesson too.
        coroutineScope {
            val lesson = try {
                val names = store.names.first()
                val taught = names.ownKey?.let { TaughtName(names.shown, it, NameSound(it, ordinaryWords())) } ?: TaughtName.KESTREL
                val keep: suspend (LearnedName) -> Unit = { learned -> names.own?.let { store.keepOwn(OwnName(it, learned, names.place)) } ?: store.keepLearned(learned) }
                NameLesson(engines, models(), taught, names.taught.name, teach, keep, this, context)
            } catch (e: Throwable) {
                withContext(NonCancellable + closing) { engines.close() }
                throw e
            }
            try {
                microphone.start(lesson::accept) { failure.complete(it) }
                synchronized(this@NameTeacher) {
                    self.ensureActive()
                    running = lesson
                }
                launch { microphone.silenced.collect(lesson::blocked) }
                launch { lesson.state.collect { show(it, self) } }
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
