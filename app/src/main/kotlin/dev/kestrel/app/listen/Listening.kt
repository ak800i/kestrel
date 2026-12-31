package dev.kestrel.app.listen

import android.os.SystemClock
import dev.kestrel.app.commands.CommandConversation
import dev.kestrel.app.commands.CommandReport
import dev.kestrel.app.commands.CommandRunner
import dev.kestrel.app.conversation.InputIds
import dev.kestrel.app.orchestrator.Effect
import dev.kestrel.app.orchestrator.Event
import dev.kestrel.app.orchestrator.EventReader
import dev.kestrel.app.orchestrator.Feedback
import dev.kestrel.app.orchestrator.InputFocus
import dev.kestrel.app.orchestrator.Mode
import dev.kestrel.app.orchestrator.OfferEffect
import dev.kestrel.app.orchestrator.OfferNote
import dev.kestrel.app.orchestrator.Orchestrator
import dev.kestrel.app.orchestrator.Reply
import dev.kestrel.app.orchestrator.Request
import dev.kestrel.app.orchestrator.State
import dev.kestrel.app.orchestrator.Step
import dev.kestrel.app.orchestrator.Work
import dev.kestrel.commands.CommandResult
import dev.kestrel.commands.Outcome
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.conversation.model.OwnerInput
import dev.kestrel.safety.SensitiveKind
import dev.kestrel.voice.ModelsNotReadyException
import dev.kestrel.voice.VoiceOptions
import dev.kestrel.voice.listen.Microphone
import dev.kestrel.voice.listen.MicrophoneBusyException
import dev.kestrel.voice.speak.Cue
import dev.kestrel.voice.speak.Spoke
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Starts and stops ListeningService. Any thread may call it. */
internal interface ServiceControl {
    /** Asks Android to start the service in the foreground. Throws when Android does not allow the start. */
    fun start()

    /**
     * Asks the service's instance [instance] to stop itself, on the main thread a moment later, if [startId] is still
     * its newest start. [instance] and [startId] are the newest start that Listening has seen (null and 0 before the
     * first). So a stop never ends a start that Listening has not seen: a start that onStartCommand handled after
     * Listening decided to stop, such as a "Start listening" that the stop overtakes, keeps the service. Its report
     * reaches [Listening.onForeground] or [Listening.onStartAction] later, and Listening adopts the service or stops it
     * again with the newer start. Nothing happens when that instance no longer runs, because a new instance counts its
     * starts anew.
     */
    fun stop(instance: Any?, startId: Int)
}

/**
 * Shows a text on the feedback bar (design spec, section 8.9), or nothing while the accessibility service is off. A text
 * that an instant command keeps stays until [release] or the next text; any other fades after a few seconds.
 */
internal interface FeedbackBar {
    fun show(text: String, keep: Boolean = false)

    /** A kept text fades from now on. */
    fun release()

    /** The text, also a kept one, leaves the bar at once, as words that may no longer show must (section 13.5). */
    fun hide()
}

/** A mode that Kestrel stored, with the wall-clock times of [ListeningSetting]; a time is null when it is not known. */
internal data class StoredMode(val mode: Mode, val writtenAt: Long? = null, val restoredAt: Long? = null)

/**
 * Section 8.5: a crash within this time after a restore keeps Kestrel off, so that a start that crashes does not come
 * back after every crash. The debug hook voice-restore answers it (plan 7G).
 */
internal const val CRASH_AFTER_RESTORE_MILLIS = 120_000L

/** Keeps Kestrel's listening mode across restarts of its process (design spec, sections 8.5 and 14.4). */
internal interface ModeMemory {
    /** The mode that Kestrel stored last, or [Mode.OFF] without times when it stored none. */
    suspend fun read(): StoredMode

    /**
     * Stores [mode], written at [writtenAt], with [restoredAt], the time at which the last restore turned Kestrel
     * on.
     */
    suspend fun write(mode: Mode, writtenAt: Long, restoredAt: Long?)
}

/** What Kestrel reads about the phone to say why it stopped (design spec, section 14.6). Any thread may call it. */
internal interface ListeningConditions {
    /** Whether the owner allowed Kestrel to record audio. */
    fun microphoneAllowed(): Boolean

    /** Whether the owner set Kestrel's battery use to Restricted (`ActivityManager.isBackgroundRestricted()`). */
    fun backgroundRestricted(): Boolean

    /**
     * Whether Android took the foreground from ListeningService's instance [service], which Android does without an
     * exception or a callback (prototype P2). Android 13 keeps the service's type when it does so, so the type alone does
     * not tell (AndroidListeningConditions).
     */
    fun demoted(service: Any): Boolean
}

/** How "Kestrel, open settings" ended (design spec, sections 8.6 and 14). */
internal enum class SettingsOpening {
    /** Kestrel's settings came to the front, or were in front already. */
    OPENED,

    /** Kestrel's accessibility service is off and Kestrel does not hold the assistant role, so Kestrel did not try. */
    NEED_SERVICE,

    /** Android did not bring the settings to the front within 5 s; a notification that opens them was posted. */
    BLOCKED,
}

/** What Kestrel says and shows while it listens, and why it stopped (design spec, sections 8.9 and 14.6). */
internal object ListeningTexts {
    const val YES = "Yes?"

    /** The follow-up window's bar with the seconds left (design 6.6 of sub-project 7). */
    fun goOn(seconds: Int): String = "Go on… $seconds"

    const val LISTENING = "Listening"
    const val PAUSED = "Paused"
    const val OFF = "Off"
    const val RINGING = "A call is ringing. Say \"answer\" or \"decline\""
    const val IN_CALL = "Paused during the call"

    // Why a call command failed (section 8.7).
    const val CALLS_NEED_ACCESS = "For the call commands, Kestrel needs the permission for calls or its accessibility " +
        "service."
    const val HANG_UP_NEEDS_PERMISSION = "To hang up, Kestrel needs the permission for calls. See the setup checklist."
    const val CALLS_NEED_SERVICE = "Kestrel needs its accessibility service to press the call's buttons."
    const val CANNOT_ANSWER = "I couldn't find the button that answers the call."
    const val CANNOT_DECLINE = "I couldn't decline the call."
    const val CANNOT_HANG_UP = "I couldn't hang up."
    const val CANNOT_MUTE = "I couldn't find the mute button."
    const val CANNOT_SPEAKER = "I couldn't find the speaker button."
    const val ANSWERED_WITHOUT_SPEAKER = "I answered, but I couldn't turn on the speaker."
    const val CALL_FAILED = "Something went wrong with the call."

    // Also for the privacy toggle and for Android's own silencing of an app in the background, not only for another
    // app.
    const val MIC_BUSY = "Microphone blocked"

    // Short enough for the feedback bar, which fades after 4 s.
    const val BACKGROUND_START = "Android blocked a start in the background. Start Kestrel with the tile, the shortcut " +
        "or the notification."
    const val MICROPHONE_PERMISSION = "Kestrel needs the microphone permission. Open Kestrel to allow it."
    const val MODELS_MISSING = "The speech models are missing; see the setup checklist."
    const val ENGINES_FAILED = "Kestrel could not load its speech engines."
    const val MICROPHONE_FAILED = "The microphone failed, so Kestrel stopped listening."
    const val STOPPED_BY_ANDROID = "Android stopped Kestrel's listening."
    const val BATTERY_RESTRICTED = "Android stops Kestrel's listening in the background because its battery use is " +
        "Restricted. Set it to Unrestricted."
    const val CRASHED_AFTER_RESTORE = "Kestrel stopped soon after it came back, so it stays off."
    const val UPDATED = "Kestrel was updated, and listening did not come back by itself."
    const val NO_WORDS = "Kestrel hears sound but no words. Check the microphone."
    const val CANNOT_OPEN_SETTINGS = "Kestrel could not open its settings."

    // The instant commands (sections 7.3 and 9.5).
    const val CANCELLED = "Cancelled"
    const val BUSY = "Still busy with the last command."

    /** A goal's round holds the screen, so an instant command or the settings did not start (design 6.5 of sub-project 7). */
    const val GOAL_BUSY = "Busy with the task. Say \"stop\" to end it."
    const val NOTHING_TO_REPEAT = "There's no command to repeat."
    const val QUESTION_ENDED = "The question ended. Say the command again."
    const val PRIVATE_INPUT = "Typing in a password field."

    /** A field of the credentials category or a data-sensitive element has the focus (sections 13.5 and 22.7.2). */
    const val PRIVATE_FIELD = "Typing in a private field."

    /** Kestrel cannot read what has the focus, so it hides what it heard, as for private input (section 13.5). */
    const val FOCUS_UNKNOWN = "Kestrel heard you. It hides the words while it cannot see the screen."
    const val COMMAND_FAILED = "The command failed."
    const val SETTINGS_NEED_SERVICE = "I can open my settings only while my accessibility service is on or I am your " +
        "assistant app. Tap my listening notification, or open Kestrel from the launcher."
    const val SETTINGS_BLOCKED = "Android did not let me open my settings. Tap my notification, or open Kestrel from " +
        "the launcher."
}

/**
 * Why Kestrel turned itself off, or could not turn on (design spec, section 14.6). [text] says it on the feedback bar
 * and in the problems notification. [restart]: a new start can help, so the notification offers "Start listening".
 * [starting]: Kestrel failed while it started, so the notification says that it could not start listening.
 */
internal enum class StopReason(val text: String, val restart: Boolean, val starting: Boolean) {
    /** Android refused to start ListeningService from the background, or to give it the microphone. */
    BACKGROUND_START(ListeningTexts.BACKGROUND_START, restart = true, starting = true),

    /** The owner has not allowed the microphone. */
    MICROPHONE_PERMISSION(ListeningTexts.MICROPHONE_PERMISSION, restart = false, starting = true),

    /** A speech model is missing or damaged. */
    MODELS_MISSING(ListeningTexts.MODELS_MISSING, restart = false, starting = true),

    /** Another failure while the voice session opened. */
    ENGINES_FAILED(ListeningTexts.ENGINES_FAILED, restart = false, starting = true),

    /** The microphone failed, also after its restart. */
    MICROPHONE_FAILED(ListeningTexts.MICROPHONE_FAILED, restart = true, starting = false),

