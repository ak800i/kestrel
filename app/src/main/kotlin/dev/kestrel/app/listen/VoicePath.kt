package dev.kestrel.app.listen

import dev.kestrel.conversation.channel.QuestionKind
import kotlinx.coroutines.flow.StateFlow

/**
 * The voice channel's way to the Orchestrator (design 11 of sub-project 7), which [Listening] gives: the Orchestrator
 * still decides every word that Kestrel speaks, and runs the answer waits of a question that the voice asks.
 */
internal interface VoicePath {
    /**
     * The voice session's phase ([Listening.sessionPhase]): Kestrel can speak and hear only while it is
     * [SessionPhase.READY], a voice session open with every engine loaded, the recogniser and the voice too (design
     * spec, section 8.5).
     */
    val phase: StateFlow<SessionPhase>

    /**
     * Words came to the voice channel now: returns their arrival number, which the Orchestrator learns in its own order,
     * after every stop that was sent before. A stop of Kestrel's speech after that, by the Orchestrator, as the owner's
     * spoken stop does, or by the owner's [stopSpeaking], also while Kestrel does not speak, keeps them unspoken ([say];
     * decision 10 of sub-project 7; plan 7F).
     */
    fun came(): Long

    /**
     * Says [text], which came as [arrival] ([came]), and shows it on the bar; returns once it has been spoken, stopped or
     * refused, only shown while Kestrel is off, or dropped because a stop came after it. A [final] reply's end opens the
     * follow-up window (design 6.6 of sub-project 7). [question]: the words are the spoken copy of the conversation's
     * question with this number, so that its [withdraw] stops them (plan 7F). [may] is read right before each sentence plays,
     * and once it is false nothing more is spoken (spec 8.4). [done]: it reports a task that is done. True when the voice
     * spoke it and left a part of it out.
     */
    suspend fun say(
        text: String,
        arrival: Long,
        final: Boolean = false,
        question: Int? = null,
        done: Boolean = false,
        may: () -> Boolean = { true },
    ): Boolean

    /**
     * Says [text], a task's progress that came as [arrival] ([came]), only when nothing else of Kestrel's is spoken and
     * nothing waits for the owner (spec 8.9); returns once it has been spoken, stopped or dropped. Cancelling the call ends its
     * speech. [may] is [say]'s.
     */
    suspend fun narrate(text: String, arrival: Long, may: () -> Boolean)

    /** Shows [text] on the bar without speaking it. */
    fun show(text: String)

    /** Asks the conversation's question number [question] of [kind] aloud as [text]. */
    fun ask(question: Int, text: String, kind: QuestionKind)

    /**
     * The guard against another app's audio passed for question [question], just before Kestrel speaks all of it: once it
     * has, a guarded question takes a spoken answer, until another app's audio starts (spec 12.4).
     */
    fun cleared(question: Int)

    /** Says a hand-over's [text], which the bar keeps until the channel releases it. */
    fun handOver(text: String)

    /**
     * The conversation's question number [question] ended, however the owner answered it: the voice no longer waits for its
     * answer, and Kestrel stops speaking it, as it asked it ([ask]) or as its spoken copy ([say]), while the other words go
     * on (plan 7F).
     */
    fun withdraw(question: Int)

    /**
     * The owner's Stop, however it came (plan 7F): the Orchestrator stops Kestrel's speech, and the stop keeps the words
     * that came before it unspoken ([came]), also while Kestrel does not speak.
     */
    fun stopSpeaking()

    /**
     * Sets [action], which runs each time the Orchestrator stops Kestrel's speech (its `Effect.StopSaying`, as for the wake
     * word or the assistant gesture), on its thread; it must return at once. The voice channel stops Kestrel's own voice
     * with it, so that every stop of Kestrel's speech counts for both voices (plan 7F).
     */
    fun onSpeechStopped(action: () -> Unit)

    /**
     * Sets [action], which runs each time Kestrel turns on (`Effect.EndOwnVoice`), on the Orchestrator's thread; it must
     * return at once. The voice channel ends Kestrel's own voice's speech with it: a switch of voice, not a stop (plan 7F).
     */
    fun onKestrelOn(action: () -> Unit)

    /** Whether Kestrel is on now (its mode is not OFF), so that a typed conversation's words go to the voice session. */
    val kestrelOn: Boolean
}
