package dev.kestrel.conversation.engine

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.OpenWait
import dev.kestrel.agent.goal.ResumeCause
import dev.kestrel.agent.goal.TraceEntry
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.OwnerPort
import dev.kestrel.agent.port.PermissionEnd
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.channel.ChannelOutput
import dev.kestrel.conversation.channel.ConversationOwner
import dev.kestrel.conversation.channel.OwnerChannel
import dev.kestrel.conversation.channel.TakenOutput
import dev.kestrel.conversation.context.RecordBuilder
import dev.kestrel.conversation.context.RecordCondenser
import dev.kestrel.conversation.context.RecordText
import dev.kestrel.conversation.context.SteeringMessage
import dev.kestrel.conversation.goal.GoalListener
import dev.kestrel.conversation.goal.GoalRunner
import dev.kestrel.conversation.goal.PendingInputs
import dev.kestrel.conversation.goal.RoundPlan
import dev.kestrel.conversation.goal.RunningGoal
import dev.kestrel.conversation.goal.SkillStart
import dev.kestrel.conversation.local.LocalOutcome
import dev.kestrel.conversation.local.LocalRequests
import dev.kestrel.conversation.local.RecordedOwner
import dev.kestrel.conversation.machine.ConversationEffect
import dev.kestrel.conversation.machine.ConversationEvent
import dev.kestrel.conversation.machine.ConversationMachine
import dev.kestrel.conversation.machine.ConversationState
import dev.kestrel.conversation.machine.MachineStep
import dev.kestrel.conversation.machine.OwnerAct
import dev.kestrel.conversation.machine.QuietClock
import dev.kestrel.conversation.machine.Timer
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.ConversationSettings
import dev.kestrel.conversation.model.ConversationSnapshot
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.GoalState
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.model.OwnerInput
import dev.kestrel.conversation.model.PhoneSignal
import dev.kestrel.conversation.model.ProcessEnd
import dev.kestrel.conversation.model.RecordRef
import dev.kestrel.conversation.model.RoundEnd
import dev.kestrel.conversation.store.ConversationStore
import dev.kestrel.conversation.store.PastUnavailableException
import dev.kestrel.conversation.transcript.PendingEvent
import dev.kestrel.conversation.transcript.RecordEvents
import dev.kestrel.conversation.transcript.RunLifecycle
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.conversation.transcript.TranscriptQueue
import dev.kestrel.conversation.transcript.TranscriptStore
import dev.kestrel.providers.chat.Part
import dev.kestrel.safety.Category
import dev.kestrel.safety.TaskAllowance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The conversation as it runs (design 5.3 and 6 of sub-project 7). Its loop, one coroutine of [scope], applies
 * [machine] to events one at a time and performs each step's effects in order; anything that takes time (a goal's
 * round, a local request, "Continue the task?", a channel's output, a write to the store) runs in a coroutine of its
 * own and comes back as an event or a message, so that no input waits for the store. The loop keeps the open
 * conversation's records and gives the writer its snapshot at every change; the writer stores the snapshots, the closes
 * and the switches in order, and a round's trace waits until the record that holds it is saved, so that the record
 * survives the end of Kestrel's process (design 6.7), and a round's search, the search of a past conversation and
 * "delete history" wait until the writer has stored every write queued before them. The machine's timers are deadlines
 * on the clock that counts the phone's sleep ([ConversationClock.sinceBootMillis]): before it handles any message, an
 * input and a signal too, the loop ends every timer whose deadline has passed, and a coroutine's `delay`, which stops
 * while the phone sleeps, only wakes it; [timers] says how each timer ends, which in release builds is always at its
 * deadline ([TimerSource.REAL]), and a device test's source may hold a timer until the test ends it; [alarm] wakes the phone
 * for the end of a wait for a time that the owner named (main spec 11.7). Work that the
 * machine waits for gets its end on every path, also when its effect failed. Outputs are shown in order; each is taken
 * by its channels as the engine emits it (`OwnerChannel.take`), so that a stop of Kestrel's speech drops the outputs
 * that wait behind the one that plays (plan 7B's decision 10; plan 7F), and the end of a final reply's `show` is the
 * machine's `ReplyShown`. [view] is what the voice rules, the screen, the goal service and the hooks read. [restore]
 * must run once at process start; inputs wait for it. [report] gets a failure by its class. [kestrelOn] is whether
 * Kestrel is on, from listening's one source (`Listening.kestrelOn`); the machine's `Voice` event mirrors it. Every act
 * of the owner's that lets a goal's round act comes with its number among his inputs, an input with its own and a tap
 * on a card with the one that `:app` took as the tap reached Kestrel (plan 7F), so that the screen's turn can tell
 * whether it came after an instant command started (design 6.5); the engine numbers nothing itself. [onStep] sees every
 * step, for the hooks' tags (plan 7D): every effect that starts work under a new command number (`StartGoal`,
 * `ResumeGoal`, `RunLocal`, `SwitchTo`, and `EndLocal` for "new conversation", which has no work) carries the owner's
 * input that asked for it.
 *
 * The transcript (spec 22.2; plan 8A): every line that the open conversation's records gain ([RecordEvents]) and every
 * event of its goal's runs join the [TranscriptQueue] over [transcript] in the order in which they came. At each step the
 * loop takes them for the write that follows the step's save, so that their conversation's row exists, and the writer
 * appends them, as the queue's rules say: the events of an open conversation whose save failed wait for its next save, a
 * failed append goes again before the newer events, and the events of a conversation that a deletion took are left out.
 * A trace or a run's event returns once its save and its events were tried, so that what a run did before the end of
 * Kestrel's process is stored. While a switch or the settings page's "Delete history" holds the writes, the events wait
 * with them. A run's events go to their own conversation also after it closed, so that every run of this process gets its
 * end; the runs that the end of an earlier process cut get an interrupted end when their conversation is restored or
 * continued ([TranscriptStore.closeUnfinished]; plan 8B). [mayTalk] is whether Kestrel may speak unasked now (`:app`'s
 * `TalkBackConditions`; spec 8.4), read as each typed reply and each narration comes. The screenshots that the open conversation's runs send stay in
 * memory until each run's end or the conversation's close ([screenshot]; plan 8B), and the conversation's model choice is
 * the state's, which each round's plan reads when it starts.
 */
