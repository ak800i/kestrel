package dev.kestrel.app.listen

import dev.kestrel.voice.listen.MicrophoneWay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The four settings that the page "Hearing you over music" compares, in its order. */
enum class SoundCase(internal val choice: OverSoundChoice) {
    BOTH_OFF(OverSoundChoice(compares = true)),
    CALL_MICROPHONE(OverSoundChoice(callMicrophone = true, compares = true)),
    FILTER(OverSoundChoice(filter = true, compares = true)),
    BOTH_ON(OverSoundChoice(callMicrophone = true, filter = true, compares = true)),
}

/** Why a comparison ended before its end. */
enum class ComparisonProblem { NOTHING_PLAYS, BUSY, FAILED }

/**
 * The comparison as the page shows it. While it runs, [case] is the setting that is tried, and [say] the number of the name that
 * the owner should say now, or 0 while the setting starts. [heard]: how many of [SoundComparison.NAMES] names Kestrel heard with
 * each setting, or null for one that could not work.
 */
data class ComparisonState(
    val case: SoundCase? = null,
    val say: Int = 0,
    val heard: Map<SoundCase, Int?> = emptyMap(),
    val problem: ComparisonProblem? = null,
)

/** What the page's comparison shows and does. */
interface SoundComparing {
    val state: StateFlow<ComparisonState>

    /** Starts over. */
    fun start()

    /** Ends it. The counts so far stay on the page. */
    fun end()
}

/**
 * Compares how well Kestrel hears its name over what the phone plays, with each of the four settings (design spec, section 8.11).
 * The owner says the name when the page asks for it, as often with each setting. A name that Kestrel did not hear within
 * [SAY_MILLIS] counts as missed, also when it noticed no speech at all: a count of what it noticed would leave out exactly the
 * names that the music drowned.
 *
 * It hears with [teaching]'s check of the name, so it needs what that needs and keeps no recording. [tryOut] sets the ways that
 * count meanwhile in place of the owner's switches, which stay as they are, and [now] says whether they work.
 */
internal class SoundComparison(
    private val scope: CoroutineScope,
    private val teaching: NameTeaching,
    private val tryOut: (OverSoundChoice?) -> Unit,
    private val now: StateFlow<HearingNow>,
) : SoundComparing {
    private val current = MutableStateFlow(ComparisonState())
    override val state: StateFlow<ComparisonState> = current.asStateFlow()

    // Guarded by this object.
    private var running: Job? = null

    override fun start() = synchronized(this) {
        val before = running
        before?.cancel()
        running = scope.launch {
            before?.join()
            current.value = ComparisonState(case = SoundCase.BOTH_OFF)
            var problem: ComparisonProblem? = null
            try {
                problem = compare()
            } finally {
                tryOut(null)
                teaching.end()
                val ended = problem.takeIf { currentCoroutineContext().isActive }
                current.update { it.copy(case = null, say = 0, problem = ended) }
            }
        }
    }

    override fun end() = synchronized(this) { running?.cancel() ?: Unit }

    private suspend fun compare(): ComparisonProblem? {
        tryOut(SoundCase.BOTH_OFF.choice)
        // What an earlier check left must not count for this one.
        teaching.end()
        teaching.start(teach = false)
        val lesson = withTimeoutOrNull(LOAD_MILLIS) {
            teaching.lesson.first { it.phase == NamePhase.CHECKING || it.failure != null }
        } ?: return ComparisonProblem.FAILED
        lesson.failure?.let { return if (it == NameFailure.BUSY) ComparisonProblem.BUSY else ComparisonProblem.FAILED }
        for (case in SoundCase.entries) {
            current.update { it.copy(case = case, say = 0) }
            tryOut(case.choice)
            if (withTimeoutOrNull(START_MILLIS) { now.first { it.plays } } == null) return ComparisonProblem.NOTHING_PLAYS
            val works = withTimeoutOrNull(START_MILLIS) { now.first { case.works(it) } } != null
            // The filter needs a moment to find the sound in what the microphone hears.
            if (works) delay(SETTLE_MILLIS)
            val heard = if (works) case.names() else null
            if (teaching.lesson.value.phase != NamePhase.CHECKING || teaching.lesson.value.blocked) return ComparisonProblem.FAILED
            if (!now.value.plays) return ComparisonProblem.NOTHING_PLAYS
            current.update { it.copy(heard = it.heard + (case to heard)) }
        }
        return null
    }

    // How many names Kestrel heard, or null once the check has ended without the owner.
    private suspend fun SoundCase.names(): Int? {
        var heard = 0
        repeat(NAMES) { index ->
            if (!works(now.value) || teaching.lesson.value.blocked) return null
            val before = teaching.lesson.value.checksHeard
            current.update { it.copy(say = index + 1) }
            val next = withTimeoutOrNull(SAY_MILLIS) { teaching.lesson.first { it.checksHeard > before || it.phase != NamePhase.CHECKING } }
            if (!works(now.value) || (next != null && next.phase != NamePhase.CHECKING)) return null
            if (next != null) heard++
            current.update { it.copy(say = 0) }
            delay(PAUSE_MILLIS)
        }
        return heard
    }

    // With both on, either way may be the one that works.
    private fun SoundCase.works(now: HearingNow): Boolean = when (this) {
        SoundCase.BOTH_OFF -> now.way == MicrophoneWay.USUAL && now.filter == FilterNow.OFF
        SoundCase.CALL_MICROPHONE -> now.way == MicrophoneWay.CALL
        SoundCase.FILTER -> now.filter == FilterNow.WORKS && now.way == MicrophoneWay.USUAL
        SoundCase.BOTH_ON -> now.filter == FilterNow.WORKS || now.way == MicrophoneWay.CALL
    }

    companion object {
        /** How many names the owner says with each setting. */
        const val NAMES = 5

        const val LOAD_MILLIS = 60_000L

        /** From the prompt: to say the name, the pause that ends it, and the recogniser's time on a slow phone. */
        const val SAY_MILLIS = 7_000L
        const val PAUSE_MILLIS = 1_000L
        const val START_MILLIS = 6_000L
        const val SETTLE_MILLIS = 4_000L
    }
}