    /** Android stopped ListeningService on its own. */
    STOPPED_BY_ANDROID(ListeningTexts.STOPPED_BY_ANDROID, restart = true, starting = false),

    /**
     * Android took the foreground from ListeningService, or stopped it, because Kestrel's battery use is Restricted.
     */
    BATTERY_RESTRICTED(ListeningTexts.BATTERY_RESTRICTED, restart = false, starting = false),

    /**
     * Kestrel crashed less than 2 minutes after a restore had turned it on, or the restored process ended in any way but
     * the owner's stop before its voice session's engines had all loaded, so the restore leaves it off (section 8.5).
     */
    CRASHED_AFTER_RESTORE(ListeningTexts.CRASHED_AFTER_RESTORE, restart = true, starting = false),

    /** An update of Kestrel ended it while it listened, and no service of Kestrel's brought listening back ([ListeningAfterUpdate]). */
    UPDATED(ListeningTexts.UPDATED, restart = true, starting = false),
}

/**
 * The problems notification, which says why Kestrel stopped also while the feedback bar does not exist (design spec,
 * section 14.6). The controller's thread calls it.
 */
internal interface StopNotices {
    /** Posts [reason], in place of an earlier one. Does nothing without the notification permission. */
    fun show(reason: StopReason)

    /** Removes the notification of [show], if it is there. */
    fun clear()
}

/**
 * Kestrel's listening, one for the whole process (design spec, sections 7.2, 7.3 and 8.5). It lives in AppGraph, so that
 * the accessibility service, the notification and the tile can send it events whether or not ListeningService runs. It
 * owns the [Orchestrator] and follows its state: when the mode leaves Off, it starts ListeningService; once the service
 * runs in the foreground, it opens a voice session; while the session is open, the microphone runs exactly while
 * [State.microphone] is true, and the pipeline's recognition is [State.recognition] before the first frame and after
 * every change. [Effect.StopService] closes the session and then stops the service. A failure of the microphone, such as
 * a read error after Android's audio server restarted, or an exception from the pipeline, restarts it after a second;
 * a failure within a minute of such a restart turns Kestrel off (section 14.6). Kestrel listens as soon as the voice
 * session's speech detector and keyword spotter have loaded, while its recogniser and its voice go on loading; it asks
 * for a task after the assistant gesture, and the conversation's voice speaks and asks, only once they have loaded too
 * ([sessionPhase] is READY), and a load that fails then turns Kestrel off with its reason (section 8.5). It stores the
 * mode in [memory]: listening or paused once the session's engines have all loaded, off at once. When Kestrel's
 * accessibility service connects for the first time in a process in which Kestrel has not been on, it stores Off and
 * turns Kestrel on in the stored mode, so that listening comes back after Android ended Kestrel's process or the phone
 * restarted, while a start that ends the process does not come back at every start. It stays off when [previousExit],
 * the process's one reading of the newest exit record (null without one, also when Android could not give it), says
 * that the owner stopped Kestrel, or that Kestrel crashed less than 2 minutes after the last restore, and when the
 * restored process ended before its voice session's engines had all loaded. A task never comes back (sections 8.5 and
 * 14.4). [clock] gives the wall-clock time in milliseconds, which the exit records also use.
 *
 * Threads: the Orchestrator's loop, its effects, the following of the state, the microphone's start and stop, and the
 * open session's events run on [thread], one at a time. A session opens and closes in a coroutine of [scope] behind
 * one lock, so that a new session opens only after a shutdown has finished: two recognisers would need about 1.4 GB.
 * Android is asked for the service at once, also while a session still closes, because a tap on the tile lets Kestrel
 * start a foreground service from the background only for a few seconds. The public functions may be called from any
 * thread. [report] gets each failure with a fixed description of what failed, and must log no message. When Kestrel
 * turns itself off, the bar shows a [StopReason] in place of "Off" (section 14.6), and [notices] posts it as a
 * notification, which goes once a voice session opens again; [conditions] tells the causes apart.
 * [openSettings] opens Kestrel's settings app and says how it went ([SettingsOpening]); it waits until the settings are
 * in front, so a coroutine of [scope] calls it, and it throws when Android refuses the start.
 * [memory] is read in a coroutine on [thread] and written by one coroutine of [scope], so the newest mode is written last,
 * and by the restore, which writes Off before anything else can write.
 * [calls] reports the call state while a voice session is open (section 8.7). The stored mode is never Ringing or In
 * call, but the mode that the call interrupted. [callActions] carries out the call commands in a coroutine of [scope],
 * and the bar shows why one failed. [assist] turns Kestrel on for the assistant gesture and asks for a task once the
 * voice session's engines have all loaded (sections 8.5 and 8.6). [options] are the owner's choices for listening
 * (section 15); Listening collects them on [thread], passes them to the Orchestrator, and keeps the newest in
 * [currentOptions].
 * [commands] runs the instant commands (sections 7.3 and 9.5): one job at a time in [scope]. A cancelled job holds the
 * screen in [turns], and a new command or the settings wait until it has completed, for at most 3 s, as a goal's round
 * does through the same turns, so that two parts of Kestrel never drive the screen at once. Commands, answers, stops and
 * Kestrel's own requests go to the conversation through [converse], and the conversation speaks through [voicePath].
 * Every command that started gets one report in [commandReports].
 * [timeline] records on the phone's clock when a session opened, when Kestrel reacted to speech and why it turned itself
 * off, and [voiceCounts] counts what the sessions heard, as times and counts only, for the A71 session (plan 2E).
 * Every start that reached [VoiceSessions.open] ends its engines once, in endEngines, and [enginesClosed] then lets the
 * native allocator return their memory to the system (section 8.5), before the service stops: after an open that
 * failed, after a session that opened once Kestrel was off, and after the close of a session at Off. The bar shows no
 * heard words while privateInput names a kind or what has the focus is unknown (section 13.5). What the owner sees of an
 * "Ask Kestrel?" offer (section 22.7.2) is [OfferDisplay]'s: its card through [offers], its seconds on the bar from the
 * time left to its deadline, which the rules compute on [uptime]'s clock, and its notes through [noteOffer], without
 * words.
 */
