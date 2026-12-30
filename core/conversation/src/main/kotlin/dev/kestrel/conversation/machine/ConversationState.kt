package dev.kestrel.conversation.machine

import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.conversation.channel.ChannelOutput
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.ConversationSettings
import dev.kestrel.conversation.model.GoalState
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.OwnerInput
import dev.kestrel.conversation.model.RecordRef

/**
 * The conversation's state (design 6.1 of sub-project 7). At most one conversation is open: [id] is null when none is, and
 * the next command opens one. [testMode] was fixed when it opened or was continued, from [safetyTestMode], the Safety
 * page's value now (design 12.4). [commands] counts its records; [command] numbers, in this process, each input that
 * started or resumed a goal or ran a local request. [question] waits for the owner; [continueAsk] is the number of the ask
 * of "Continue the task?" that runs or is about to ([asksContinue]), so that only that ask's question opens and is
 * answered, never an older ask's that a lock or a call cancelled. [replying] is the command whose final reply is being spoken or shown;
 * until the owner is there ([PhoneState.present]), [heldReports] are the goals' final replies, oldest first, and
 * [heldWords] a held goal's round report with how to go on, each waiting for him (design 6.4). [local] is a local request
 * or a switch that runs; [waiting] are the commands and Kestrel's own requests, oldest first, that wait for the goal that
 * "stop" ended or for the local request, and each runs in its turn; [closeAfterWork] closes the conversation once its
 * goal or its local request has ended and its record holds the end, after a change of test mode. [continueAnswer] is the owner's input
 * that answered "Continue the task?", for the round that the question's answer resumes; it goes with the question
 * ([withoutContinue]). [voiceOn] is whether Kestrel is on (its listening
 * mode is not `OFF`, so the voice can speak a question and hear its answer, also in the paused mode); while it is off, a
 * spoken conversation's questions wait as typed ones do (decision 10 of plan 7B). The engine sets it before it restores.
 * [model] is the open conversation's model choice, or, while none is open, the choice that the next one takes (spec
 * 22.2.6; plan 8B). A continued conversation brings its stored choice back, unless the owner chose while the switch ran
 * ([LocalRun.chosen]): his newer choice is kept and stored with it. A restore runs before any input, so no choice comes
 * during it. toString prints no words.
 */
data class ConversationState(
    val id: ConversationId? = null,
    val openedAtWall: Long = 0,
    val testMode: Boolean = true,
    val continuedAtWall: Long? = null,
    val commands: Int = 0,
    val command: Int = 0,
    val goal: GoalState? = null,
    val question: OpenQuestion? = null,
    val continueAsk: Int? = null,
    val continueAnswer: OwnerInput? = null,
    val replyChannel: InputChannel = InputChannel.VOICE,
    val voiceOn: Boolean = true,
    val quiet: QuietClock = QuietClock.Off,
    val composing: Boolean = false,
    val awaiting: Boolean = false,
    val replying: Int? = null,
    val heldReports: List<ChannelOutput.Report> = emptyList(),
    val heldWords: ChannelOutput.Said? = null,
    val local: LocalRun? = null,
    val waiting: List<OwnerInput> = emptyList(),
    val closeAfterWork: Boolean = false,
    val phone: PhoneState = PhoneState(),
    val timers: Timers = Timers(),
    val settings: ConversationSettings = ConversationSettings(),
    val safetyTestMode: Boolean = true,
    val model: ModelChoice = ModelChoice.Auto,
) {
    /**
     * The owner's inputs whose work is still to come: the commands and Kestrel's own requests that wait ([waiting]), and the
     * answer to "Continue the task?" ([continueAnswer]), whose round resumes when the question's own answer comes. A later
     * step starts each one's work, as the `StartGoal`, `ResumeGoal`, `RunLocal` or `SwitchTo` that names it, or drops it.
     */
    val pendingInputs: List<OwnerInput> get() = waiting + listOfNotNull(continueAnswer)

    /** Whether "Continue the task?" is asked or about to be. */
    val asksContinue: Boolean get() = continueAsk != null

    /**
     * The state without "Continue the task?": not asked, with no open question of an ask, and no answer held for the round
     * that it would resume. It is the one way in which an ask ends, so the late answer of an ended ask names no open question.
     */
    internal fun withoutContinue(): ConversationState =
        copy(continueAsk = null, continueAnswer = null, question = question?.takeUnless { it.kind == QuestionKind.CONTINUE_GOAL })
}

/** The open conversation's id: a goal and its records belong to the open conversation only. */
internal val ConversationState.openId: ConversationId get() = checkNotNull(id) { "No conversation is open" }

/** The question that waits for the owner; [replyOpen] once he tapped the card's "Reply…" (design 10.3). */
data class OpenQuestion(val number: Int, val kind: QuestionKind, val replyOpen: Boolean = false)

/**
 * A local request or a switch that runs as [command] for the owner's [input]; [record] is a memory request's record, named
 * with its conversation, so that its end is recorded there whatever is open when the request ends. [cancelled] once
 * "stop" cancelled it. [chosen] is the model that the owner chose while it ran, which the conversation that a switch
 * opens keeps instead of its stored choice (plan 8B).
 */
data class LocalRun(val command: Int, val record: RecordRef?, val input: OwnerInput, val cancelled: Boolean = false, val chosen: ModelChoice? = null)

/**
 * The phone as `PhoneSignals` reports it. [known] once a lock signal (`LOCKED` or `UNLOCKED`) has said whether the phone is
 * locked: `PhoneSignals` gives the phone's state when it starts, so at process start the machine does not know it yet.
 * The owner is [away] while the phone is locked or a call rings or lasts, and [present] once the phone is known to be
 * neither: Kestrel's words for him wait until then. [onLockScreen]: only the lock keeps him away, so the lock screen may say
 * what became of a task (spec 8.4).
 */
data class PhoneState(val locked: Boolean = false, val ringing: Boolean = false, val inCall: Boolean = false, val known: Boolean = false) {
    val away: Boolean get() = locked || ringing || inCall

    val present: Boolean get() = known && !away

    val onLockScreen: Boolean get() = locked && !ringing && !inCall
}

/**
 * Each timer's newest number, so that the end of an older timer changes nothing, as the Orchestrator's timers do, and the
 * newest ask of "Continue the task?" ([continueAsk]), so that an older ask's question changes nothing either.
 */
data class Timers(val quiet: Int = 0, val hold: Int = 0, val handOver: Int = 0, val question: Int = 0, val continueAsk: Int = 0, val wait: Int = 0)

/** The machine's timers: the quiet time (D18), a held goal's 30 minutes (D17), a hand-over's 3 minutes, a typed wait (D21), and a wait for a time that the owner named (main spec 11.7). */
enum class Timer { QUIET, HOLD, HAND_OVER, QUESTION, WAIT }
