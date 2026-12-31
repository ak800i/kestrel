package dev.kestrel.conversation.goal

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Interruption
import dev.kestrel.agent.TaskCancellation
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.GoalPort
import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.TraceEntry
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.context.SteeringMessage
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.RoundEnd
import dev.kestrel.safety.Category
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicReference

/**
 * What a goal tells the conversation as its rounds run: its steps, the record's traces, the allowance, steering, touches
 * and its ends.
 */
interface GoalListener {
    val pendingInputs: StateFlow<Int>? get() = null

    /** Step [step] of the running round starts (1, 2, …); for the bar's step (design 10.5). Must not block. */
    fun stepStarted(step: Int)

    /** What the running step does, as it acts (spec 8.9). Must not block. */
    fun doing(text: String)

    /** Something that the goal's record needs; returns once the record holds it and is saved. */
    suspend fun traced(entry: TraceEntry)

    /**
     * The command's first round pinned [pin] (spec 22.5.2; plan 8C): the record takes it as a [TraceEntry.Pinned], in the
     * conversation's order, before every later change of the round, so that neither a touch nor a slow store keeps it
     * from the record. Must not block.
     */
    fun pinned(pin: GuidancePin)

    /** One event of the round's run for the transcript; returns once the conversation has tried to store it (plan 8A). */
    suspend fun event(event: TurnEvent)

    /** The round's run's closing events, queued without waiting (plan 8A). */
    fun lastEvents(events: List<TurnEvent>)

    suspend fun checklist(checklist: Checklist)

    /** The goal's request asked for [categories] (D16). */
    fun allowed(categories: Set<Category>)

    /** The steering that waits changed. */
    fun steeringChanged()

    /** The touch watcher saw the owner's touch. */
    fun touched()

    /**
     * The round's screen turn waits behind the owner's instant command, which goes on ([waits] true), or no longer does
     * (plan 7E): the view says so, for the goal notification, because the bar belongs to the command then. Must not block.
     */
    fun waitsBehindCommand(waits: Boolean)

    /** The round could not use the pinned model [choice] and runs as Auto (spec 22.2.6; plan 8B). Must not block. */
    fun modelFellBack(choice: ModelChoice.Pinned)

    /** The id of the goal's conversation (plan 8H), which a skill offer keeps for its draft's model choice; null without one. */
    val conversationId: String? get() = null

    /** The channel that the conversation's replies follow now (D30), which decides whether a suggestion is asked by voice. */
    fun replyChannel(): InputChannel

    fun ended(end: RoundEnd)
}

/**
 * One goal of the conversation as it runs in this process (design 7 of sub-project 7), across its rounds: the agent's
 * `GoalPort`, whose steering is its [inbox] and whose steps and traces go to its [listener]; its [record]'s number; the
 * [command] number of the input that started or last resumed it; the debug hook's [options] of the latest input that did;
 * and the job of its round, which a touch interrupts (D13) and "stop" cancels.
 */
class RunningGoal(
    val record: Int,
    command: Int,
    options: Map<String, String>,
    steering: List<SteeringMessage>,
    val listener: GoalListener,
    secretTyped: Boolean = false,
    webUsed: Boolean = false,
    screenWaitUsed: Boolean = false,
) : GoalPort {
    @Volatile
    var command: Int = command

    @Volatile
    var options: Map<String, String> = options

    val inbox = SteeringInbox(steering) { listener.steeringChanged() }

    /** The contact names that the newest round's allowance read, for the allowance of the owner's steering. */
    @Volatile
    var knownNames: Set<String> = emptySet()
        internal set

    @Volatile
    internal var job: Job? = null

    // Kestrel's own sentence that replaces the report's reason, as the call backstop's, for the round that the cancel
    // ended; each new round starts without one.
    @Volatile
    internal var stopSentence: String? = null

    // The number of the owner's input that lets the round act now, until the round's next screen turn takes it.
    private val act = AtomicReference<Long?>(null)

    /**
     * The owner's input number [input] lets the round act now: it started or resumed the goal, or ended its hand-over or
     * pause (design 6.5 of sub-project 7). Only the round's next screen turn names it; later turns name none.
     */
    fun actedFor(input: Long) {
        act.set(input)
    }

    /** The input number that lets the round act now, once; null when the round goes on by itself. */
    fun takeAct(): Long? = act.getAndSet(null)

    /** The owner's [message] for the goal's next turn; false once the goal has given its final words (its inbox is closed). */
    fun steer(message: SteeringMessage): Boolean = inbox.add(message)

    /** Stops the round at once; the goal stays open and held (D13). */
    fun interrupt(cause: Interruption) {
        job?.cancel(TaskCancellation(EndReason.INTERRUPTED, cause))
    }

    /** Ends the round with [reason]; [sentence] replaces the report's reason. */
    fun cancel(reason: EndReason, sentence: String? = null) {
        stopSentence = sentence
        job?.cancel(TaskCancellation(reason))
    }

    override val pendingInputs get() = listener.pendingInputs

    override val steeringWaiting: Boolean get() = inbox.waiting

    override fun takeSteering(): List<Steer> = inbox.drain().map { it.steer }

    override fun stepStarted(step: Int) = listener.stepStarted(step)

    override fun doing(text: String) = listener.doing(text)

    override suspend fun checklistChanged(checklist: Checklist) = listener.checklist(checklist)

    // A round of this goal typed a vault value (plan 8E): from the goal's record, and from this process's rounds, for good.
    @Volatile
    private var typed = secretTyped

    override val secretTyped: Boolean get() = typed

    // A round of this goal used a web tool (D55), kept as [typed] is.
    @Volatile
    private var web = webUsed

    override val webUsed: Boolean get() = web

    @Volatile
    override var screenWaitUsed: Boolean = screenWaitUsed
        private set

    override val conversation: String? get() = listener.conversationId

    // The mark is this goal's at once, and the record keeps it before the round dispatches the typing (TaskRun.act).
    override suspend fun traced(entry: TraceEntry) {
        if (entry == TraceEntry.SecretTyped) typed = true
        if (entry == TraceEntry.WebUsed) web = true
        if (entry == TraceEntry.ScreenWaitUsed) screenWaitUsed = true
        listener.traced(entry)
    }

    override suspend fun event(event: TurnEvent) = listener.event(event)

    override fun lastEvents(events: List<TurnEvent>) = listener.lastEvents(events)

    override fun toString(): String = "RunningGoal(record=$record, command=$command, inbox=$inbox)"
}