class Listening internal constructor(
    private val scope: CoroutineScope,
    private val thread: CoroutineDispatcher,
    sessions: VoiceSessions,
    private val services: ServiceControl,
    private val bar: OwnedBar,
    private val report: (String, Throwable) -> Unit,
    private val openSettings: suspend () -> SettingsOpening,
    private val memory: ModeMemory,
    private val conditions: ListeningConditions,
    private val notices: StopNotices,
    private val previousExit: suspend () -> ExitRecord?,
    private val clock: () -> Long,
    private val calls: CallMonitor,
    private val callActions: CallControl,
    private val commands: CommandRunner,
    private val turns: ScreenTurns,
    options: Flow<ListeningOptions>,
    microphones: () -> Microphone,
    private val timeline: Timeline = Timeline { 0L },
    private val enginesClosed: suspend () -> Unit = {},
    private val offers: OfferCards = OfferCards.NONE,
    private val noteOffer: (OfferNote) -> Unit = {},
    private val uptime: () -> Long = SystemClock::uptimeMillis,
    private val inputPending: (Boolean) -> Unit = {},
) {
    private enum class ServiceState { STOPPED, STARTING, FOREGROUND }

    /** What the restore does: start in the stored mode, stay off, or stay off and say why. */
    private enum class Restore { START, STAY_OFF, CRASHED }

    /** Makes the microphone of the next session. The device tests and the debug hooks replace it. */
    @Volatile
    internal var microphones: () -> Microphone = microphones

    private val microphoneRevision = AtomicLong()

    /** Rebinds an already open (or opening) session to the selected factory without changing the mode or service. */
    internal fun refreshMicrophone() {
        microphoneRevision.incrementAndGet()
        open(refresh = true)
    }

    internal val activeMicrophoneFactory: (() -> Microphone)? get() = listener?.factory

    /** Opens the voice sessions. The command device tests replace it with sessions that need no speech models. */
    @Volatile
    internal var sessions: VoiceSessions = sessions

    /**
     * Where the owner's spoken inputs go (design 5.5 of sub-project 7): the conversation's engine, which the app graph
     * sets. Called on the controller's thread; it must not block.
     */
    @Volatile
    internal var converse: (OwnerInput) -> Unit = {}

    /**
     * Whether Kestrel waits for a command after "Yes?", which holds the conversation's quiet clock (design 6.2 of
     * sub-project 7): the app graph passes it to the engine. Called on the controller's thread at every change.
     */
    @Volatile
    internal var awaitingCommand: (Boolean) -> Unit = {}

    // Only [thread] uses these. [requested]: the service was asked to start since the last stop; start(),
    // onStartAction() and shutdown() change it together with [serviceState], so it always equals
    // serviceState != STOPPED, and foreground() relies on that. [running]: the service's instance that runs in the
    // foreground and that Kestrel has not asked to stop.
    private var serviceState = ServiceState.STOPPED
    private var requested = false
    private var running: Any? = null

    // Android was asked to start the service, and the service has not reported back yet. Stopping such a service makes
    // Android end Kestrel's process.
    private var awaitingForeground = false

    // Only [thread] uses these: the newest start that ListeningService reported, by its instance and its start ID. A stop
    // names it, so that a newer start that has not reached [thread] yet keeps the service.
    private var reported: Any? = null
    private var reportedStartId = 0

    // Only [thread] uses these. [microphoneWait]: the microphone failed, and starts again when this wait ends; until then
    // follow() leaves it off. [restartedLately]: runs for a minute after such a restart (section 14.6).
    private var microphoneWait: Job? = null
    private var restartedLately: Job? = null

    // Why Kestrel turned itself off. The next "Off" on the bar shows it instead (section 14.6).
    private var offReason: String? = null
    private var session: Session? = null

    @Volatile
    private var listener: Listener? = null
    private var microphoneOn = false
    private val lifecycle = Mutex()

    // One lesson at a time. [lendAnswer], on [thread]: what the Rules say to the newest Event.Lend.
    private val lending = Mutex()
    private var lendAnswer: CompletableDeferred<Boolean>? = null

    // Written on [thread] only: open() and watchEngines() move a session to LOADING and READY, and shutdown() and
    // endEngines() through CLOSING to CLOSED.
    private val phaseState = MutableStateFlow(SessionPhase.CLOSED)

    // Only [thread] uses these. [lastMode]: the mode that was last noted for storing, null before the first change of
    // mode in this process. [restoreChecked]: the accessibility service has connected, or the assistant service has
    // become ready while Kestrel holds the assistant role, in this process, so the stored mode was considered. [wasOn]:
    // Kestrel has been on in this process, so the owner has already chosen a mode.
    private var lastMode: Mode? = null
    private var restoreChecked = false
    private var wasOn = false

    // Only [thread] uses it, as the Orchestrator does: which assistant taps each wait for a command answers. A tap that
    // came while no voice session's engines had all loaded waits in it, and watchEngines asks for the task once they
    // have, so that "Yes?" is spoken at once and the wait counts from there (sections 8.5 and 8.6).
    private val commandTaps = CommandTaps()
    private val tapNumbers = AtomicLong()

    // Only [thread] uses these (section 7.3): the running command's job and conversation, the number of the newest command
    // to run, and the newest number that was cancelled, also before its job started. A cancelled job that may still act
    // holds the screen in [turns].
    private var commandJob: Job? = null
    private var conversation: Conversation? = null
    private var newestCommand = 0
    private var cancelledCommand = 0

    // The number of the newest command whose job started. Written on [thread] and read by the jobs, so that a stuck job
    // that completes late never releases a text that a newer command keeps on the bar.
    @Volatile
    private var startedCommand = 0
    private val reports = MutableSharedFlow<CommandReport>(extraBufferCapacity = 64)

    /** One report for every instant command that started: its number, its kind and its outcome, never words. */
    internal val commandReports: SharedFlow<CommandReport> = reports.asSharedFlow()

    private val waitEnds = MutableSharedFlow<CommandWaitEnd>(extraBufferCapacity = 16)

    /**
     * The end of the listening that each [assist] asked for, with the taps that it answers and the input that the owner's
     * words after "Yes?" gave the conversation or none, which the conversation screen's microphone follows (plan 7F).
     */
    internal val commandWaitEnds: SharedFlow<CommandWaitEnd> = waitEnds.asSharedFlow()

    private val recentCommands = RecentCommands()

    /**
     * Command number [command] from the newest 16 commands, for the hook voice-state: its kind, and its outcome once it
     * has ended; null when it has not started yet or is older.
     */
    internal fun recentCommand(command: Int): RecentCommands.Entry? = recentCommands[command]

    // When the restore of this process turned Kestrel on, until Kestrel next turns off; null otherwise. Written on
    // [thread], and stored with every mode by the mode's writer, so that a crash in the restored process finds it.
    @Volatile
    private var restoredAt: Long? = null

    // The newest mode to store. It stays null until the mode first changes in this process, so that the Off that every
    // process starts with never replaces the stored mode before the restore has read it.
    private val modeToStore = MutableStateFlow<Mode?>(null)

    /**
     * The voice session's phase (design spec, section 8.5): LOADING from the end of its opening, once its speech
     * detector and its keyword spotter have loaded; READY once its recogniser and its voice have loaded too, the only
     * phase in which Kestrel can speak and hear an answer; CLOSING from the moment that Kestrel stops using it until its
     * close has returned; CLOSED otherwise.
     */
    internal val sessionPhase: StateFlow<SessionPhase> = phaseState.asStateFlow()

    private val spotted = AtomicInteger()

    /**
     * How many keyword hits the voice sessions of this process reported, without those that the echo filter took for
     * Kestrel's own voice, so that the A71 session can count the spotter's false hits (spike S5). Only the debug hooks
     * read it.
     */
    internal val keywordHits: Int get() = spotted.get()

    /** What the voice sessions of this process heard, as counts only, for the debug hooks (plan 2E). */
    internal val voiceCounts = VoiceCounts()

    private val chosenOptions = MutableStateFlow(ListeningOptions())

    /** The owner's choices for listening, as Kestrel read them last, or the defaults before the first read (section 15). */
    internal val currentOptions: StateFlow<ListeningOptions> = chosenOptions.asStateFlow()

    /**
     * The debug hooks' seam for each spoken input (plan 4D): it gets the transcript that gave the input, or null, the
     * microphone of the voice session that heard it (plan 7G), and the input, and returns the input to send, with the
     * options that a debug hook passed with the transcript, such as `model` and `live`. Null, and so the input as it is,
     * outside the debug hooks, which alone set it.
     */
    @Volatile
    internal var inputs: ((Event.Heard?, Microphone?, OwnerInput) -> OwnerInput)? = null

    // Only [thread] uses it: the follow-up window's countdown on the bar (design 6.6 of sub-project 7).
    private val followUpCountdown = BarCountdown(scope, thread, bar)

    // Only [thread] uses it: what the owner sees of the "Ask Kestrel?" offer, which reports back to the rules (section
    // 22.7.2).
    private val offerDisplay = OfferDisplay(offers, BarCountdown(scope, thread, bar), ::focus, noteOffer, ::send)

    // The conversation's replies that wait for their speech's end, by their numbers (design 11 of sub-project 7).
    private class WaitingReply(val ended: CompletableDeferred<Boolean>, val may: () -> Boolean)

    private val replies = ConcurrentHashMap<Int, WaitingReply>()
    private val replyNumbers = AtomicInteger()

    // The replies that speak the conversation's questions, by the questions' numbers, while they play or wait for their
    // turn: a question's end stops only its own speech (Effect.StopQuestion; plan 7F).
    private val questionSpeeches = ConcurrentHashMap<Int, Deferred<Spoke>>()

    // The conversation's replies while they play or wait for their turn, by their numbers (Effect.StopReply).
    private val replySpeeches = ConcurrentHashMap<Int, Deferred<Spoke>>()

    // The voice channel's arrivals (VoicePath.came): each number is taken and its event sent under the lock, so that the
    // Orchestrator learns them in the order of their numbers (plan 7F).
    private val arrivalLock = Any()
    private var arrivals = 0L

    // Set in the Orchestrator's own step, before its effects run (plan 7F).
    private val kestrelOnNow = MutableStateFlow(false)

    /**
     * Whether Kestrel is on (its mode is not OFF), as the Rules decided in their latest step: the one source of the mode for
     * the conversation's routing and the voice channel's choice of voice (plan 7F).
     */
    val kestrelOn: StateFlow<Boolean> = kestrelOnNow.asStateFlow()

    // What else each Effect.StopSaying stops, and what Effect.EndOwnVoice ends: Kestrel's own voice, which the voice channel
    // sets (VoicePath.onSpeechStopped and onKestrelOn).
    @Volatile
    private var speechStopped: () -> Unit = {}

    @Volatile
    private var kestrelTurnedOn: () -> Unit = {}

    /** The voice channel's way to the Orchestrator (design 11 of sub-project 7). Any thread may use it. */
    internal val voicePath: VoicePath = object : VoicePath {
        // Section 8.5: the voice channel asks its questions when this turns READY, which must not be before the voice
        // is there and recognition can hear the answer.
        override val phase: StateFlow<SessionPhase> get() = sessionPhase

        override fun came(): Long = synchronized(arrivalLock) { (++arrivals).also { send(Event.ChannelCame(it)) } }

        override suspend fun say(text: String, arrival: Long, final: Boolean, question: Int?, done: Boolean, may: () -> Boolean) =
            spoken(may) { reply -> Event.ChannelSays(reply, text, arrival, final, question, done) }

        override suspend fun narrate(text: String, arrival: Long, may: () -> Boolean) {
            var number = 0
            try {
                spoken({ !speechPending() && may() }) { reply -> Event.ChannelNarrates(reply.also { number = it }, text, arrival) }
            } catch (e: CancellationException) {
                send(Event.ChannelEnds(number))
                throw e
            }
        }

        // Sends the reply that [event] makes for the next number, and returns once it has ended in any way: whether the voice
        // spoke it but left a part of it out.
        private suspend fun spoken(may: () -> Boolean, event: (Int) -> Event): Boolean {
            val reply = replyNumbers.incrementAndGet()
            val ended = CompletableDeferred<Boolean>()
            replies[reply] = WaitingReply(ended, may)
            return try {
                send(event(reply))
                ended.await()
            } finally {
                replies.remove(reply)
            }
        }

        override fun show(text: String) = send(Event.ChannelShows(text))

        override fun ask(question: Int, text: String, kind: QuestionKind) = send(Event.ChannelAsks(question, text, kind))

        override fun cleared(question: Int) = send(Event.ChannelCleared(question))

        override fun handOver(text: String) = send(Event.ChannelHandsOver(text))

        override fun withdraw(question: Int) = send(Event.ChannelWithdraws(question))

        override fun stopSpeaking() = send(Event.StopSpeaking)

        override fun onSpeechStopped(action: () -> Unit) {
            speechStopped = action
        }

        override fun onKestrelOn(action: () -> Unit) {
            kestrelTurnedOn = action
        }

        override val kestrelOn: Boolean get() = kestrelOnNow.value
    }

    /**
     * The debug hooks' watcher of the Orchestrator's steps (plan 4D, hook H1): each event with the state before it and the
     * step that it caused, on the Orchestrator's coroutine. It must return quickly. Null, and so nothing, outside the
     * debug hooks.
     */
    @Volatile
    internal var steps: ((Event, State, Step) -> Unit)? = null

    /**
     * The debug hooks' check of each transcript of a voice session (plan 4D, hook H2), on the thread that delivers it:
     * false drops the transcript, so that the Orchestrator never sees it. It must return quickly. Null, and so nothing,
     * outside the debug hooks.
     */
    @Volatile
    internal var transcripts: ((Event.Heard) -> Boolean)? = null

    private val orchestrator = Orchestrator(
        CoroutineScope(scope.coroutineContext + thread),
        perform = ::perform,
        pendingInput = inputPending,
        onError = { report("An effect", it) },
        commandFailed = ListeningTexts.COMMAND_FAILED,
        reader = EventReader(::dictates, ::focus, uptime, ::speechPending),
        onStep = { event, before, step ->
            kestrelOnNow.value = step.state.mode != Mode.OFF
            if (event == Event.Lend) lendAnswer?.complete(step.state.lent)
            commandTaps.stepped(event, before, step)?.let(waitEnds::tryEmit)
            steps?.invoke(event, before, step)
        },
    )

    /** The Orchestrator's state after the last event. */
    val state: StateFlow<State> get() = orchestrator.state

    init {
        scope.launch(thread) { orchestrator.state.collect { followSafely(it) } }
        scope.launch(thread) {
            orchestrator.state.map { it.work == Work.AWAITING_TASK }.distinctUntilChanged().collect { awaitingCommand(it) }
        }
        // Section 15: a change counts at once. A failure to read the options is reported, and the last ones stay.
        scope.launch(thread) {
            options
                .catch { error -> if (error is Exception) report("Reading the listening options", error) else throw error }
                .collect { chosen ->
                    val earbudChanged = chosen.earbudMicrophone != chosenOptions.value.earbudMicrophone
                    chosenOptions.value = chosen
                    send(Event.Options(chosen.onWakeUp, chosen.pauseAfterSilence, chosen.callCommands, chosen.offerToAsk))
                    // Section 8.8: the microphone asks for the earbuds, or gives them up, only when it starts, so a change
                    // restarts a recording. Only one of the two recordings asks for the earbuds, so no late report of
                    // Android's about the first one can withdraw the second one's request.
                    val current = session
                    if (earbudChanged && current != null && microphoneOn) {
                        microphoneOn = false
                        releaseMicrophone(current)
                        followSafely(state.value)
                    }
                }
        }
        // One writer, so that the newest mode is written last. It may skip a mode that a newer one replaced at once.
        scope.launch {
            modeToStore.filterNotNull().collect { mode ->
                try {
                    memory.write(mode, clock(), restoredAt)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    report("Storing the listening mode", e)
                } catch (e: Error) {
                    // Such as an OutOfMemoryError. Thrown on, it would end this collector, and no later mode, not even
                    // an Off that the owner chooses, would be stored in this process.
                    report("Storing the listening mode", e)
                }
            }
        }
    }

    /**
     * Lends the microphone and the speech engines to [use], a lesson of the owner's voice (section 8.3), and returns whether it
     * did: not during a call, a command or a task. The voice session closes first and opens again after [use] has returned, on
     * every way out, behind the lock that lets one holder at a time have them. The owner's mode and the foreground service stay
     * as they are, and the mode is stored, so that also a process that ends meanwhile comes back in it. When he starts Kestrel
     * or turns it off, [use] is cancelled, and its cleanup is waited for. Throws what [use] throws.
     */
    internal suspend fun lend(use: suspend () -> Unit): Boolean = lending.withLock {
        withContext(thread) {
            val answer = CompletableDeferred<Boolean>().also { lendAnswer = it }
            send(Event.Lend)
            try {
                if (!answer.await()) return@withContext false
                // Off is stored already when he chose it. Before a restore it is not his choice, and the stored mode still counts.
                if (state.value.mode != Mode.OFF) remember(state.value.mode)
                lifecycle.withLock {
                    if (session != null) endEngines(detachSession())
                    borrow(use)
                }
                true
            } finally {
                send(Event.Returned)
                open()
            }
        }
    }

    /**
     * Opens the voice session again, so that it knows what has changed since it opened (section 8.3), and returns when it has,
     * or once Kestrel is off, because the next session knows it anyway. It costs the owner no call, task, answer or reply: it
     * waits until nothing needs the session, and calls [waits] when it has to.
     */
    internal suspend fun reopen(waits: () -> Unit) {
        while (state.value.mode != Mode.OFF) {
            if (state.value.settled && lend {}) return
            waits()
            state.first { it.mode == Mode.OFF || it.settled }
        }
    }

    // Runs [use] off the controller's thread until it ends or the owner takes the microphone back.
    private suspend fun borrow(use: suspend () -> Unit) = coroutineScope {
        val borrower = launch(scope.coroutineContext.minusKey(Job)) { use() }
        val takenBack = launch {
            state.first { !it.lent }
            borrower.cancel()
        }
        borrower.join()
        takenBack.cancel()
    }

    /** Sends [event] to the Orchestrator. Any thread may call it. */
    fun send(event: Event) = orchestrator.send(event)

    // Whether dictation would type [spoken], read from the commands without a binder call, and reported and taken as false
    // when the read fails, for the Orchestrator's routing of each transcript (design spec, section 9.5), so that the Rules
    // never keep a copy of the executor's state.
    private fun dictates(spoken: String): Boolean = try {
        commands.dictates(spoken)
    } catch (e: Exception) {
        report("Checking for dictation", e)
        false
    }

    // What has the focus, read as [dictates] is, as the Orchestrator handles each event and before the bar shows a
    // transcript (sections 13.5 and 22.7.2), or null when it is unknown: the commands cannot tell, or the read failed,
    // which is reported. Each reader decides what an unknown focus means for it.
    private fun focus(): InputFocus? = try {
        commands.focus()
    } catch (e: Exception) {
        report("Reading the focus", e)
        null
    }

    /**
     * The owner allowed Kestrel to read the phone state (section 8.7): while a voice session is open, Kestrel watches the
     * call state from now on, and otherwise from its next start. Any thread may call it.
     */
    fun watchCalls() {
        scope.launch(thread) { if (session != null) startCalls() }
    }

    /**
     * Speaks [text] with the open voice session's voice when that is the voice of [options], for "Try it" on the page
     * "Voice and speech" (section 15), so that no second copy of the voice is loaded beside the session's, and the echo
     * filter knows the text. The session's voice is known only once its engines have loaded (section 8.5), so a sample
     * while they load waits for them. Returns how the reply ended, or null when no session is open, its voice differs,
     * or its engines did not load. A cancelled caller, such as a page that the owner left, stops this sample, and only
     * this one. Any thread may call it.
     */
    internal suspend fun speakWithSessionVoice(options: VoiceOptions, text: String): Spoke? {
        val current = withContext(thread) { session } ?: return null
        try {
            current.awaitEngines()
        } catch (e: CancellationException) {
            // The caller's own cancellation goes on; the session's close, which stopped its loads, leaves no session.
            currentCoroutineContext().ensureActive()
            return null
        } catch (e: Exception) {
            // The failed load turns Kestrel off (watchEngines), and the page speaks with a voice of its own.
            return null
        }
        val spoken = withContext(thread) { session?.takeIf { it === current && it.voice?.sameVoice(options) == true }?.speak(text) } ?: return null
        try {
            return spoken.await()
        } catch (e: CancellationException) {
            spoken.cancel()
            throw e
        }
    }

    /**
     * The assistant gesture or an earbud's assistant button (section 8.6): Kestrel listens, if it was off or paused, and
     * waits for a task. While no voice session is open, Kestrel turns on if it is off; it asks once the session's engines
     * have all loaded, so that "Yes?" never waits for the voice while recognition is off (section 8.5). Returns the tap's
     * number, which the end of the listening that it asked for carries in [commandWaitEnds]. Any thread may call it.
     */
    fun assist(): Long {
        val tap = tapNumbers.incrementAndGet()
        scope.launch(thread) {
            if (phaseState.value == SessionPhase.READY) {
                send(Event.Assist(listOf(tap)))
            } else {
                commandTaps.awaitReady(tap)
                // Acts only while Kestrel is off; otherwise a start is on its way or its engines load, and the session asks
                // once they have loaded (watchEngines).
                send(Event.Start())
            }
        }
        return tap
    }

    /**
     * Kestrel's assistant service is ready, which also happens after Android ended Kestrel's process or the phone
     * restarted, while Kestrel holds the assistant role. The role lets Kestrel start its foreground service from the
     * background (prototype P3), so the restore runs as when the accessibility service connects (section 8.5): once in a
     * process, whichever service comes first. Any thread may call it.
     */
    fun onAssistantServiceReady() = onAccessibilityServiceConnected()

    /**
     * Kestrel's accessibility service has connected, which also happens after Android ended Kestrel's process or the phone
     * restarted. The first time in a process, if Kestrel has not been on in it, Kestrel turns on in the mode that it
     * stored, unless the newest exit record says that the owner stopped Kestrel, or that Kestrel crashed soon after the
     * last restore (section 8.5); Android lets it start its foreground service from the background from now on
     * (prototype P1). A stored Off that carries the time of a restore means that the restored process ended before its
     * voice session's engines had all loaded: Kestrel stays off, and says why unless the owner stopped it. Any thread may
     * call it.
     */
    fun onAccessibilityServiceConnected() {
        scope.launch(thread) {
            if (restoreChecked) return@launch
            restoreChecked = true
            // The owner has already chosen a mode in this process, for example with the tile.
            if (wasOn || state.value.mode != Mode.OFF) return@launch
            val stored = try {
                memory.read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Reading the listening mode", e)
                return@launch
            }
            // Also when the owner chose a mode while the stored one was read.
            if (wasOn || state.value.mode != Mode.OFF) return@launch
            // An Off without the time of a restore is the owner's Off, or a restore's decision to stay off.
            if (stored.mode == Mode.OFF && stored.restoredAt == null) return@launch
            val exit = previousExit()
            // Also when the owner chose a mode while the record was read.
            if (wasOn || state.value.mode != Mode.OFF) return@launch
            // An Off with the time of a restore: that restore turned Kestrel on, and its process ended before the voice
            // session's engines had all loaded, for example with a native crash or a low-memory kill while the models
            // loaded. Kestrel does
            // not start again, and says why unless the owner stopped it after that Off was written (section 14: Kestrel
            // never fails silently). Without a record, too, it says why.
            val decided = restoreAfter(stored, exit)
            val restore = if (stored.mode == Mode.OFF && decided == Restore.START) Restore.CRASHED else decided
            val now = clock()
            // Off first: if this start ends Kestrel's process, for example with a native crash while the models load,
            // the next start of the process finds Off and does not try again. The mode is stored again once the voice
            // session's engines have all loaded. Nothing else writes now, because Kestrel has not been on in this process.
            // When Kestrel
            // stays off, Off is all that it stores, without the time of a restore.
            try {
                memory.write(Mode.OFF, now, if (restore == Restore.START) now else null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Storing the listening mode", e)
                return@launch
            }
            // An event of the owner's that is queued but not yet handled passes this check: the restore then starts and
            // sets restoredAt, and when the owner's own start follows, it carries the restore's time until the next Off.
            if (wasOn || state.value.mode != Mode.OFF) return@launch
            when (restore) {
                Restore.START -> {
                    restoredAt = now
                    send(Event.Start(paused = stored.mode == Mode.PAUSED))
                }
                Restore.STAY_OFF -> Unit
                // Section 14.6: the bar and the notification say why, and the notification offers "Start listening".
                Restore.CRASHED -> stopBecause(StopReason.CRASHED_AFTER_RESTORE, notify = true)
            }
        }
    }

    /** Section 8.5: what the newest exit record [exit] says about the restore of [stored]. */
    private fun restoreAfter(stored: StoredMode, exit: ExitRecord?): Restore {
        // A record from before the stored mode was written belongs to an older process; a reboot leaves no record of
        // its own. A mode that an earlier version stored has no time, so its newest record decides. The times are the
        // wall clock's, as Android's records are, so a change of the clock between them can make a record count wrongly:
        // a stop after the clock moved back looks older than the write, and an older record can look newer than a write
        // made while the clock was behind. Most such cases fall back to the behaviour before the records were read.
        if (exit == null || (stored.writtenAt != null && exit.timestamp < stored.writtenAt)) return Restore.START
        return when (exit.reason) {
            // On Android 13 a stop next to an update may be the owner's, so listening stays off after it too (plan 7E).
            ExitReason.OWNER_STOPPED, ExitReason.UNCLEAR_STOP -> Restore.STAY_OFF
            ExitReason.CRASH -> {
                val restored = stored.restoredAt
                if (restored != null && exit.timestamp - restored < CRASH_AFTER_RESTORE_MILLIS) Restore.CRASHED else Restore.START
            }
            ExitReason.UPDATED, ExitReason.OTHER -> Restore.START
        }
    }

    /**
     * For the debug hook's off: no restore turns Kestrel on in this process from now on. A restore either stops at its
     * next check, or it sent its Event.Start before this returned, so an Event.TurnOff sent afterwards comes after it.
     */
    internal suspend fun skipRestore() {
        withContext(thread) {
            restoreChecked = true
            // As if the owner had chosen a mode.
            wasOn = true
        }
    }

    /** ListeningService, whose instance is [instance], runs in the foreground after its start [startId]. */
    fun onForeground(instance: Any, startId: Int) {
        scope.launch(thread) { foreground(instance, startId) }
    }

    /**
     * ListeningService, whose instance is [instance], runs in the foreground after the problems notification's "Start
     * listening" (section 14.6), its start [startId]. From Off, Kestrel marks this service as asked for before it sends
     * Event.Start, so it never stops the service as one that nobody asked for. While Kestrel is on, nothing changes.
     */
    fun onStartAction(instance: Any, startId: Int) {
        scope.launch(thread) {
            if (serviceState == ServiceState.STOPPED) {
                serviceState = ServiceState.STARTING
                requested = true
                // A reason from an earlier start must never come back.
                offReason = null
            }
            // Event.Start acts only from Off, so a tap after the owner started Kestrel another way changes nothing.
            send(Event.Start())
            foreground(instance, startId)
        }
    }

    /** The service could not take the phone's own sound (section 8.11). Listening goes on as it was. */
    internal fun onSharingFailed(error: Exception) = report("Taking the phone's sound", error)

    /**
     * ListeningService could not enter the foreground; [error] says why. [startAction]: the start came from the
     * problems notification's "Start listening", so the owner asked for it, also while Kestrel is off.
     */
    fun onForegroundFailed(error: Exception, startAction: Boolean = false) {
        scope.launch(thread) {
            // The service stops itself after a failed startForeground(), which Android allows.
            awaitingForeground = false
            when {
                // Section 14.6: Kestrel is off, so the bar and the notification say why the owner's start failed.
                startAction && serviceState == ServiceState.STOPPED ->
                    turnOff("Starting the listening service", error, startFailure(error), notify = true)
                // A start that nobody wants any more: Kestrel turned off before the service reported.
                serviceState == ServiceState.STOPPED -> report("Starting the listening service", error)
                // Also for the running service: a newer start, such as "Start listening", failed, and the service stops
                // itself.
                else -> turnOff("Starting the listening service", error, startFailure(error))
            }
        }
    }

    /** Android destroyed the ListeningService instance [instance], whether Kestrel asked for it or not. */
    fun onServiceDestroyed(instance: Any) {
        scope.launch(thread) { destroyed(instance) }
    }

    // Every change of mode shows the new mode, so the controller sees each change here, in order. This includes the
    // changes that the Orchestrator makes in one run, which the state's collector skips. The Off that every process
    // starts with is not a change, so it never replaces the stored mode before the restore has read it.
    private fun noteMode(mode: Mode) {
        if (mode != Mode.OFF) wasOn = true
        // A start after an Off is the owner's, so a crash after it is not one soon after a restore (section 8.5).
        if (mode == Mode.OFF) restoredAt = null
        remember(mode)
    }

    // Listening and paused count once the voice session's engines have all loaded, so that a start that ends Kestrel's
    // process, such as a native crash or a low-memory kill while the models load, does not come back at every start of
    // the process. Off counts at once, and so does a mode while the microphone is lent: his choice stood before the lesson.
    private fun remember(mode: Mode) {
        // Section 8.5: a call's mode is never stored, but the mode that the call interrupted, which comes back after it.
        val lasting = if (mode == Mode.RINGING || mode == Mode.IN_CALL) state.value.beforeCall ?: return else mode
        if (lasting != Mode.OFF && phaseState.value != SessionPhase.READY && !state.value.lent) return
        if (lasting == lastMode) return
        lastMode = lasting
        modeToStore.value = lasting
    }

    private fun followSafely(state: State) {
        try {
            follow(state)
        } catch (e: Error) {
            // Such as an OutOfMemoryError when the microphone's thread cannot be created. Thrown on, it would end the
            // state's collector, and then nothing would start the service or stop the microphone any more.
            report("Following the listening state", e)
            send(Event.TurnOff)
        }
    }

    private fun follow(state: State) {
        if (state.work != Work.FOLLOWING_UP) followUpCountdown.stop()
        if (state.mode != Mode.OFF && serviceState == ServiceState.STOPPED) start()
        val current = session ?: return
        current.recognition = state.recognition
        // Not while the microphone waits to start again after a failure.
        if (state.microphone && !microphoneOn && microphoneWait == null) {
            try {
                current.startMicrophone()
                microphoneOn = true
            } catch (e: MicrophoneBusyException) {
                // Nothing opened: the thread of an earlier stop has not ended yet. The restart rule waits and tries once
                // more, so listening comes back by itself once that thread has ended, and turns Kestrel off otherwise.
                restartMicrophone(e)
            } catch (e: Exception) {
                // A start that failed after the microphone opened leaves it open until a stop.
                releaseMicrophone(current)
                turnOff("Starting the microphone", e, microphoneFailure())
            }
        } else if (!state.microphone && microphoneOn) {
            microphoneOn = false
            releaseMicrophone(current)
        }
    }

    private fun start() {
        serviceState = ServiceState.STARTING
        // A reason from an earlier start must never come back.
        offReason = null
        // At once, also while a shutdown still closes the session: a tap on the tile lets Kestrel start a foreground
        // service from the background only for a few seconds. The shutdown's stop sees [requested] and leaves the
        // service running, and open() waits for the close.
        requested = true
        try {
            services.start()
            awaitingForeground = true
        } catch (e: Exception) {
            turnOff("Starting the listening service", e, startFailure(e))
        }
    }

    private fun foreground(instance: Any, startId: Int) {
        awaitingForeground = false
        reported = instance
        reportedStartId = startId
        when (serviceState) {
            // The start's report. While a shutdown still closes the session, Android gives the new start to the instance
            // that runs, so the report may come from it, and the shutdown leaves it running.
            ServiceState.STARTING -> {
                serviceState = ServiceState.FOREGROUND
                running = instance
                open()
            }
            // A service that nobody wants any more, such as one whose start came after Kestrel turned off again.
            ServiceState.STOPPED -> scope.launch(thread) {
                lifecycle.withLock { if (serviceState == ServiceState.STOPPED) stopService() }
            }
            // A newer start, such as "Start listening" while Kestrel listens, reached the running service.
            ServiceState.FOREGROUND -> Unit
        }
    }

    private fun destroyed(instance: Any) {
        // A stop must never name an instance that Android has destroyed; a new instance counts its starts anew.
        if (instance === reported) {
            reported = null
            reportedStartId = 0
        }
        if (instance !== running) return
        // Android ended the service on its own, so Kestrel no longer listens, and the Orchestrator must know it.
        // Kestrel says so in place of "Off" (section 14.6).
        running = null
        if (state.value.mode == Mode.OFF) {
            // Android destroyed a service that "Start listening" started before the Orchestrator handled its
            // Event.Start, so no TurnOff follows. That Event.Start must ask Android for a new service.
            serviceState = ServiceState.STOPPED
            requested = false
        }
        // Under the battery restriction, Android 17 stopped the service a minute after it took its foreground on the
        // emulator (prototype P2); Android 13 did not stop it on the A71 (A71 session of sub-project 2, item 2).
        stopBecause(if (conditions.backgroundRestricted()) StopReason.BATTERY_RESTRICTED else StopReason.STOPPED_BY_ANDROID)
    }

    private fun open(refresh: Boolean = false) {
        scope.launch(thread) {
            lifecycle.withLock {
                if (refresh && session != null && listener?.factory !== microphones) endEngines(detachSession())
                if (serviceState != ServiceState.FOREGROUND || session != null) return@withLock
                val revision = microphoneRevision.get()
                val events = Listener(microphones)
                val opened = try {
                    sessions.open(events.factory().also { events.microphone = it }, events)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ModelsNotReadyException) {
                    turnOff("Opening the voice session", e, StopReason.MODELS_MISSING)
                    null
                } catch (e: Exception) {
                    turnOff("Opening the voice session", e, StopReason.ENGINES_FAILED)
                    null
                } catch (e: Error) {
                    // Kestrel must not look as if it listened, and says why, as for a native library that does not
                    // load. AppGraph's handler still logs the error's classes.
                    stopBecause(StopReason.ENGINES_FAILED)
                    endEngines(null)
                    throw e
                }
                if (opened == null || serviceState != ServiceState.FOREGROUND || (revision != microphoneRevision.get() && events.factory !== microphones)) {
                    // A refresh waiting on the lock will open its own session. Never start the obsolete input first.
                    events.active = false
                    endEngines(opened)
                    return@withLock
                }
                session = opened
                listener = events
                phaseState.value = SessionPhase.LOADING
                timeline.opened()
                // Kestrel listens again, so the notification that said why it stopped goes (section 14.6). Before the
                // microphone starts: a microphone that cannot start posts its own reason, which must stay.
                try {
                    notices.clear()
                } catch (e: Exception) {
                    report("Removing the problems notification", e)
                }
                followSafely(state.value)
                // A failure here costs only the call state (section 8.7); watchEngines below only launches.
                startCalls()
                // After followSafely, which starts the microphone, so that a native crash there comes before Listening is
                // stored.
                watchEngines(opened)
            }
        }
    }

    /**
     * Section 8.5: Kestrel listens from the open on, while the session's recogniser and voice still load. Once they have
     * loaded, it stores its mode, so that a start whose loads end Kestrel's process, as a low-memory kill would, does not
     * come back at every start of the process, and the taps of the assistant gesture that waited ask for the task now,
     * when "Yes?" is spoken at once and recognition hears the answer (section 8.6). A load that fails turns Kestrel off
     * and says why, as a failed open does (section 14.6). A session that closed in between changes nothing.
     */
    private fun watchEngines(opened: Session) {
        scope.launch(thread) {
            val failure = try {
                opened.awaitEngines()
                null
            } catch (e: CancellationException) {
                // The session's close stopped its loads.
                return@launch
            } catch (e: Exception) {
                e
            } catch (e: Error) {
                // As in open(): Kestrel must not look as if it listened, and AppGraph's handler logs the error's classes.
                if (session === opened) stopBecause(StopReason.ENGINES_FAILED)
                throw e
            }
            if (session !== opened) return@launch
            when (failure) {
                null -> {
                    phaseState.value = SessionPhase.READY
                    timeline.ready()
                    remember(state.value.mode)
                    commandTaps.ready().takeIf { it.isNotEmpty() }?.let { send(Event.Assist(it)) }
                }
                is ModelsNotReadyException -> turnOff("Loading the speech engines", failure, StopReason.MODELS_MISSING)
                else -> turnOff("Loading the speech engines", failure, StopReason.ENGINES_FAILED)
            }
        }
    }

    private fun detachSession(): Session? {
        val closing = session
        // From now on, the closing session's events, such as a late transcript, are dropped. See Listener.
        listener?.active = false
        session = null
        // At once, not when the close below takes the lock: from now on Kestrel neither speaks nor asks with it.
        if (closing != null) phaseState.value = SessionPhase.CLOSING
        listener = null
        microphoneOn = false
        // A restart of the microphone that waits, and the minute after a restart, belong to the closing session.
        microphoneWait?.cancel()
        microphoneWait = null
        restartedLately?.cancel()
        restartedLately = null
        return closing
    }

    private fun shutdown() {
        val closing = detachSession()
        // An assist that waited for a session is forgotten with the start that failed or was turned off, and its taps end.
        commandTaps.closed()?.let(waitEnds::tryEmit)
        serviceState = ServiceState.STOPPED
        requested = false
        running = null
        scope.launch(thread) {
            lifecycle.withLock {
                try {
                    // The session first, so that Kestrel plays audio only while the service runs (B5).
                    if (closing != null) endEngines(closing)
                } finally {
                    // Also after an Error from close(), so that the service does not run on while the mode is Off.
                    // Decided here, under the lock and after the close: a start may have asked Android for the service
                    // while the session closed, and then the service keeps running. A service that has not called
                    // startForeground() yet reports to foreground(), which stops it then.
                    if (!requested && !awaitingForeground) stopService()
                }
            }
        }
        // The Orchestrator may turn Kestrel on again in the same run of events. Its state then equals the one that the
        // collector saw last, and StateFlow skips an equal value, so follow() would never see this Off.
        scope.launch(thread) { followSafely(state.value) }
        // Last, so that a failure here never keeps the session or the service while Kestrel is off (section 8.7).
        try {
            calls.stop()
        } catch (e: Exception) {
            report("Watching the call state", e)
        }
    }

    /**
     * Section 8.5: the one end of a start's speech engines, behind [lifecycle] and before the service stops. [closing],
     * the session that the start opened, closes first when there is one; then [enginesClosed] lets the native allocator
     * return the memory of every engine that the start loaded, also after an open that failed, whose loaded engines
     * EngineLoads closed before it threw. Each start that reached [VoiceSessions.open] ends here exactly once. The
     * phase is CLOSING while [closing] closes, also for a session that opened after Kestrel was turned off, and CLOSED
     * after.
     */
    private suspend fun endEngines(closing: Session?) {
        if (closing != null) {
            phaseState.value = SessionPhase.CLOSING
            try {
                closing.close()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Closing the voice session", e)
            } finally {
                phaseState.value = SessionPhase.CLOSED
            }
        }
        enginesClosed()
    }

    // Section 8.7: the call state, from now until the session closes. The reports go through the session's listener, so
    // that one that comes after the close is dropped. Without READ_PHONE_STATE nothing comes, and Kestrel never enters
    // Ringing.
    private fun startCalls() {
        val events = listener ?: return
        try {
            calls.start { call -> events.send(Event.CallState(call)) }
        } catch (e: Exception) {
            report("Watching the call state", e)
        }
    }

    private fun stopService() {
        try {
            services.stop(reported, reportedStartId)
        } catch (e: Exception) {
            report("Stopping the listening service", e)
        }
    }

    private fun releaseMicrophone(session: Session) {
        try {
            session.stopMicrophone()
        } catch (e: Exception) {
            report("Stopping the microphone", e)
        }
    }

    /**
     * Section 14.6: a failure of the microphone, such as ERROR_DEAD_OBJECT after Android's audio server restarted, or an
     * exception that the pipeline threw from a frame, need not end listening, nor does a start that an earlier
     * microphone thread refused (MicrophoneBusyException). The microphone, which the caller has stopped or which did not
     * start, starts again after [MICROPHONE_RESTART_MILLIS] if the state still wants it then; a turn-off or a new
     * session cancels the wait in shutdown(). A restart that fails, or a failure within [MICROPHONE_FAILURES_MILLIS] of
     * a restart, turns Kestrel off. The minute counts only from this restart: when the state did not want the microphone
     * as the wait ended, for example because the screen was off, the microphone starts later and no minute counts.
     */
    private fun restartMicrophone(error: Exception) {
        if (restartedLately?.isActive == true) {
            turnOff("The microphone", error, StopReason.MICROPHONE_FAILED)
            return
        }
        report("The microphone", error)
        microphoneWait?.cancel()
        microphoneWait = scope.launch(thread) {
            // Android's audio server needs a moment to come back.
            delay(MICROPHONE_RESTART_MILLIS)
            microphoneWait = null
            if (state.value.microphone) restartedLately = scope.launch(thread) { delay(MICROPHONE_FAILURES_MILLIS) }
            // Starts the microphone if the state wants it; a start that fails turns Kestrel off, and so does a second
            // refusal within the minute.
            followSafely(state.value)
        }
    }

    /** Section 14: Kestrel never fails silently. It turns off and shows why, in place of "Off". */
    private fun turnOff(what: String, error: Exception, reason: StopReason, notify: Boolean = state.value.mode != Mode.OFF) {
        report(what, error)
        stopBecause(reason, notify)
    }

    /**
     * Turns Kestrel off for [reason], which the bar shows in place of "Off", or shows [reason] when Kestrel is off
     * already. While a turn-off for an earlier reason is on its way, that reason stays: the earlier failure caused this
     * one, as when Android destroys a service whose newer start failed. [offReason] is set only here, together with the
     * turn-off, and the next Off consumes it, so while Kestrel is on it tells that a turn-off is on its way. With
     * [notify], the problems notification says it too, because the bar exists only while the accessibility service
     * runs. By default it does so only when Kestrel turns itself off, never after an Off that the owner chose.
     */
    private fun stopBecause(reason: StopReason, notify: Boolean = state.value.mode != Mode.OFF) {
        when {
            state.value.mode == Mode.OFF -> bar.show(reason.text)
            offReason != null -> return
            else -> {
                offReason = reason.text
                // Only the reason that Kestrel acts on: not one while Kestrel is off, nor a later one during a turn-off.
                timeline.stopped(reason.name)
                send(Event.TurnOff)
            }
        }
        // After the turn-off, so that a notification that cannot be posted never keeps Kestrel on.
        if (notify) {
            try {
                notices.show(reason)
            } catch (e: Exception) {
                report("Posting the problems notification", e)
            }
        }
    }

    // Android 14 and later refuse a microphone service without the permission at startForeground(). With the
    // permission, a SecurityException there means that the start came too late after a tap (prototype P2).
    private fun startFailure(error: Exception): StopReason =
        if (error is SecurityException && !conditions.microphoneAllowed()) StopReason.MICROPHONE_PERMISSION else StopReason.BACKGROUND_START

    // Android 13, as on the A71, lets the service start without the permission, and the microphone fails instead.
    private fun microphoneFailure(): StopReason =
        if (conditions.microphoneAllowed()) StopReason.MICROPHONE_FAILED else StopReason.MICROPHONE_PERMISSION

    private fun perform(effect: Effect) {
        try {
            performUnguarded(effect)
        } catch (e: Error) {
            // Such as an OutOfMemoryError. Thrown on, it would end the Orchestrator's loop, and then nothing would turn
            // Kestrel off any more, while the service and the microphone run on. Off also ends a reply that did not start.
            report("An effect", e)
            send(Event.TurnOff)
        }
    }

    private fun performUnguarded(effect: Effect) {
        when (effect) {
            is Effect.Say -> say(effect.reply, effect.cue)
            Effect.StopSaying -> {
                session?.stopSpeaking()
                speechStopped()
            }
            Effect.EndSpeech -> session?.stopSpeaking()
            Effect.EndOwnVoice -> kestrelTurnedOn()
            // The conversation takes the screen's turn itself before a goal acts (design 7.1 of sub-project 7).
            is Effect.Converse -> {
                if (effect.intent is InputIntent.Command) timeline.reacted("task")
                val input = OwnerInput(InputIds.next(), InputChannel.VOICE, effect.intent, clock())
                converse(inputs?.invoke(effect.heard, listener?.microphone, input) ?: input)
            }
            is Effect.EndReply -> replies[effect.reply]?.ended?.complete(false)
            // Cancelling a reply ends it alone, as VoicePlayer.speak says; it ends as a stopped one.
            is Effect.StopQuestion -> questionSpeeches[effect.question]?.cancel()
            is Effect.StopReply -> replySpeeches[effect.reply]?.cancel()
            // The final reply's text no longer waits for a countdown, so a goal's progress may follow it (review A-R2).
            is Effect.NoFollowUp -> bar.release(BarOwner.FinalReply(effect.reply))
            is Effect.RunCommand -> {
                newestCommand = effect.command
                timeline.reacted("command")
                val kind = effect.parsed.javaClass.simpleName
                recentCommands.started(effect.command, kind)
                // Section 14: a command that cannot start says so on the bar.
                val failed = CommandResult(Outcome.FAILED, show = ListeningTexts.COMMAND_FAILED)
                afterStopping({
                    recentCommands.ended(CommandReport(effect.command, kind, Outcome.FAILED))
                    send(Event.CommandEnded(effect.command, failed))
                }) { startCommand(effect) }
            }
            Effect.CancelCommand -> cancelCommand()
            is Effect.AnswerCommand -> conversation?.answered(effect.command, effect.text)
            is Effect.HoldCommand -> conversation?.held(effect.command, effect.hold)
            is Effect.Show -> {
                (effect.feedback as? Feedback.ModeChanged)?.let {
                    noteMode(it.mode)
                    timeline.reacted("mode-${it.mode.name.lowercase()}")
                }
                if (effect.feedback == Feedback.AwaitingTask) timeline.reacted("wait")
                (effect.feedback as? Feedback.FollowUp)?.let {
                    countDown(it)
                    return
                }
                (effect.feedback as? Feedback.Offer)?.let {
                    offerDisplay.countDown(it)
                    return
                }
                if (effect.feedback == Feedback.MicBusy && demotedByBattery()) {
                    // Section 14.6: the microphone stays silenced, and Android may never stop the service: Android 13
                    // did not on the A71 (A71 session of sub-project 2, item 2). Only the first MicBusy asks: when
                    // something else already blocked the microphone, the bar says "Microphone blocked", and Kestrel
                    // stays on until Android stops the service, if it does, when destroyed() names the battery.
                    stopBecause(StopReason.BATTERY_RESTRICTED)
                } else {
                    // The conversation's question and a hand-over's sentence stay until the voice channel releases them.
                    val keep = (effect.feedback as? Feedback.CommandText)?.keep == true ||
                        (effect.feedback as? Feedback.ConversationText)?.keep == true
                    bar.show(text(effect.feedback), keep = keep, owner = owner(effect.feedback))
                }
            }
            // The Orchestrator runs the timers itself.
            is Effect.WaitForTask, Effect.TimeSilence, is Effect.WaitForAnswer, Effect.TimeLateAnswers, is Effect.TimeFollowUp -> Unit
            Effect.StopService -> shutdown()
            // While a goal's round holds the screen, Kestrel's settings do not come to its front (design 6.5 of sub-project 7).
            Effect.OpenSettings -> if (turns.roundHolds()) send(Event.ScreenHeld(null)) else afterStopping { openSettingsOrSayWhy() }
            // Plan 2D's call commands (Effect.CallCommand) still run at once: a ringing call must not wait 3 s.
            is Effect.CallCommand -> carryOut(effect.command)
            is OfferEffect -> offerDisplay.perform(effect)
        }
    }

    // Section 8.7: the call commands act on Android's call or on the screen through binder calls, so they run off the
    // controller's thread. A failure shows its reason on the bar (section 14).
    private fun carryOut(command: Request.Call) {
        scope.launch {
            val failure = try {
                callActions.perform(command)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("A call command", e)
                ListeningTexts.CALL_FAILED
            }
            if (failure != null) bar.show(failure)
        }
    }

    // Section 14: Kestrel never fails silently. Android blocks an activity start from the background without an
    // exception unless Kestrel's accessibility service is on (prototype P1) or Kestrel holds the assistant role, and with
    // only the role Android 13 may block it too (A71 session of sub-project 2, item 5); without the service the bar does
    // not exist either, so Kestrel says why. openSettings waits up to 5 s for the settings, so it runs off the
    // controller's thread.
    private fun openSettingsOrSayWhy() {
        scope.launch {
            val opened = try {
                openSettings()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Opening the settings", e)
                send(Event.SettingsFailed)
                return@launch
            }
            when (opened) {
                SettingsOpening.OPENED -> Unit
                SettingsOpening.NEED_SERVICE -> send(Event.SettingsUnavailable)
                SettingsOpening.BLOCKED -> {
                    // The A71 session and the device test read Kestrel's verdict on the phone.
                    timeline.reacted("settings-blocked")
                    send(Event.SettingsBlocked)
                }
            }
        }
    }

    /**
     * Whether Android took the foreground from the running service because Kestrel's battery use is Restricted. Without
     * Kestrel's accessibility service, Android does this about 30 s after the Quick Settings panel closes, and the
     * first sign is the silenced microphone (prototype P2).
     */
    private fun demotedByBattery(): Boolean {
        val service = running ?: return false
        return conditions.backgroundRestricted() && conditions.demoted(service)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun say(reply: Reply, cue: Cue?) {
        val text = when (reply) {
            Reply.Yes -> ListeningTexts.YES
            Reply.Heard -> ""
            Reply.SettingsNeedService -> ListeningTexts.SETTINGS_NEED_SERVICE
            Reply.SettingsBlocked -> ListeningTexts.SETTINGS_BLOCKED
            is Reply.Text -> reply.text
            is Reply.Command -> reply.text
            is Reply.Channel -> reply.text
            is Reply.Question -> reply.text
        }
        // A command's say() and the voice channel's say() wait for this reply, and return once it has ended in any way.
        val waiting = (reply as? Reply.Channel)?.let { replies[it.reply] }
        val command = (reply as? Reply.Command)?.let { conversation?.takeSpoken(it.command) }
        val end = { leftOut: Boolean ->
            command?.complete(Unit)
            waiting?.ended?.complete(leftOut)
        }
        // Section 14.6: a reply that Kestrel cannot speak, or that Android interrupted, goes to the bar, except "Yes?",
        // which the bar shows already at the start of the wait for the task (Feedback.AwaitingTask), and the texts that
        // the Rules showed already: a command's text, and what the conversation says, asks or hands over (design 11 of
        // sub-project 7). A sound without words has none.
        val kept = reply == Reply.Heard || reply is Reply.Command || reply is Reply.Channel || reply is Reply.Question || (reply as? Reply.Text)?.kept == true
        val showInstead = { if (reply != Reply.Yes && !kept) bar.show(text) }
        val current = session
        if (current == null) {
            // Thrown before the reply starts, so that the Orchestrator ends the reply in its place.
            showInstead()
            end(false)
            error("No voice session")
        }
        // Section 14.6: a reply that Android refused or interrupted goes to the bar, and so does one that a call stopped,
        // because during a call nothing else stops a reply. The call's report usually comes before Android's loss of the
        // focus (prototype P3), so the call's StopSaying ends the reply first.
        val unspoken = { spoke: Spoke ->
            spoke == Spoke.REFUSED || spoke == Spoke.INTERRUPTED || (spoke == Spoke.STOPPED && state.value.inCall)
        }
        val spoken = try {
            when {
                waiting != null -> current.speak(text, waiting.may, cue)
                reply == Reply.Heard -> current.speak(text, { !speechPending() }, cue)
                else -> current.speak(text, cue = cue)
            }
        } catch (e: Exception) {
            end(false)
            throw e
        }
        val question = (reply as? Reply.Question)?.question ?: (reply as? Reply.Channel)?.question
        question?.let { questionSpeeches[it] = spoken }
        (reply as? Reply.Channel)?.let { replySpeeches[it.reply] = spoken }
        // Registered last: nothing after it may throw, or the Orchestrator would end the reply a second time. Only a reply
        // that Kestrel spoke to its end counts as spoken (design 6.6 of sub-project 7).
        spoken.invokeOnCompletion { error ->
            question?.let { questionSpeeches.remove(it, spoken) }
            (reply as? Reply.Channel)?.let { replySpeeches.remove(it.reply, spoken) }
            val spoke = if (error == null) spoken.getCompleted() else null
            if (error != null && error !is CancellationException) {
                report("A reply", error)
                showInstead()
            } else if (spoke != null && unspoken(spoke)) {
                showInstead()
            }
            end(spoke == Spoke.PARTLY)
            send(Event.SpeechEnded(reply, spoken = spoke == Spoke.FINISHED || spoke == Spoke.PARTLY, whole = spoke == Spoke.FINISHED))
        }
    }

    private fun text(feedback: Feedback): String = when (feedback) {
        is Feedback.ModeChanged -> when (feedback.mode) {
            Mode.LISTENING -> ListeningTexts.LISTENING
            Mode.PAUSED -> ListeningTexts.PAUSED
            Mode.RINGING -> ListeningTexts.RINGING
            Mode.IN_CALL -> ListeningTexts.IN_CALL
            Mode.OFF -> (offReason ?: ListeningTexts.OFF).also { offReason = null }
        }
        is Feedback.Heard -> heardText(feedback.text)
        Feedback.MicBusy -> ListeningTexts.MIC_BUSY
        Feedback.AwaitingTask -> ListeningTexts.YES
        Feedback.NoWords -> ListeningTexts.NO_WORDS
        is Feedback.CommandText -> feedback.text
        Feedback.CommandCancelled -> ListeningTexts.CANCELLED
        Feedback.CommandBusy -> ListeningTexts.BUSY
        Feedback.NothingToRepeat -> ListeningTexts.NOTHING_TO_REPEAT
        Feedback.QuestionEnded -> ListeningTexts.QUESTION_ENDED
        Feedback.GoalBusy -> ListeningTexts.GOAL_BUSY
        Feedback.SettingsFailed -> ListeningTexts.CANNOT_OPEN_SETTINGS
        is Feedback.ConversationText -> feedback.text
        is Feedback.FollowUp -> ListeningTexts.goOn(feedback.seconds)
        is Feedback.Offer -> OfferTexts.bar(feedback.bar, feedback.offer.phrase.text, BarCountdown.secondsLeft(feedback.millisLeft))
    }

    // Whose text the bar shows for [feedback]: a command releases its own, and a final reply's follow-up window counts down
    // over it (design 6.6 of sub-project 7).
    private fun owner(feedback: Feedback): BarOwner = when (feedback) {
        is Feedback.CommandText -> BarOwner.Commands
        is Feedback.ConversationText -> feedback.finalReply?.let { BarOwner.FinalReply(it) } ?: BarOwner.Other
        is Feedback.Offer -> BarOwner.Offer(feedback.offer.number)
        else -> BarOwner.Other
    }

    // Design 6.6 of sub-project 7: "Go on…" with the seconds left, until the window ends. It takes the bar only from the
    // final reply that it follows, and stops for good once someone else has shown a text, such as "Microphone blocked",
    // which ends the window in the Rules too.
    private fun countDown(window: Feedback.FollowUp) =
        followUpCountdown.start(BarOwner.FollowUp, from = BarOwner.FinalReply(window.reply), window.seconds * BarCountdown.SECOND_MILLIS, ListeningTexts::goOn)

    // Sections 13.5 and 22.7.2: while privateInput names a kind, or what has the focus is unknown, the bar never shows what
    // Kestrel heard; a failure to read the focus is reported.
    private fun heardText(text: String): String {
        val focus = focus() ?: return ListeningTexts.FOCUS_UNKNOWN
        return when (focus.privateInput) {
            null -> text
            SensitiveKind.PASSWORD -> ListeningTexts.PRIVATE_INPUT
            SensitiveKind.CREDENTIAL, SensitiveKind.DATA_SENSITIVE -> ListeningTexts.PRIVATE_FIELD
        }
    }

    /**
     * Runs [action] at once, or, while an earlier command's job still holds the screen, on [thread] once [turns] gives the
     * screen back (section 7.3). A deferred action that throws is reported, and then [failed] runs.
     */
    private fun afterStopping(failed: () -> Unit = {}, action: () -> Unit) {
        // A cancelled job is no longer active, but it may still run until it completes.
        if (!turns.held()) {
            action()
            return
        }
        scope.launch(thread) {
            turns.commandEnded()
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("An effect", e)
                failed()
            } catch (e: Error) {
                // As in perform(): such as an OutOfMemoryError. Off also ends a command that never started.
                report("An effect", e)
                send(Event.TurnOff)
            }
        }
    }

    // Section 7.3: the command's job in [scope]. Its end goes to the Orchestrator, and its report to [commandReports].
    private fun startCommand(effect: Effect.RunCommand) {
        val kind = effect.parsed.javaClass.simpleName
        // A command that was cancelled while it waited for a cancelled job that held the screen in [turns] never runs.
        if (effect.command <= cancelledCommand) {
            publish(CommandReport(effect.command, kind, Outcome.CANCELLED))
            return
        }
        val talk = Conversation(effect.command, effect.spokeAt)
        // One report per command: a cancel that comes after the body's last check changes nothing. The body writes it
        // before the job completes, and the handler runs only after that.
        var reported = false
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                commands.run(effect.parsed, effect.heard, talk)
            } catch (e: Exception) {
                // A cancellation that is not the job's own, such as a timeout inside the command, is a failure.
                ensureActive()
                report("An instant command", e)
                CommandResult(Outcome.FAILED, show = ListeningTexts.COMMAND_FAILED)
            } finally {
                // A text that the command kept on the bar fades from now on, unless a newer command has started since,
                // as after a stuck job (section 7.3); that command releases its own text.
                if (startedCommand == effect.command) bar.release(BarOwner.Commands)
            }
            // A command that was cancelled while Android finished its last call ends here, without a result.
            ensureActive()
            send(Event.CommandEnded(effect.command, result))
            reported = true
            publish(CommandReport(effect.command, kind, result.outcome))
        }
        job.invokeOnCompletion { error ->
            if (reported) return@invokeOnCompletion
            when (error) {
                null -> Unit
                is CancellationException -> publish(CommandReport(effect.command, kind, Outcome.CANCELLED))
                else -> {
                    // Such as an OutOfMemoryError: the command still ends, or Kestrel would wait for it for ever.
                    send(Event.CommandEnded(effect.command, CommandResult(Outcome.FAILED, show = ListeningTexts.COMMAND_FAILED)))
                    publish(CommandReport(effect.command, kind, Outcome.FAILED))
                }
            }
        }
        // Design 6.5 of sub-project 7: the screen's turn decides at once whether the command may start. While a goal's round
        // holds the turn, it does not, whatever the Orchestrator reads of the goal's phase, and the Orchestrator hears so.
        // Once started, the command holds the screen until its job has ended; a round that needs the screen meanwhile for
        // the owner's newer input has the Orchestrator cancel it.
        if (!turns.startCommand(job, InputIds.newest()) { send(Event.ScreenWanted(effect.command)) }) {
            // The job never starts; its completion reports the command as cancelled.
            job.cancel()
            send(Event.ScreenHeld(effect.command))
            return
        }
        conversation = talk
        startedCommand = effect.command
        commandJob = job
        job.start()
    }

    // Section 7.3: the cancelled job still holds the screen in [turns] until it has completed, so that nothing new acts on
    // the screen before, also when Android finishes a gesture or a binder call of it.
    private fun cancelCommand() {
        cancelledCommand = newestCommand
        conversation = null
        val job = commandJob ?: return
        commandJob = null
        job.cancel()
        turns.stopped(job)
    }

    private fun publish(done: CommandReport) {
        recentCommands.ended(done)
        reports.tryEmit(done)
    }

    /**
     * How command number [command] talks to the owner (section 7.3). The Orchestrator speaks and shows what it says and
     * asks; [answered] and [held] come from its effects on [thread].
     */
    private inner class Conversation(private val command: Int, override val spokeAt: Long? = null) : CommandConversation {
        @Volatile
        private var spoken: CompletableDeferred<Unit>? = null

        @Volatile
        private var answer: CompletableDeferred<String?>? = null

        @Volatile
        private var held = false

        override suspend fun say(text: String) {
            val ended = CompletableDeferred<Unit>()
            spoken = ended
            send(Event.CommandSays(command, text))
            ended.await()
        }

        override suspend fun ask(question: String): String? {
            val reply = CompletableDeferred<String?>()
            answer = reply
            send(Event.CommandAsks(command, question))
            return reply.await()
        }

        override fun keep(text: String) = bar.show(text, keep = true, owner = BarOwner.Commands)

        override suspend fun countdown(millis: Long, text: (secondsLeft: Int) -> String): Boolean {
            held = false
            send(Event.CommandCounts(command, counting = true))
            try {
                var left = millis
                var heldFor = 0L
                var shown = -1
                while (left > 0) {
                    val seconds = ((left + 999) / 1_000).toInt()
                    if (!held && seconds != shown) {
                        keep(text(seconds))
                        shown = seconds
                    }
                    delay(TICK_MILLIS)
                    if (!held) {
                        left -= TICK_MILLIS
                    } else {
                        heldFor += TICK_MILLIS
                        if (heldFor >= HOLD_LIMIT_MILLIS) return false
                    }
                }
                return true
            } finally {
                send(Event.CommandCounts(command, counting = false))
            }
        }

        /** The waiting say() of this command, which the reply that starts now ends; null when none waits. */
        fun takeSpoken(number: Int): CompletableDeferred<Unit>? = if (number == command) spoken.also { spoken = null } else null

        fun answered(number: Int, text: String?) {
            if (number == command) answer?.complete(text)
        }

        fun held(number: Int, hold: Boolean) {
            if (number == command) held = hold
        }
    }

    private fun speechPending(): Boolean = listener?.pending == true

    /**
     * Where one session reports. It goes quiet when the session starts to close. [send] returns at once, and the
     * Orchestrator checks [active] when the event's turn comes, on [thread], after every event that was sent before it:
     * an event that a session thread sends just as Kestrel turns off is dropped once the shutdown has run, and never acts
     * on the next state. The events keep the order in which they were sent.
     */
    private inner class Listener(val factory: () -> Microphone) : SessionListener {
        @Volatile
        var pending = false
            private set

        override fun pendingInput(active: Boolean) {
            pending = active
            inputPending(active)
        }

        // Written on [thread]; read there by the Orchestrator's check and by microphoneFailed, and on a session thread by
        // transcriptionFailed.
        @Volatile
        var active = true

        // The microphone that the session records with, set on [thread] before the session opens: the debug hooks' seam
        // [inputs] gets it with each spoken input.
        var microphone: Microphone? = null

        override fun send(event: Event) {
            if (active) {
                if (event is Event.Spotted) {
                    spotted.incrementAndGet()
                    voiceCounts.spotted(event.keyword)
                    (microphone as? MicrophoneSignals)?.keyword()
                }
                if (event == Event.Speaking) (microphone as? MicrophoneSignals)?.speechStarted()
                if (event is Event.Heard) {
                    voiceCounts.heard(event)
                    timeline.speechEnded(event.endedAt)
                    timeline.transcript(event.closedAt)
                    if (transcripts?.invoke(event) == false) return
                }
            }
            orchestrator.send(event) { active }
        }

        override fun microphoneFailed(error: Exception) {
            // The microphone's own thread cannot stop the microphone, so the controller's thread does.
            scope.launch(thread) {
                val current = session
                if (!active || current == null) return@launch
                if (microphoneOn) {
                    microphoneOn = false
                    releaseMicrophone(current)
                }
                restartMicrophone(error)
            }
        }

        override fun transcriptionFailed(error: Exception) {
            if (active) report("A transcription", error)
        }
    }

    private companion object {
        // Android's audio server needs about this long to come back after it restarted (section 14.6).
        const val MICROPHONE_RESTART_MILLIS = 1_000L

        // A failure within this time after a restart turns Kestrel off.
        const val MICROPHONE_FAILURES_MILLIS = 60_000L

        // How often a countdown looks at its hold, and how long the holds may last in all before it gives up, so that
        // speech in the background cannot hold a call for ever (design D2 of sub-project 3).
        const val TICK_MILLIS = 100L
        const val HOLD_LIMIT_MILLIS = 30_000L
    }
}
