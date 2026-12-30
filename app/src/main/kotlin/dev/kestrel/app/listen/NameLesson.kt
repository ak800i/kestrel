package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.NameSound.Learnable
import dev.kestrel.app.orchestrator.Requests
import dev.kestrel.voice.Utterance
import dev.kestrel.voice.listen.Endpointer
import dev.kestrel.voice.listen.Speech
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.math.sqrt

/** What the page asks the owner to say; [named]: with Kestrel's name. */
data class NamePrompt(val text: String, val named: Boolean)

/** The lesson of the page "Teach Kestrel your voice": the name alone and in short sentences, then sentences without it. */
object NamePrompts {
    private val WITH_NAME = listOf("%s", "%s", "%s, open the settings", "%s", "%s, what time is it?", "Hey %s", "%s", "%s, call my brother")

    // The castle is near "Kestrel" on purpose.
    private val WITHOUT = listOf("Open the door, please", "The castle is closed today", "I will call you tomorrow", "What time is it?")

    /** The prompts of a lesson for [name]. */
    fun of(name: String): List<NamePrompt> = WITH_NAME.map { NamePrompt(it.format(name), named = true) } + WITHOUT.map { NamePrompt(it, named = false) }

    val NAMED: Int = WITH_NAME.size
    val COUNT: Int = WITH_NAME.size + WITHOUT.size
}

/** Why Kestrel did not hear its name (section 8.3). */
enum class NameMiss {
    /** The speech came in too quietly. */
    TOO_QUIET,

    /** The recogniser wrote no word. */
    NO_WORDS,

    /** The recogniser wrote an ordinary word near the name, such as "castle". */
    ORDINARY_WORD,

    /** The recogniser wrote something else. */
    OTHER_WORD,
}

/**
 * What Kestrel made of one try. [heard]: it took the try for one that starts with its name. [paused]: it would also have done
 * so while paused, when the keyword spotter must hear the name. [miss] and [word], what it wrote instead, say why not.
 */
data class NameAnswer(val heard: Boolean, val paused: Boolean, val miss: NameMiss? = null, val word: String? = null) {
    // The word is the owner's (design spec, section 13.5).
    override fun toString() = "NameAnswer(heard=$heard, paused=$paused, miss=$miss)"
}

/** Where the lesson stands. */
enum class NamePhase {
    OFF,

    /** The speech engines load. */
    LOADING,

    /** The page waits for the next of [NamePrompts.of]. */
    TEACHING,

    /** Kestrel looks for what works. */
    LEARNING,

    /** The owner may say the name, and the page says what Kestrel made of it. */
    CHECKING,
}

/** Why no lesson runs. */
enum class NameFailure {
    /** A task or a call has the phone. */
    BUSY,

    /** The microphone or a speech engine failed. */
    FAILED,
}

/**
 * The lesson as the page shows it. [name] is the name that it teaches. [answers] belong to the first prompts of
 * [NamePrompts.of] it, in order. [check] is the last try while [phase] is CHECKING, and [checksHeard] how many of those tries it heard. [faint]: the last sound was no speech for the speech detector. [blocked]: Android silences
 * the microphone.
 */
data class NameLessonState(
    val phase: NamePhase = NamePhase.OFF,
    val answers: List<NameAnswer> = emptyList(),
    val faint: Boolean = false,
    val blocked: Boolean = false,
    val result: NameResult? = null,
    val check: NameAnswer? = null,
    val checksHeard: Int = 0,
    val failure: NameFailure? = null,
    val name: String = CalledNames.KESTREL,
) {
    val prompt: NamePrompt? get() = if (phase == NamePhase.TEACHING) NamePrompts.of(name).getOrNull(answers.size) else null

    // The name may be the owner's own (design spec, section 13.5).
    override fun toString() =
        "NameLessonState($phase, answers=$answers, faint=$faint, blocked=$blocked, result=$result, check=$check, failure=$failure)"
}

/**
 * One lesson with engines that have loaded (design spec, section 8.3). The microphone's thread feeds [accept], and a worker in
 * [context] judges one try at [name] at a time, with [active], what Kestrel has learned of it until now. After the last prompt it learns, hands
 * the result to [store], and goes on with what it learned, so that the owner can check it. With [teach] false it only checks.
 *
 * The recordings live in this object alone, until it has learned from them or [close] ends it. [close] does not close the
 * engines, whose owner closes them after the microphone has stopped.
 */