class ConversationEngine(
    private val scope: CoroutineScope,
    private val store: ConversationStore,
    private val transcript: TranscriptStore,
    private val goals: GoalRunner,
    private val local: LocalRequests,
    channels: Map<InputChannel, OwnerChannel>,
    permissions: (List<String>) -> PermissionEnd,
    private val settings: Flow<ConversationSettings>,
    private val testMode: Flow<Boolean>,
    private val kestrelOn: StateFlow<Boolean>,
    private val clock: ConversationClock,
    private val report: (String, Throwable) -> Unit,
    private val machine: ConversationMachine = ConversationMachine { ConversationId.random() },
    private val onStep: (ConversationEvent, ConversationState, MachineStep) -> Unit = { _, _, _ -> },
    private val timers: TimerSource = TimerSource.REAL,
    private val alarm: WakeAlarm = WakeAlarm.NONE,
    private val mayTalk: () -> Boolean = { true },
    private val pendingInputs: PendingInputs = PendingInputs(),
) {
    private sealed interface Message {
        class Event(val event: ConversationEvent) : Message

        /** A change of record [record] of [conversation]; [done] completes once it is saved. */
        class Change(
            val conversation: ConversationId,
            val record: Int,
            val change: (CommandRecord) -> CommandRecord,
            val done: CompletableDeferred<Unit>?,
        ) : Message

        data object Save : Message

        /** Step [step] of the running round of record [record] of [conversation] started; it only changes the view. */
        class Step(val conversation: ConversationId, val record: Int, val step: Int) : Message

        /** The running round of record [record] of [conversation] does [text] now (spec 8.9). */
        class Doing(val conversation: ConversationId, val record: Int, val text: String) : Message

        /**
         * The running round of record [record] of [conversation] waits behind the owner's instant command, or no longer
         * ([waits]); it only changes the view (plan 7E).
         */
        class BehindCommand(val conversation: ConversationId, val record: Int, val waits: Boolean) : Message

        /** The wake-up of [timer]'s deadline of number [number] came. */
        class Wake(val timer: Timer, val number: Int) : Message

        /** The writer could not save the open conversation: the next step saves it again. */
        data object SaveFailed : Message

        /**
         * The switch's transaction ended: [snapshot] is the open conversation now, or it was gone (null), or the store
         * [failed]. [chosen] is the conversation that it opened as it was before, for a "stop" that came meanwhile.
         */
        class Reopened(val snapshot: ConversationSnapshot?, val chosen: ConversationSnapshot?, val closing: ConversationSnapshot?, val failed: Boolean) : Message

        /** The deletion of the past conversation [id] (plan 7F); [done] gets how it ended. */
        class DeletePast(val id: ConversationId, val done: CompletableDeferred<PastDeletion>) : Message

        /**
         * The end of the quiet time, only when [open] holds for the open conversation's id at this step of the loop; [done]
         * gets whether it did (plan 7G).
         */
        class EndQuietTimeIf(val open: (ConversationId) -> Boolean, val done: CompletableDeferred<Boolean>) : Message

        /** Ends the open question's or the hand-over's wait at once; [done] gets the timer that it ended, or null (plan 9B). */
        class EndWait(val done: CompletableDeferred<Timer?>) : Message

        /**
         * The "stop" [input], only when a goal is open or Kestrel's own request runs and [open] holds for the open
         * conversation's id, null while none is open, at this step of the loop; [done] gets whether it was given (plan 7G).
         */
        class StopIf(val input: OwnerInput, val open: (ConversationId?) -> Boolean, val done: CompletableDeferred<Boolean>) : Message

        /**
         * An event of the running round's run, for record [record] of [conversation]; [done], when the run waits, completes
         * once its batch was tried. A run's closing events come without [done] (`GoalPort.lastEvents`).
         */
        class Turn(val conversation: ConversationId, val record: Int, val event: TranscriptEvent, val done: CompletableDeferred<Unit>?) : Message

        /** The settings page's "Delete history" after its own question; [done] gets how it ended. */
        class DeleteHistory(val done: CompletableDeferred<HistoryDeletion>) : Message

        /**
         * The page's deletion ended, [deleted] or not; [closing] is the conversation that the request closed. [settled] once
         * the loop counted the end; only the loop reads and sets it.
         */
        class HistoryDeletionEnded(val deleted: Boolean, val closing: ConversationSnapshot?, val done: CompletableDeferred<HistoryDeletion>) : Message {
            var settled = false
        }
    }

    // What the writer does with the store, in the loop's order, beside the loop.
    private sealed interface Write {
        /**
         * Stores [snapshot], and then writes [events] (plan 8A); the traces and events in [saved] wait until both were
         * tried. The commands in [ended] ended in the snapshot, which holds their goals no more (plan 8C).
         */
        class Save(
            val snapshot: ConversationSnapshot,
            val saved: List<CompletableDeferred<Unit>>,
            val events: List<PendingEvent> = emptyList(),
            val ended: List<CommandEnds.Ended> = emptyList(),
        ) : Write

        /** Stores conversation [id], which a restore closed at once, closed as the store holds it, without [ended]'s goals. */
        class CloseStored(val id: ConversationId, val ended: List<CommandEnds.Ended>) : Write

        /**
         * Stores [closing] closed, without [ended]'s goals (plan 8C), and opens [id] in one transaction (D23), and then ends
         * [id]'s runs that the end of an earlier process cut, other than the [running] runs of this process (plan 8B).
         */
        class Reopen(
            val id: ConversationId,
            val closing: ConversationSnapshot?,
            val nowWall: Long,
            val testMode: Boolean,
            val running: Set<String>,
            val ended: List<CommandEnds.Ended>,
        ) : Write

        /** Deletes the past conversation [id] (plan 7F); [done] gets how it ended. */
        class DeletePast(val id: ConversationId, val done: CompletableDeferred<PastDeletion>) : Write

        /** Completes [done] once every write before it is stored. */
        class Barrier(val done: CompletableDeferred<Unit>) : Write

        /** Writes [events] to the transcript; the traces and events in [stored] wait until they were tried (plan 8A). */
        class Events(val events: List<PendingEvent>, val stored: List<CompletableDeferred<Unit>>) : Write
    }

    /** How timer [number] ends, and the coroutine that wakes the loop for it. */
    private sealed class Deadline(val number: Int, val wake: Job) {
        /** At [atMillis] on the clock that counts sleep. */
        class At(number: Int, val atMillis: Long, wake: Job) : Deadline(number, wake)

        /** When the timer source ends it ([TimerEnd.Held]); [wake] waits for that. */
        class Held(number: Int, wake: Job) : Deadline(number, wake)
    }

    private val inbox = Channel<Message>(Channel.UNLIMITED)
    private val outputs = Channel<Emitted>(Channel.UNLIMITED)
    private val writes = Channel<Write>(Channel.UNLIMITED)
    private val started = CompletableDeferred<Unit>()
    private val outcomes = LinkedHashMap<Int, CommandOutcome>()

    @Volatile
    private var state = ConversationState()

    // The open conversation's records and the conversation that they belong to, the running goal, the jobs of a local
    // request and of "Continue the task?", the timers' deadlines, whether the snapshot needs saving and the traces that
    // wait for that save: only the loop changes them.
    private val records = mutableListOf<CommandRecord>()
    private var recordsOf: ConversationId? = null

    // The owner's tap on a hand-over's card also reaches it, from the round's own coroutine, while the round runs (plan 7F).
    @Volatile
    private var running: RunningGoal? = null
    private var localJob: Job? = null
    private var continueJob: Job? = null
    private val deadlines = LinkedHashMap<Timer, Deadline>()
    private var dirty = false
    private val unsaved = mutableListOf<CompletableDeferred<Unit>>()

    // Spec 22.5.2 (plan 8C): a command's pin ends only once the store no longer holds its goal, also when a write failed
    // or the conversation was deleted.
    private val ends = CommandEnds(goals::commandEnded, report)

    // The transcript's events on their way to the store (plan 8A): the loop adds and takes them, the writer writes them.
    private val transcriptQueue = TranscriptQueue(transcript, report)

    // The runs of this process, their screenshots and the closing of cut runs (plan 8B): the loop gives it the events and
    // the closes, the screen reads the screenshots.
    private val runs = RunLifecycle(transcript, clock::wallMillis, report)

    // While the writer switches to a past conversation, the conversation that the switch closes is not saved again: a later
    // save of it would open it again. [switchEnd] is the switch's end only while the machine takes it, so that a "stop"
    // that came meanwhile can undo it; no copy of a conversation stays once the switch has ended.
    private var switching = false

    // The past conversation that the running switch opens, which no deletion may take (plan 7F).
    private var switchingTo: ConversationId? = null

    // The keep-sets of the pending "Delete all" requests (plan 7F, review M1): the loop adds each step's open conversation to
    // every one of them, and the request's coroutine and the store read them, under this list's lock.
    private val keeping = mutableListOf<MutableSet<ConversationId>>()

    // "Delete all" as it stands, and the one that runs, under [allPast]'s lock (review B-M4 of plan 7F).
    private val allPast = MutableStateFlow<AllPastDeletion>(AllPastDeletion.Idle)
    private var allPastRun: Deferred<PastDeletion>? = null
    private var switchEnd: Message.Reopened? = null

    // While the settings page's "Delete history" runs, no write reaches the writer, so that none comes between the writer's
    // barrier that the deletion waits for and the deletion: the open conversation's changes wait as during a switch
    // ([persist]), and the closes, the switches and their undoing wait in [heldWrites], in their order, until the deletion ended.
    private var deletions = 0
    private val heldWrites = mutableListOf<Write>()

    // The running round's newest step, which the view and the snapshot add to the goal's earlier steps (design 10.5).
    private var roundStep: Int? = null

    // What the running round does now, for the view, and which of it Kestrel says (spec 8.9).
    private var roundDoing: String? = null
    private val narration = Narration()

    // The narration that is being said, which belongs to the round that acts: it ends as soon as that round no longer acts.
    private var narrating: Job? = null

    // Whether the running round waits behind the owner's instant command, for the view (plan 7E).
    private var roundBehindCommand = false

    // How many ledger lines the running goal's record held when its round started; the round's report replaces the rest.
    private var roundLedgerFrom = 0

    /** The owner as goals and the conversation talk to him; the hooks read its open question, confirmation and hand-over. */
    val owner = ConversationOwner(
        channels,
        permissions,
        kestrelOn,
        { ConversationOwner.Routing(state.replyChannel, state.settings.speakTypedReplies && mayTalk()) },
        // Design 6.5: a tap on a hand-over's card lets the running round act now, as "Kestrel, continue" does (plan 7F).
        acted = { act -> running?.actedFor(act) },
    ) {
        post(ConversationEvent.Dialogue(it))
    }

    private val published = MutableStateFlow(ConversationView())

    val view: StateFlow<ConversationView> = published.asStateFlow()

    /** What [restore] found, for the hook `conversation-control do=restore-check`; null before it ran. */
    @Volatile
    var restored: RestoreResult? = null
        private set

    init {
        scope.launch {
            started.await()
            for (message in inbox) handle(message)
        }
        scope.launch {
            started.await()
            for (emitted in outputs) show(emitted)
        }
        scope.launch {
            started.await()
            for (write in writes) write(write)
        }
        scope.launch {
            combine(settings, testMode) { conversations, test -> ConversationEvent.SettingsChanged(conversations, test) }.collect { post(it) }
        }
        scope.launch {
            kestrelOn.collect { on -> post(ConversationEvent.Voice(on)) }
        }
    }

    /**
     * At process start, before any input: reads the open conversation and applies design 6.7's rules to it, with how the
     * previous process ended ([previous], which `:app` reads from Android's exit records; plan 7E).
     */
    suspend fun restore(previous: ProcessEnd = ProcessEnd.Other): RestoreResult {
        check(!started.isCompleted) { "restore() runs once, before any input" }
        try {
            process(ConversationEvent.SettingsChanged(settings.first(), testMode.first()))
            process(ConversationEvent.Voice(kestrelOn.value))
            val snapshot = try {
                store.open()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Reading the open conversation", e)
                null
            }
            if (snapshot != null) {
                runs.closeCut(snapshot.id, running = emptySet())
                load(snapshot)
            }
            process(ConversationEvent.Restored(snapshot, previous))
            val found = when {
                snapshot == null -> RestoreResult.NOTHING
                state.id == null -> RestoreResult.CLOSED
                state.goal == null -> RestoreResult.OPEN
                state.goal?.ending != null -> RestoreResult.GOAL_ENDED
                else -> RestoreResult.GOAL_HELD
            }
            restored = found
            return found
        } finally {
            started.complete(Unit)
        }
    }

    /** Any thread; never blocks. */
    fun submit(input: OwnerInput) {
        pendingInputs.change(true)
        post(ConversationEvent.Input(input))
    }

    fun signal(signal: PhoneSignal) = post(ConversationEvent.Signal(signal))

    /** The touch watcher saw the owner's touch during a goal (D13). */
    fun touched() = post(ConversationEvent.Touched)

    /**
     * Android refused to start the goal service for the goal of command [command], the view's `command` when the start was
     * asked (plan 7E; design 10.6 of sub-project 7). Any thread; never blocks.
     */
    fun backgroundRefused(command: Int) = post(ConversationEvent.BackgroundRefused(command))

    /**
     * Returns once [restore] has run, with the restored conversation in [view] (plan 7E): a tap on the goal notification
     * that started Kestrel's process is judged against the restored goal, not against the empty view before it.
     */
    suspend fun awaitRestored() = started.await()

    /**
     * Whether a command whose goal ended still waits for its pin's end, or is handing it to the goal environment now
     * (spec 22.5.2; [CommandEnds.ending]). A goal leaves [view] before its pin ends, once its conversation's next write has
     * stored that end, and the environment then lets go of what the pin kept in the store, so a reader who must know that
     * the store is no longer written for an ended goal, such as the device tests' guard of the owner's store, waits until
     * this is false too. Any thread.
     */
    val commandsEnding: Boolean get() = ends.ending()

    /** The conversation screen's field holds text while the screen is in front (design 6.2). */
    fun composing(active: Boolean) = post(ConversationEvent.Composing(active))

    /** Kestrel waits for a command after "Kestrel" alone, the side key or the microphone button (design 6.2). */
    fun awaitingCommand(active: Boolean) = post(ConversationEvent.Awaiting(active))

    /** The owner tapped "Reply…" on question [question]'s card (design 10.3). */
    fun replyOpened(question: Int) = post(ConversationEvent.ReplyOpened(question))

    /** The owner tapped "Speak" on question [question]'s card, and Kestrel starts to listen for his answer (spec 12.4). */
    fun answerAloud(question: Int) = post(ConversationEvent.AnswerAloud(question))

    /** The hook `conversation-control do=expire` (design 14.4). */
    fun endQuietTime() = post(ConversationEvent.EndQuietTime)

    /** The conversation screen's model picker (spec 22.2.6; plan 8B): [choice] counts from the next round. Any thread. */
    fun chooseModel(choice: ModelChoice) = post(ConversationEvent.ModelChosen(choice))

    /** The screenshot that call [call] of run [run] sent, while that run lives (spec 22.2.1; plan 8B). Any thread. */
    fun screenshot(run: String, call: String): Part.Image? = runs.image(run, call)

    /**
     * The hook `agent-answer --es answer timeout` (plan 9B): ends the open question's or the hand-over's wait at once, as its
     * timer's end would (a question as silence, a hand-over as expired), and answers which timer it ended, or null when
     * neither waits. Any thread.
     */
    suspend fun endWait(): Timer? {
        val done = CompletableDeferred<Timer?>()
        inbox.send(Message.EndWait(done))
        return done.await()
    }

    /**
     * The hook `conversation-control do=expire-typed` (plan 7G): ends the quiet time as [endQuietTime] does, but only when
     * [open] holds for the open conversation's id. The loop checks it between the machine's steps, where every step's
     * watcher has already run, so no input of the owner's can come between the check and the end. Returns whether [open]
     * held, so that the conversation got the end, which closes it only while its quiet clock runs, as with [endQuietTime];
     * false without an open conversation. Waits for [restore].
     */
    suspend fun endQuietTimeIf(open: (ConversationId) -> Boolean): Boolean {
        val done = CompletableDeferred<Boolean>()
        inbox.send(Message.EndQuietTimeIf(open, done))
        return done.await()
    }

    /**
     * The hook `goal-control do=stop-typed` (plan 7G): gives the conversation [input], a "stop", but only while there is
     * work for it to end, a goal or Kestrel's own request (remember, forget, "save that as", delete history or a switch
     * with its question), and [open] holds for the open conversation's id, or for null while none is open, as while a
     * switch asks before it moves into a past conversation. The loop checks both between the machine's steps, as
     * [endQuietTimeIf] does, so the work of a conversation that the owner opened or continued is never stopped. The machine
     * gives the stop to the request first, as to the owner's "stop". Returns whether the input was given. Waits for
     * [restore].
     */
    suspend fun stopIf(input: OwnerInput, open: (ConversationId?) -> Boolean): Boolean {
        require(input.intent == InputIntent.Stop) { "Only a stop is given this way" }
        val done = CompletableDeferred<Boolean>()
        inbox.send(Message.StopIf(input, open, done))
        return done.await()
    }

    /**
     * The settings page's "Delete history" after the page's own question (design 9.7 of sub-project 7; plan 7D): deletes
     * what a yes to "delete history" deletes and closes the open conversation, with no reply on a channel. While a goal is
     * open or one of Kestrel's own requests runs, it leaves everything alone, as "delete history" by voice does. Waits for
     * [restore].
     */
    suspend fun deleteHistory(): HistoryDeletion {
        val done = CompletableDeferred<HistoryDeletion>()
        inbox.send(Message.DeleteHistory(done))
        return done.await()
    }

    /**
     * Deletes the past conversation [id] (design 9.5 of sub-project 7; plan 7F): the loop checks it between the machine's
     * steps, and the writer deletes it after the writes that the loop gave it before, so that no save or switch of the
     * loop's comes between: [PastDeletion.OPEN] when [id] is the open conversation now, or the one that a running switch
     * opens, which stays. Waits for [restore].
     */
    suspend fun deletePast(id: ConversationId): PastDeletion {
        val done = CompletableDeferred<PastDeletion>()
        inbox.send(Message.DeletePast(id, done))
        return done.await()
    }

    /**
     * Deletes every past conversation (design 9.5; plan 7F), but none that is open at some moment between this call and
     * the deletion's transaction: the one that is open now, and each that the owner starts or continues meanwhile, also
     * when it closes before the deletion runs (review M1). The loop adds each to this call's keep-set ([keeping]) before it
     * queues any write of it, and the store reads the set under its lock. The deletion waits at the writer's barrier until
     * every write that the loop queued before it is stored, so that a conversation that closed before the owner asked is
     * deleted too, and then runs beside the inbox and the writer, never in them: the store may wait minutes for its index
     * to be read or rebuilt, and the conversation goes on meanwhile (review N2). It runs in the engine's scope, so that a
     * caller that goes away stops nothing, and the outcome comes back to the caller once it is done. While one runs, a
     * second call deletes nothing again: it waits for the running one and gets its outcome; [allPastDeletion] says which
     * stands (review B-M4).
     */
    suspend fun deleteAllPast(): PastDeletion = synchronized(allPast) {
        allPastRun?.takeIf { it.isActive } ?: run {
            allPast.value = AllPastDeletion.Running
            // The keep-set holds the conversation that is open now before this call returns: the coroutine may start a
            // little later, on another thread, after a step of the loop has closed it (Task 3's review M1).
            val keep = HashSet<ConversationId>()
            synchronized(keeping) {
                state.id?.let(keep::add)
                keeping.add(keep)
            }
            scope.async {
                stored()
                val outcome = deleteAllPastNow { synchronized(keeping) { keep.toSet() } }
                allPast.value = AllPastDeletion.Ended(outcome)
                outcome
            }.also { deletion ->
                // Also when the coroutine never starts, because the engine's scope ended first.
                deletion.invokeOnCompletion { synchronized(keeping) { keeping.removeAll { it === keep } } }
                allPastRun = deletion
            }
        }
    }.await()

    /** "Delete all past conversations" as it stands in this process: none yet, running, or how the last one ended. */
    val allPastDeletion: StateFlow<AllPastDeletion> = allPast.asStateFlow()

    /** How command [command] ended, among the newest [MAX_OUTCOMES]. */
    fun outcome(command: Int): CommandOutcome? = synchronized(outcomes) { outcomes[command] }

    private fun post(event: ConversationEvent) {
        inbox.trySend(Message.Event(event))
    }

    // Every deadline that has passed ends its timer before the message, so that an input after the phone slept finds the
    // quiet time or a hold over.
    private fun handle(message: Message) {
        try {
            expire()
            when (message) {
                is Message.Event -> process(message.event)
                is Message.Change -> change(message)
                Message.Save -> {
                    dirty = true
                    persist()
                }
                is Message.Step -> if (message.conversation == recordsOf && running?.record == message.record) {
                    val first = roundStep == null && state.goal?.rounds == 1
                    roundStep = message.step
                    // The last step's words are over with it: this step may do something else, or only read.
                    roundDoing = null
                    publish()
                    // Spec 8.9: the round's waits are over and nothing refused it, so the owner hears that his words were heard.
                    if (first && acts() && state.replyChannel == InputChannel.VOICE) emit(ChannelOutput.Said(ConversationTexts.ON_IT))
                }
                is Message.Doing -> if (message.conversation == recordsOf && running?.record == message.record) {
                    roundDoing = message.text
                    publish()
                    narrate(message.text)
                }
                is Message.BehindCommand -> if (message.conversation == recordsOf && running?.record == message.record) {
                    roundBehindCommand = message.waits
                    publish()
                }
                is Message.Wake -> woken(message)
                Message.SaveFailed -> dirty = true
                is Message.Reopened -> reopened(message)
                is Message.DeletePast -> deletion(message)
                is Message.EndQuietTimeIf -> endQuietTimeIf(message)
                is Message.EndWait -> endWait(message)
                is Message.StopIf -> stopIf(message)
                is Message.Turn -> {
                    turn(message)
                    persist()
                }
                is Message.DeleteHistory -> deleteHistory(message.done)
                is Message.HistoryDeletionEnded -> deletionEnded(message)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("The conversation", e)
            settle(message)
        } finally {
            if (message is Message.Event && message.event is ConversationEvent.Input) pendingInputs.change(false)
            ((message as? Message.Event)?.event as? ConversationEvent.Dialogue)?.let { owner.heard(it.event) }
            // A trace never waits for a save that a failure skipped.
            unsaved.forEach { it.complete(Unit) }
            unsaved.clear()
        }
    }

    // The step's effects run against the state before it ([before]) where they need the conversation that it leaves; the
    // view shows the step also when an effect failed.
    private fun process(event: ConversationEvent) {
        val before = state
        val step = machine.next(before, event, clock.wallMillis())
        onStep(event, before, step)
        commandEnded(before, step.state)
        state = step.state
        // Before the step's own words and questions, which never wait behind progress (spec 8.9).
        if (!acts()) narrating?.cancel()
        // The end of a wait that is over changes nothing, but its alarm would still wake the phone.
        if (state.goal?.phase != GoalPhase.WAITING) deadlines.remove(Timer.WAIT)?.wake?.cancel()
        // Before any write of this step is queued: a pending "Delete all" keeps every conversation that is open meanwhile.
        step.state.id?.let { id -> synchronized(keeping) { keeping.forEach { it += id } } }
        try {
            for (effect in step.effects) {
                try {
                    perform(effect, before)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed(effect, e)
                }
            }
            if (state.goal == null) running = null
            persist()
        } finally {
            publish()
        }
    }

    // A goal leaves the state only when its command has ended for good (the machine's endGoal), so the command's record,
    // read before the step's effects can close the conversation, waits for the write that stores that end.
    private fun commandEnded(before: ConversationState, after: ConversationState) {
        val goal = before.goal ?: return
        val id = before.id ?: return
        if (after.id == id && after.goal?.record == goal.record) return
        val record = records.getOrNull(goal.record - 1)?.takeIf { recordsOf == id && it.pin != null } ?: return
        ends.noted(id, record)
    }

    private fun perform(effect: ConversationEffect, before: ConversationState) {
        when (effect) {
            is ConversationEffect.StartGoal -> startGoal(effect)
            is ConversationEffect.ResumeGoal -> resumeGoal(effect)
            is ConversationEffect.SteerGoal -> steering(effect)
            // The pause is a wait for the owner, which starts now; the round's turn goes once its step can act no more
            // (design 6.5 of sub-project 7; plan 7E).
            ConversationEffect.PauseGoal -> {
                owner.pause()
                goals.paused()
            }
            is ConversationEffect.ResumePausedGoal -> {
                effect.act?.let(::actedFor)
                goals.resumed()
                owner.resume()
            }
            is ConversationEffect.InterruptGoal -> running?.interrupt(effect.cause)
            is ConversationEffect.CancelGoal -> running?.cancel(effect.reason, effect.sentence)
            is ConversationEffect.EndHeldGoal -> endHeld(effect.reason, effect.sentence)
            is ConversationEffect.AskAloud -> owner.askAloud(effect.question, effect.aloud)
            is ConversationEffect.AnswerQuestion -> owner.answer(effect.number, effect.answer, effect.leftScreen, effect.source)
            is ConversationEffect.EndHandOver -> {
                effect.act?.let(::actedFor)
                owner.endHandOver(effect.number, effect.end)
            }
            is ConversationEffect.EndWait -> {
                effect.act?.let(::actedFor)
                owner.endWait(effect.number, effect.end)
            }
            is ConversationEffect.RetimeWait -> owner.retimeWait(effect.number)
            is ConversationEffect.AskContinueGoal -> askContinue(effect.ask)
            ConversationEffect.CancelContinueQuestion -> continueJob?.cancel()
            is ConversationEffect.Output -> emit(effect.output, effect.forOwner)
            is ConversationEffect.AddLine -> edit(effect.conversation, effect.record) {
                RecordBuilder.line(it, effect.kind, if (effect.kind.owners) RecordText.of(effect.text) else effect.text, effect.channel)
            }
            is ConversationEffect.EndRecord -> endRecord(effect)
            is ConversationEffect.RunLocal -> runLocal(effect)
            ConversationEffect.CancelLocal -> localJob?.cancel()
            is ConversationEffect.EndLocal -> remember(CommandOutcome(effect.command, TaskReport(effect.end), effect.answer))
            is ConversationEffect.SwitchTo -> switchTo(effect.id, before)
            is ConversationEffect.OpenSwitched -> load(effect.snapshot)
            ConversationEffect.UndoSwitch -> undoSwitch()
            is ConversationEffect.StartTimer -> startTimer(effect)
            is ConversationEffect.Close -> close(effect, before)
            ConversationEffect.Persist -> dirty = true
        }
    }

    // Work that the machine waits for gets its end also when its effect failed, so that the goal or the request ends with
    // Kestrel's words for a failure, and "stop" and the next command still work.
    private fun failed(effect: ConversationEffect, error: Exception) {
        report("A conversation's effect", error)
        when (effect) {
            is ConversationEffect.StartGoal -> couldNot(effect.command, EndReason.KESTREL_ERROR)
            is ConversationEffect.ResumeGoal -> couldNot(effect.command, EndReason.KESTREL_ERROR)
            is ConversationEffect.EndHeldGoal -> state.goal?.let { couldNot(it.command, effect.reason) }
            is ConversationEffect.RunLocal -> post(ConversationEvent.LocalEnded(effect.command, LocalOutcome.Reply(ConversationTexts.COULD_NOT)))
            is ConversationEffect.SwitchTo -> post(ConversationEvent.Switched(null, ConversationTexts.COULD_NOT, failed = true))
            else -> Unit
        }
    }

    // Design 6.5: the owner's act lets the running round act now, so its next screen turn may have an instant command that
    // he started before it cancelled. The act's number is its input's, or his tap's (plan 7F).
    private fun actedFor(act: OwnerAct) {
        act.number?.let { running?.actedFor(it) }
    }

    // The record's end and answer, and then a verified goal's suggestions, so that the turn ends with them in the transcript
    // (spec 22.8.1; plan 8E): after the answer and every line said before it.
    private fun endRecord(effect: ConversationEffect.EndRecord) {
        edit(effect.conversation, effect.record) { RecordBuilder.ended(it, effect.end, effect.answer) }
        if (effect.suggestions.isNotEmpty()) turn(Message.Turn(effect.conversation, effect.record, TranscriptEvent.Suggested(effect.suggestions), done = null))
    }

    private fun couldNot(command: Int, end: EndReason) = ended(RoundEnd(command, TaskReport(end), ConversationTexts.COULD_NOT, ConversationTexts.COULD_NOT))

    private fun startGoal(effect: ConversationEffect.StartGoal) {
        val id = checkNotNull(state.id) { "A goal starts in an open conversation" }
        // Spec 22.6.3 (plan 8F): only a typed command starts a skill with its `/`; by voice there is no slash. The skill's
        // name is its author's words, never the owner's (spec 22.5.4; fix 93): the record keeps it apart, and its request,
        // which the allowance, the owner's words and the routine matcher read, is only the task after it.
        val start = SkillStart.parse(effect.text)?.takeIf { effect.input.channel == InputChannel.TEXT }
        val request = start?.task ?: effect.text
        newRecord(id, effect.record, effect.input.channel, request, start?.name)
        val goal = RunningGoal(effect.record, effect.command, effect.input.options, emptyList(), listener(id, effect.record))
        goal.actedFor(effect.input.id)
        running = goal
        roundStep = null
        roundDoing = null
        narration.started()
        roundBehindCommand = false
        roundLedgerFrom = 0
        owner.startWork()
        goals.run(scope, goal, plan(id, goal, request, resume = null), owner)
    }

    // Whether the goal's round acts now, and nothing of it waits for the owner or has begun to end.
    private fun acts(): Boolean = state.goal?.let { it.phase == GoalPhase.ACTING && it.ending == null } == true && state.question == null

    // Spec 8.9: progress is said while the task acts and only then, beside the outputs' queue, because words that waited in it
    // would be old. A narration that the voice can't say at once is dropped, and the next one waits its time all the same. The
    // loop cancels it in the step that ends the round's acting ([process]), also before it began, so that it is never said late.
    private fun narrate(doing: String) {
        if (!acts() || !state.settings.speakProgress || !mayTalk() || narrating?.isActive == true) return
        val words = narration.next(doing, clock.sinceBootMillis()) ?: return
        narrating = scope.launch {
            try {
                owner.narrate(words)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Saying a task's progress", e)
            }
        }
    }

    // Design 7.6: a held goal's next round, with the options of the input that resumed it (a yes on the card keeps the
    // latest); a steering message that resumes it reaches the run through the inbox, after the round's request was built
    // from the records.
    private fun resumeGoal(effect: ConversationEffect.ResumeGoal) {
        val id = checkNotNull(state.id) { "A goal resumes in an open conversation" }
        val held = checkNotNull(state.goal) { "Only an open goal resumes" }
        val record = goalRecord(id, held)
        val goal = running ?: restoredGoal(id, held.record, effect.command, emptyList(), record).also { running = it }
        goal.command = effect.command
        effect.input?.let { goal.options = it.options }
        (effect.input?.id ?: effect.tap)?.let(goal::actedFor)
        val plan = plan(id, goal, record.request, effect.cause, effect.wait)
        effect.steer?.let { steer(id, goal, SteeringMessage.of(it.text, it.channel)) }
        roundStep = null
        roundDoing = null
        roundBehindCommand = false
        roundLedgerFrom = record.ledger.size
        owner.startWork()
        goals.run(scope, goal, plan, owner)
    }

    // Design 7.3: the message waits for the goal's next turn, and "Got it." says so, aloud when he spoke it. A goal that has given its final words
    // takes no more: Kestrel says at once that the message came too late, and the record keeps it as such. The message's
    // record form is made once, here, where it arrives (review of plan 7B: C1).
    private fun steering(effect: ConversationEffect.SteerGoal) {
        val id = checkNotNull(state.id) { "Steering reaches a goal of the open conversation" }
        val message = SteeringMessage.of(effect.text, effect.channel)
        val goal = running
        if (goal != null && steer(id, goal, message)) {
            emit(if (effect.channel == InputChannel.VOICE) ChannelOutput.Said(ConversationTexts.GOT_IT) else ChannelOutput.Shown(ConversationTexts.GOT_IT))
            return
        }
        state.goal?.let { open -> edit(id, open.record) { RecordBuilder.line(it, LineKind.OWNER_TOO_LATE, message.recorded, message.channel) } }
        emit(ChannelOutput.Said(ConversationTexts.cameTooLate(message)))
    }

    // The record holds a message that the goal's inbox took, in its record's form, and its verbs join the allowance (D16);
    // false when the inbox took none, because the goal has given its final words.
    private fun steer(id: ConversationId, goal: RunningGoal, message: SteeringMessage): Boolean {
        if (!goal.steer(message)) return false
        edit(id, goal.record) { record ->
            val steered = RecordBuilder.line(record, LineKind.OWNER_STEERED, message.recorded, message.channel)
            RecordBuilder.allowed(steered, TaskAllowance.from(message.steer.text, goal.knownNames).categories)
        }
        return true
    }

    // The inbox closes with the goal's final words; what waited in it is named in them as too late.
    private fun endHeld(reason: EndReason, sentence: String?) {
        val held = checkNotNull(state.goal) { "Only an open goal ends" }
        val record = goalRecord(checkNotNull(state.id) { "A goal belongs to an open conversation" }, held)
        ended(goals.endHeld(held.command, record, running?.inbox?.close().orEmpty(), reason, sentence))
    }

    private fun goalRecord(id: ConversationId, goal: GoalState): CommandRecord =
        checkNotNull(records.getOrNull(goal.record - 1)?.takeIf { recordsOf == id }) { "The goal's record is missing" }

    private fun ended(end: RoundEnd) {
        remember(CommandOutcome(end.command, end.report, end.answer))
        post(ConversationEvent.GoalEnded(end))
    }

    // "Continue the task?" for the machine's ask [ask], through the owner's dialogue, whose own answer, with its question's
    // number, resumes or ends the goal on the machine (GoalRules.dialogue). A failed ask ends as an answer of nothing,
    // which is silence for the ask that runs; an older ask's question, which a lock or a call cancelled, changes nothing.
    private fun askContinue(ask: Int) {
        continueJob?.cancel()
        continueJob = scope.launch {
            try {
                owner.askContinue(ask)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Asking to continue the goal", e)
            }
        }
    }

    // The request's job starts atomically, as a goal's round does (`GoalRunner.run`): a "stop" that the loop takes before
    // the job first runs still reaches its body, whose first act ends it, so that `LocalEnded` comes on every path.
    @OptIn(DelicateCoroutinesApi::class)
    private fun runLocal(effect: ConversationEffect.RunLocal) {
        val id = state.id
        val record = effect.record
        val asked: OwnerPort = if (id != null && record != null) {
            newRecord(id, record, effect.input.channel, effect.request.words.orEmpty())
            RecordedOwner(owner) { entry -> changeAndWait(id, record) { RecordBuilder.traced(it, entry, state.replyChannel) } }
        } else {
            owner
        }
        owner.startWork()
        // A request that deletes every conversation ends the commands that waited when it started (CommandEnds.waitingNow).
        val waiting = ends.waitingNow()
        localJob = scope.launch(start = CoroutineStart.ATOMIC) {
            val outcome = try {
                currentCoroutineContext().ensureActive()
                local.run(effect.request, asked, owner, effect.input.options, ::stored)
            } catch (e: CancellationException) {
                post(ConversationEvent.LocalEnded(effect.command, LocalOutcome.Quiet))
                throw e
            } catch (e: Exception) {
                report("A local request", e)
                LocalOutcome.Reply(ConversationTexts.COULD_NOT)
            }
            if (outcome is LocalOutcome.Deleted) ends.deleted(waiting)
            post(ConversationEvent.LocalEnded(effect.command, outcome))
        }
    }

    private fun endWait(message: Message.EndWait) {
        val timer = WAITS.firstOrNull { it in deadlines }
        if (timer != null) endTimer(timer, deadlines.getValue(timer))
        message.done.complete(timer)
    }

    private fun endQuietTimeIf(message: Message.EndQuietTimeIf) {
        val id = state.id
        if (id == null || !message.open(id)) {
            message.done.complete(false)
            return
        }
        process(ConversationEvent.EndQuietTime)
        message.done.complete(true)
    }

    private fun stopIf(message: Message.StopIf) {
        val works = state.goal != null || state.local?.cancelled == false
        if (!works || !message.open(state.id)) {
            message.done.complete(false)
            return
        }
        process(ConversationEvent.Input(message.input))
        message.done.complete(true)
    }

    // Design 9.5 of sub-project 7: the open conversation is never a past one, nor is the one that a running switch opens.
    // The writer deletes the others after the writes that the loop gave it before, so that no save or switch comes after;
    // while the settings page's "Delete history" runs, the deletion waits with the other writes ([send]).
    private fun deletion(message: Message.DeletePast) {
        if (message.id == state.id || message.id == switchingTo) {
            message.done.complete(PastDeletion.OPEN)
        } else {
            send(Write.DeletePast(message.id, message.done))
        }
    }

    // While the index of past conversations cannot be read, the store deletes nothing and says so; it is no failure. A failure
    // of the archive is reported by its class.
    // The store then holds no conversation but the kept ones and its open row, so the commands of every other conversation
    // end: their goals went with it, or the store never held them because each of their writes failed. A command of the
    // open row, which a failed close left open with its goal, waits (review m1 of the re-check of plan 8C's fix rounds).
    private suspend fun deleteAllPastNow(keep: () -> Set<ConversationId>): PastDeletion = try {
        val deletion = store.deleteClosed(keep)
        val kept = keep()
        ends.deleted { it !in kept && it != deletion.open }
        PastDeletion.DELETED
    } catch (e: PastUnavailableException) {
        PastDeletion.UNAVAILABLE
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report("Deleting past conversations", e)
        PastDeletion.FAILED
    }

    // D23: the writer closes the open conversation into the list and opens the chosen one, in one transaction of the store.
    private fun switchTo(id: ConversationId, before: ConversationState) {
        val closing = before.id?.takeIf { it == recordsOf }?.let { snapshot(before, open = false) }
        switching = true
        switchingTo = id
        send(Write.Reopen(id, closing, clock.wallMillis(), state.safetyTestMode, runs.running(), closing?.let { ends.take(it.id) }.orEmpty()))
    }

    // The machine decides what the switch's end means (a "stop" may have cancelled it); the records of the conversation
    // that it opened become the open ones only by its effect (OpenSwitched).
    private fun reopened(message: Message.Reopened) {
        switching = false
        switchingTo = null
        val opened = message.snapshot
        val sentence = when {
            message.failed -> ConversationTexts.COULD_NOT
            opened == null -> ConversationTexts.GONE
            else -> ConversationTexts.backIn(ConversationTexts.day(opened.openedAtWall, clock.zone()))
        }
        switchEnd = message
        try {
            process(ConversationEvent.Switched(opened, sentence, failed = message.failed))
        } finally {
            switchEnd = null
        }
    }

    // A "stop" came while the store switched: the conversation that the switch opened is stored closed as it was, and the
    // one that was open, whose records the engine kept, open again.
    private fun undoSwitch() {
        val end = checkNotNull(switchEnd) { "Only a switch's end undoes it" }
        end.chosen?.let { send(Write.Save(it, emptyList())) }
        end.closing?.let { send(Write.Save(it.copy(open = true), emptyList())) }
    }

    // Design 9.7: the page's question stands for the conversation's. The open conversation closes unkept at once, and the
    // deletion runs beside the loop, as "delete history" by voice does, after the writer's barrier ([stored]): so a save
    // that still waits is deleted too. No write reaches the writer until it ended ([send]), so a command after the request
    // opens a conversation that stays. A switch is the end of one of Kestrel's own requests, whose run lasts until the
    // switch ended, so the request is refused then too. The job starts atomically, so that its end comes back on every path.
    private fun deleteHistory(done: CompletableDeferred<HistoryDeletion>) {
        if (state.goal != null || state.local != null) {
            done.complete(HistoryDeletion.REFUSED)
            return
        }
        try {
            val closing = state.id?.takeIf { it == recordsOf }?.let { snapshot(state, open = false) }
            // Only the commands that wait now end with the deletion: one that a command after the request ends belongs to
            // a conversation that stays, whose held write stores it (plan 8C).
            val waiting = ends.waitingNow()
            process(ConversationEvent.HistoryDeleted)
            deletions++
            scope.launch(start = CoroutineStart.ATOMIC) {
                var deleted = false
                try {
                    deleted = local.deleteAll(::stored)
                    if (deleted) ends.deleted(waiting)
                } finally {
                    inbox.trySend(Message.HistoryDeletionEnded(deleted, closing, done))
                }
            }
        } catch (e: Throwable) {
            done.complete(HistoryDeletion.FAILED)
            throw e
        }
    }

    // When nothing was deleted, the conversation that the request closed stays, closed, as any close keeps it. Then the
    // writes that waited go to the writer in their order, and the open conversation's changes are written.
    private fun deletionEnded(message: Message.HistoryDeletionEnded) {
        if (message.settled) return
        message.settled = true
        deletions--
        try {
            if (!message.deleted) message.closing?.let { send(Write.Save(it, emptyList(), ended = ends.take(it.id))) }
            if (deletions == 0) {
                heldWrites.forEach { writes.trySend(it) }
                heldWrites.clear()
            }
        } finally {
            message.done.complete(if (message.deleted) HistoryDeletion.DELETED else HistoryDeletion.FAILED)
        }
        persist()
    }

    // The page's request and the end of its deletion are settled also when their message failed before or while it was
    // handled, so that the page never waits for ever and no write stays held.
    private fun settle(message: Message) {
        try {
            when (message) {
                is Message.DeleteHistory -> message.done.complete(HistoryDeletion.FAILED)
                is Message.HistoryDeletionEnded -> deletionEnded(message)
                is Message.DeletePast -> message.done.complete(PastDeletion.FAILED)
                is Message.EndQuietTimeIf -> message.done.complete(false)
                is Message.EndWait -> message.done.complete(null)
                is Message.StopIf -> message.done.complete(false)
                is Message.Turn -> message.done?.complete(Unit)
                else -> Unit
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("The conversation", e)
        }
    }

    // A close, a switch or its undoing for the writer; while the settings page's "Delete history" runs, it waits in
    // [heldWrites].
    private fun send(write: Write) {
        if (deletions > 0) heldWrites += write else writes.trySend(write)
    }

    private fun startTimer(effect: ConversationEffect.StartTimer) {
        deadlines.remove(effect.timer)?.wake?.cancel()
        deadlines[effect.timer] = when (val end = timers.start(effect.timer, effect.millis)) {
            is TimerEnd.After -> {
                val at = clock.sinceBootMillis() + end.millis
                Deadline.At(effect.number, at, wake(effect.timer, effect.number, at))
            }
            is TimerEnd.Held -> Deadline.Held(
                effect.number,
                scope.launch {
                    end.ended.await()
                    inbox.trySend(Message.Wake(effect.timer, effect.number))
                },
            )
        }
    }

    // Only a wake-up: a coroutine's delay does not count the time that the phone sleeps, so the loop reads the deadline.
    // The alarm of a wait for a time goes with the job.
    private fun wake(timer: Timer, number: Int, at: Long): Job {
        val job = scope.launch {
            delay(at - clock.sinceBootMillis())
            inbox.trySend(Message.Wake(timer, number))
        }
        if (timer == Timer.WAIT) {
            val takeBack = alarm.set(at) { inbox.trySend(Message.Wake(timer, number)) }
            job.invokeOnCompletion { takeBack() }
        }
        return job
    }

    // Every timer whose deadline has passed ends, the earliest first; the end of an older timer changes nothing. A held
    // timer has no deadline.
    private fun expire() {
        while (true) {
            val now = clock.sinceBootMillis()
            val (timer, deadline) = deadlines.entries
                .mapNotNull { (timer, deadline) -> (deadline as? Deadline.At)?.takeIf { it.atMillis <= now }?.let { timer to it } }
                .minByOrNull { (_, deadline) -> deadline.atMillis } ?: return
            endTimer(timer, deadline)
        }
    }

    // A held timer ends at its wake-up. A wake-up that came before its deadline, by the clock that counts sleep, waits again.
    private fun woken(message: Message.Wake) {
        when (val deadline = deadlines[message.timer]?.takeIf { it.number == message.number } ?: return) {
            is Deadline.Held -> endTimer(message.timer, deadline)
            is Deadline.At -> deadlines[message.timer] = Deadline.At(deadline.number, deadline.atMillis, wake(message.timer, deadline.number, deadline.atMillis))
        }
    }

    private fun endTimer(timer: Timer, deadline: Deadline) {
        deadlines.remove(timer)
        deadline.wake.cancel()
        process(ConversationEvent.TimerEnded(timer, deadline.number))
    }

    // A conversation that closes is stored closed: as it was before this step, with every record that the step ended, or,
    // when a restore closed it at once, as the store holds it.
    private fun close(effect: ConversationEffect.Close, before: ConversationState) {
        if (effect.keep && recordsOf == effect.id) {
            val ended = ends.take(effect.id)
            send(if (before.id == effect.id) Write.Save(snapshot(before, open = false), emptyList(), ended = ended) else Write.CloseStored(effect.id, ended))
        }
        if (recordsOf == effect.id) {
            records.clear()
            recordsOf = null
        }
        runs.closed(effect.id)
        running = null
        dirty = false
        deadlines.remove(Timer.QUIET)?.wake?.cancel()
    }

    private fun change(message: Message.Change) {
        try {
            val index = message.record - 1
            if (message.conversation == recordsOf && index in records.indices) {
                val before = records[index]
                records[index] = message.change(before)
                queue(message.conversation, message.record, RecordEvents.changed(before, records[index]))
                dirty = true
            }
        } finally {
            message.done?.let(unsaved::add)
        }
        persist()
        publish()
    }

    private suspend fun changeAndWait(conversation: ConversationId, record: Int, change: (CommandRecord) -> CommandRecord) {
        val done = CompletableDeferred<Unit>()
        inbox.send(Message.Change(conversation, record, change, done))
        done.await()
    }

    private suspend fun turnAndWait(conversation: ConversationId, record: Int, event: TranscriptEvent) {
        val done = CompletableDeferred<Unit>()
        inbox.send(Message.Turn(conversation, record, event, done))
        done.await()
    }

    // [events] of record [record] of [conversation], for the writer, in the order in which they came (plan 8A).
    private fun queue(conversation: ConversationId, record: Int, events: List<TranscriptEvent>) {
        val at = clock.wallMillis()
        events.forEach { transcriptQueue.add(PendingEvent(conversation, record, it, at)) }
    }

    // A run's event is stored in its own conversation, also when it comes after that conversation closed or was left by a
    // switch, as a stopped run's closing events do, so that every run of this process gets its end (plan 8B); the store
    // leaves out the events of a conversation that a deletion took. Only the open conversation's runs keep their
    // screenshots, and every run's end lets go of its own. The run waits, as a trace does, until the writes of this step
    // were tried.
    private fun turn(message: Message.Turn) {
        message.done?.let(unsaved::add)
        runs.event(message.conversation, open = message.conversation == recordsOf, message.event)
        queue(message.conversation, message.record, listOf(message.event))
    }

    // A new record for [request], started with the skill [skill]'s `/`; the earlier records but the newest are condensed
    // once (design 8.3).
    private fun newRecord(id: ConversationId, number: Int, channel: InputChannel, request: String, skill: String? = null) {
        if (recordsOf != id) {
            records.clear()
            recordsOf = id
        }
        val earlier = RecordCondenser.condense(records.toList())
        records.clear()
        records.addAll(earlier)
        val opened = RecordBuilder.started(number, clock.wallMillis(), channel, RecordText.of(request), skill)
        records += opened
        queue(id, number, RecordEvents.started(opened))
        dirty = true
    }

    // A record is named with its conversation, so that a step that ends a goal and closes its conversation still ends the
    // goal's record before the close stores it.
    private fun edit(conversation: ConversationId, record: Int, change: (CommandRecord) -> CommandRecord) {
        val index = record - 1
        if (recordsOf != conversation || index !in records.indices) return
        val before = records[index]
        records[index] = change(before)
        queue(conversation, record, RecordEvents.changed(before, records[index]))
        dirty = true
    }

    private fun plan(id: ConversationId, goal: RunningGoal, text: String, resume: ResumeCause?, wait: OpenWait? = null): RoundPlan = RoundPlan(
        record = records[goal.record - 1],
        earlier = records.take(goal.record - 1),
        text = text,
        resume = resume,
        testMode = state.testMode,
        continuedAtWall = state.continuedAtWall,
        limits = state.settings.roundLimits,
        options = goal.options,
        self = RecordRef(id, goal.record),
        zone = clock.zone(),
        waiting = goal.inbox.pending().size,
        stored = ::stored,
        model = state.model,
        wait = wait,
    )

    private fun load(snapshot: ConversationSnapshot) {
        records.clear()
        records.addAll(snapshot.records)
        recordsOf = snapshot.id
        dirty = false
        running = snapshot.goal?.let { goal ->
            restoredGoal(snapshot.id, goal.record, 0, snapshot.steering.map(SteeringMessage::restored), snapshot.records.getOrNull(goal.record - 1))
        }
    }

    private fun restoredGoal(id: ConversationId, number: Int, command: Int, steering: List<SteeringMessage>, record: CommandRecord?) = RunningGoal(
        number, command, emptyMap(), steering, listener(id, number),
        secretTyped = record?.secretTyped == true,
        webUsed = record?.webUsed == true,
        screenWaitUsed = record?.screenWaitUsed == true,
    )

    private fun listener(conversation: ConversationId, record: Int): GoalListener = object : GoalListener {
        override val pendingInputs = this@ConversationEngine.pendingInputs.pending

        override val conversationId: String = conversation.value

        override fun stepStarted(step: Int) {
            inbox.trySend(Message.Step(conversation, record, step))
        }

        override fun doing(text: String) {
            inbox.trySend(Message.Doing(conversation, record, text))
        }

        // Data that the run traces before its round's first model step is the replayed routine's (plan 7A).
        override suspend fun traced(entry: TraceEntry) = changeAndWait(conversation, record) {
            RecordBuilder.traced(it, entry, state.replyChannel, routine = roundStep == null, stepsBefore = state.goal?.stepsBefore ?: 0)
        }

        // A pin that the inbox cannot take fails here, so that the round ends it at once (GoalRunner).
        override fun pinned(pin: GuidancePin) {
            inbox.trySend(Message.Change(conversation, record, { RecordBuilder.traced(it, TraceEntry.Pinned(pin), state.replyChannel) }, null)).getOrThrow()
        }

        override suspend fun checklist(checklist: Checklist) = changeAndWait(conversation, record) { RecordBuilder.checklist(it, checklist) }

        override suspend fun event(event: TurnEvent) = turnAndWait(conversation, record, TranscriptEvent.Run(event))

        override fun lastEvents(events: List<TurnEvent>) {
            events.forEach { inbox.trySend(Message.Turn(conversation, record, TranscriptEvent.Run(it), done = null)) }
        }

        override fun allowed(categories: Set<Category>) {
            inbox.trySend(Message.Change(conversation, record, { RecordBuilder.allowed(it, categories) }, null))
        }

        override fun steeringChanged() {
            inbox.trySend(Message.Save)
        }

        override fun touched() = this@ConversationEngine.touched()

        override fun waitsBehindCommand(waits: Boolean) {
            inbox.trySend(Message.BehindCommand(conversation, record, waits))
        }

        override fun modelFellBack(choice: ModelChoice.Pinned) = post(ConversationEvent.ModelFellBack(conversation, choice))

        override fun replyChannel(): InputChannel = view.value.replyChannel

        // The round's report holds every ledger line of the round, also those that its traces missed (plan 7A); the record
        // takes them before the machine sees the end.
        override fun ended(end: RoundEnd) {
            inbox.trySend(
                Message.Change(conversation, record, { current ->
                    if (running?.record == record) RecordBuilder.roundEnded(current, roundLedgerFrom, end.report.ledger, end.report.acted) else current
                }, null),
            )
            this@ConversationEngine.ended(end)
        }
    }

    /**
     * At each step of the loop, the open conversation's snapshot goes to the writer when it changed, and with it the
     * transcript's events that came since the last step (plan 8A), which the writer writes after the save, so that their
     * conversation's row exists. The traces and events that wait are released once their save and events were tried, or at
     * once when nothing is written. While a switch runs, the conversation that it closes is not saved, and while the
     * settings page's "Delete history" runs, nothing is saved until it ended; the events wait in the queue too.
     */
    private fun persist() {
        val waiting = unsaved.toList()
        unsaved.clear()
        if (switching || deletions > 0) {
            waiting.forEach { it.complete(Unit) }
            return
        }
        val current = state
        val id = current.id
        val saves = dirty && id != null && recordsOf == id
        dirty = false
        val events = transcriptQueue.take()
        when {
            saves -> writes.trySend(Write.Save(snapshot(current, open = true), waiting, events, ends.take(checkNotNull(id))))
            events.isNotEmpty() -> writes.trySend(Write.Events(events, waiting))
            else -> waiting.forEach { it.complete(Unit) }
        }
    }

    // The writer: a save that fails is reported, and the loop saves the open conversation again at its next step. After
    // each save it tells the transcript's queue how the save ended, and the queue writes the events that came with the
    // write, or those that the save let go (plan 8A).
    private suspend fun write(write: Write) {
        when (write) {
            is Write.Save -> try {
                val snapshot = write.snapshot
                val stored = try {
                    store.save(snapshot)
                    transcriptQueue.saved(snapshot.id, snapshot.open)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    report("Saving the conversation", e)
                    transcriptQueue.saveFailed(snapshot.id, snapshot.open)
                    if (snapshot.open) inbox.trySend(Message.SaveFailed)
                    false
                }
                ends.written(snapshot.id, write.ended, stored)
                transcriptQueue.write(write.events)
            } finally {
                write.saved.forEach { it.complete(Unit) }
            }
            is Write.CloseStored -> {
                val stored = try {
                    store.get(write.id)?.let {
                        store.save(it.copy(open = false, goal = null, steering = emptyList()))
                        transcriptQueue.saved(write.id, open = false)
                    }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    report("Closing the conversation", e)
                    false
                }
                ends.written(write.id, write.ended, stored)
                transcriptQueue.write(emptyList())
            }
            is Write.Barrier -> write.done.complete(Unit)
            is Write.Events -> try {
                transcriptQueue.write(write.events)
            } finally {
                write.stored.forEach { it.complete(Unit) }
            }
            // The chosen conversation is read as it was first, so that a "stop" that comes while the store switches can put
            // it back.
            is Write.Reopen -> {
                val (chosen, opened) = try {
                    val chosen = store.get(write.id)
                    chosen to store.reopen(write.id, write.closing, write.nowWall, write.testMode)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    report("Continuing a conversation", e)
                    write.closing?.let { ends.written(it.id, write.ended, stored = false) }
                    inbox.trySend(Message.Reopened(null, null, null, failed = true))
                    return
                }
                // The switch stored both conversations in its transaction, or neither when the chosen one was gone or open.
                write.closing?.let { ends.written(it.id, write.ended, stored = opened != null) }
                if (opened != null) {
                    write.closing?.let { transcriptQueue.saved(it.id, open = false) }
                    transcriptQueue.saved(write.id, open = true)
                    runs.closeCut(write.id, write.running)
                }
                transcriptQueue.write(emptyList())
                inbox.trySend(Message.Reopened(opened, chosen, write.closing, failed = false))
            }
            is Write.DeletePast -> write.done.complete(
                try {
                    store.delete(write.id)
                    // A deleted conversation holds no goal to resume.
                    ends.deleted { it == write.id }
                    PastDeletion.DELETED
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    report("Deleting a past conversation", e)
                    PastDeletion.FAILED
                },
            )
        }
    }

    // Returns once the writer has stored every write that the loop queued before this call, so that a search of the store
    // or "delete history" sees each of them; any coroutine may call it.
    private suspend fun stored() {
        val done = CompletableDeferred<Unit>()
        writes.send(Write.Barrier(done))
        done.await()
    }

    // A closed conversation keeps no goal and no steering: they belong to the open one's goal only. An open one's goal keeps
    // the steps that its rounds have taken so far, the running round's too, so that a goal that a restart cut counts on.
    private fun snapshot(state: ConversationState, open: Boolean): ConversationSnapshot = ConversationSnapshot(
        id = state.id!!,
        openedAtWall = state.openedAtWall,
        lastWall = clock.wallMillis(),
        open = open,
        testMode = state.testMode,
        records = records.toList(),
        continuedAtWall = state.continuedAtWall,
        goal = state.goal.takeIf { open }?.let { it.copy(stepsBefore = steps(it)) },
        steering = if (!open || state.goal == null) emptyList() else running?.inbox?.pending()?.map(SteeringMessage::pending).orEmpty(),
        quietSinceWall = (state.quiet as? QuietClock.Running)?.sinceWall,
        replyChannel = state.replyChannel,
        model = state.model,
    )

    /** An output as the engine emitted it, and its channels' part, which they took at that moment ([OwnerChannel.take]). */
    private class Emitted(val output: ChannelOutput, val taken: TakenOutput, val forOwner: Boolean)

    private fun emit(output: ChannelOutput, forOwner: Boolean = false) {
        if (output !is ChannelOutput.Shown) narrating?.cancel()
        outputs.trySend(Emitted(output, owner.take(output), forOwner))
    }

    // Only a start asks whether the owner is there: a report that plays goes on to its end, also when the screen times out.
    private suspend fun show(emitted: Emitted) {
        if (emitted.forOwner && !state.phone.present) {
            post(ConversationEvent.OwnerLeft(emitted.output))
            return
        }
        try {
            emitted.taken.show()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Showing Kestrel's words", e)
        }
        val output = emitted.output
        if (output is ChannelOutput.Report) post(ConversationEvent.ReplyShown(output.command))
    }

    private fun remember(outcome: CommandOutcome) = synchronized(outcomes) {
        outcomes[outcome.command] = outcome
        while (outcomes.size > MAX_OUTCOMES) outcomes.remove(outcomes.keys.first())
    }

    // Without an open conversation, the view's test mode is the Safety page's, which the next conversation takes.
    private fun publish() {
        val current = state
        val own = current.id != null && recordsOf == current.id
        val goalRecord = current.goal?.let { records.getOrNull(it.record - 1) }?.takeIf { own }
        published.value = ConversationView(
            id = current.id,
            command = current.command,
            goal = current.goal?.phase,
            step = current.goal?.takeIf { own && it.phase in WORKING && roundStep != null }?.let(::steps),
            asking = current.question?.kind,
            question = current.question?.number,
            replyChannel = current.replyChannel,
            checklist = goalRecord?.checklist?.let(ChecklistSummary::of),
            records = if (own) records.toList() else emptyList(),
            continuedAtWall = current.continuedAtWall,
            testMode = if (current.id != null) current.testMode else current.safetyTestMode,
            quiet = current.quiet,
            keptForOwner = current.heldReports.isNotEmpty() || current.heldWords != null || current.replying != null,
            ownRequest = current.local?.cancelled == false,
            hold = current.goal?.hold,
            goalEnding = current.goal?.ending,
            goalRecord = current.goal?.record,
            goalCommand = current.goal?.command,
            waitsBehindCommand = own && roundBehindCommand && current.goal?.phase in WORKING,
            model = current.model,
            doing = roundDoing?.takeIf { own && current.goal?.phase == GoalPhase.ACTING },
            waiting = current.goal?.takeIf { it.phase == GoalPhase.WAITING }?.wait?.words,
        )
    }

    // The goal's steps: those of its ended rounds, and the running round's newest step while a round runs (a paused round
    // runs on after the pause; a held goal's round has ended).
    private fun steps(goal: GoalState): Int = goal.stepsBefore + (roundStep?.takeIf { goal.hold?.resume == null } ?: 0)

    override fun toString(): String = "ConversationEngine(${published.value})"

    companion object {
        /** How many commands' outcomes the hooks can read (design 14.4). */
        const val MAX_OUTCOMES = 16

        // The waits that [endWait] ends, the open question's first.
        private val WAITS = listOf(Timer.QUESTION, Timer.HAND_OVER, Timer.WAIT)

        // The phases in which a goal works and the bar shows its step.
        private val WORKING = setOf(GoalPhase.ACTING, GoalPhase.ASKING, GoalPhase.HANDED_OVER, GoalPhase.WAITING)
    }
}