internal class NameLesson(
    private val engines: NameEngines,
    private val models: String,
    private val name: TaughtName,
    private var active: LearnedName,
    teach: Boolean,
    private val store: suspend (LearnedName) -> Unit,
    scope: CoroutineScope,
    context: CoroutineContext,
) {
    private val current = MutableStateFlow(NameLessonState(if (teach) NamePhase.TEACHING else NamePhase.CHECKING, name = name.text))
    val state: StateFlow<NameLessonState> = current.asStateFlow()

    private sealed interface Work {
        class Said(val speech: Utterance) : Work

        data object Again : Work

        class Restart(val teach: Boolean) : Work

        data object Forget : Work
    }

    private val queue = Channel<Work>(Channel.UNLIMITED)
    private val learner = NameLearner(engines.ear, name)

    // Only the worker uses it.
    private val tries = mutableListOf<NameTry>()
    private val worker: Job = scope.launch(context) {
        for (work in queue) {
            when (work) {
                is Work.Said -> judge(work.speech)
                Work.Again -> if (current.value.phase == NamePhase.TEACHING && tries.isNotEmpty()) {
                    tries.removeAt(tries.lastIndex)
                    current.update { it.copy(answers = it.answers.dropLast(1), faint = false) }
                }
                is Work.Restart -> {
                    tries.clear()
                    current.update { NameLessonState(if (work.teach) NamePhase.TEACHING else NamePhase.CHECKING, blocked = it.blocked, name = name.text) }
                }
                Work.Forget -> {
                    active = LearnedName()
                    current.update { it.copy(result = null, check = null) }
                }
            }
        }
    }

    // Only the microphone's thread uses these. [position] counts the samples since the lesson started.
    private val endpointer = Endpointer()
    private val faint = FaintSound()
    private var position = 0L

    /** Feeds one frame of the microphone. */
    fun accept(frame: FloatArray) {
        val utterances = engines.detector.accept(frame)
        val hears = engines.detector.hearsSpeech
        position += frame.size
        // A sentence may have a pause after the name, as when Kestrel listens; the name alone gets its answer at once.
        val pauses = current.value.prompt?.text?.contains(' ') ?: true
        val ready = endpointer.accept(utterances, emptyList(), hears, position, holdAll = pauses)
        if (current.value.phase != NamePhase.TEACHING && current.value.phase != NamePhase.CHECKING) return
        for (speech in ready) queue.trySend(Work.Said(speech.utterance()))
        if (faint.accept(frame, hears || utterances.isNotEmpty())) current.update { it.copy(faint = true) }
    }

    /** Takes the last answer back, so that the owner can say that prompt again. */
    fun again() {
        queue.trySend(Work.Again)
    }

    /** Starts over, with [teach] or only to check. What Kestrel learned counts until it learns better. */
    fun restart(teach: Boolean) {
        queue.trySend(Work.Restart(teach))
    }

    /** Goes back to Kestrel's defaults, also for the checks that follow. */
    fun forget() {
        queue.trySend(Work.Forget)
    }

    /** Whether Android silences the microphone. */
    fun blocked(on: Boolean) = current.update { it.copy(blocked = on) }

    /** Ends the lesson and drops its recordings. Returns when the engines are no longer in use by the worker. */
    suspend fun close() {
        queue.cancel()
        worker.cancelAndJoin()
        tries.clear()
    }

    private suspend fun judge(speech: Utterance) {
        val state = current.value
        if (state.phase == NamePhase.LEARNING) return
        val tried = NameTry(speech, engines.recognizer.transcribe(speech.samples, engines.boostWords).text)
        val answer = answer(tried)
        if (state.phase == NamePhase.CHECKING) {
            current.update { it.copy(check = answer, checksHeard = it.checksHeard + if (answer.heard) 1 else 0, faint = false) }
            return
        }
        tries += tried
        val prompts = NamePrompts.of(name.text)
        val done = tries.size == prompts.size
        current.update {
            it.copy(phase = if (done) NamePhase.LEARNING else it.phase, answers = it.answers + answer, faint = false)
        }
        if (!done) return
        val (named, others) = tries.withIndex().partition { prompts[it.index].named }
        val result = learner.learn(named.map { it.value }, others.map { it.value }, active, models)
        tries.clear()
        store(result.name)
        active = result.name
        current.update { it.copy(phase = NamePhase.CHECKING, result = result) }
    }

    private fun answer(tried: NameTry): NameAnswer {
        val hearing = learner.hearing(tried, active)
        if (hearing.heard) return NameAnswer(heard = true, paused = hearing.spotted)
        val part = learner.namePart(Requests.nameWords(tried.transcript))
        val miss = when {
            tried.speech.level() < QUIET -> NameMiss.TOO_QUIET
            part.isEmpty() -> NameMiss.NO_WORDS
            name.sound.learnable(part) == Learnable.ORDINARY -> NameMiss.ORDINARY_WORD
            else -> NameMiss.OTHER_WORD
        }
        return NameAnswer(heard = false, paused = false, miss, part.joinToString(" ").takeIf { miss != NameMiss.TOO_QUIET && it.isNotEmpty() })
    }

    private companion object {
        // -45 dBFS: speech near the phone comes in at about -26, and at -43 the A71 heard too little of it (A71 session, plan 3D).
        const val QUIET = 0.0056f

        fun Speech.utterance() = Utterance(startSample, samples, lead, trail)

        fun Utterance.level(): Float = rms(samples, lead, samples.size - trail)
    }
}

/** The root of the mean square of [samples] from [from] until [to]. */
private fun rms(samples: FloatArray, from: Int = 0, to: Int = samples.size): Float {
    if (to <= from) return 0f
    var sum = 0.0
    for (index in from until to) sum += samples[index].toDouble() * samples[index]
    return sqrt(sum / (to - from)).toFloat()
}

/**
 * Notices a sound that ends without the speech detector having heard speech in it, such as the name said too quietly, so that
 * the page can say so and does not just wait. A sound is what stands [ABOVE] times above the quietest level of the last while.
 */
internal class FaintSound {
    private var floor = 0f
    private var loud = 0
    private var calm = 0

    /** Whether such a sound has just ended. [speech]: the speech detector heard speech in [frame] or ended an utterance. */
    fun accept(frame: FloatArray, speech: Boolean): Boolean {
        val level = rms(frame)
        floor = if (floor == 0f) maxOf(level, SILENCE) else level.coerceIn(SILENCE, maxOf(SILENCE, floor * RISE))
        if (speech) {
            loud = 0
            return false
        }
        if (level > floor * ABOVE) {
            loud++
            calm = 0
            return false
        }
        if (++calm < CALM) return false
        return (loud >= SHORTEST).also { loud = 0 }
    }

    private companion object {
        const val SILENCE = 0.0003f
        const val ABOVE = 3f

        // The floor doubles in about a second and a half, so that a louder room becomes the new quiet.
        const val RISE = 1.01f

        // In frames of 20 ms: a sound lasts at least 0.2 s and has ended after 0.7 s without it.
        const val SHORTEST = 10
        const val CALM = 35
    }
}
