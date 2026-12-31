package dev.kestrel.agent.goal

import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.transcript.TurnEvent
import kotlinx.coroutines.flow.StateFlow

/** 30 seconds of speech, the end pause and up to four seconds of transcription (spec 8.3 and 11.2). */
const val SPOKEN_INPUT_MILLIS = 35_000L

/**
 * What a task run needs from the goal around it (design 5.4 of sub-project 7): `:core:conversation`'s `RunningGoal`
 * implements it for each goal's round, and `GoalRunner`'s "save that as" round passes [NoGoal]. The run drains the
 * owner's steering before each model call (design 7.3), says when each step starts (design 10.5), reports each checklist
 * that the rules accepted (design 7.2), and traces what the command's record needs as it happens, so that the record
 * survives the end of Kestrel's process (design 8.1).
 */
interface GoalPort {
    /** Input still being recognised or routed. A round without a conversation has none. */
    val pendingInputs: StateFlow<Int>? get() = null

    /** Non-consuming check at dispatch. Only the next model turn may take the words. */
    val steeringWaiting: Boolean get() = false

    /** The owner's steering since the last call, oldest first; the loop drains it before each model call. */
    fun takeSteering(): List<Steer>

    /**
     * Step [step] of the run starts: its waits are over, its steering is drained, and its model call comes next. The goal
     * shows the number, as the bar's "Step 12 · 3 of 7" (design 10.5); it must not block.
     */
    fun stepStarted(step: Int)

    /**
     * What the running step does, once Android took its action and never before the owner's yes: "Opening Keep" (spec 8.9),
     * without a message's words and with each vault value by its kind's words. The goal shows it on the bar and may say it; it must not block.
     */
    fun doing(text: String)

    /** The model's checked checklist; the goal stores and shows it. */
    suspend fun checklistChanged(checklist: Checklist)

    /** Something that the command's record needs, as it happens. */
    suspend fun traced(entry: TraceEntry)

    /**
     * One event of the run for the transcript (spec 22.2.2; plan 8A), as it happens; returns once the conversation has
     * tried to store it, so that a run that the end of Kestrel's process cuts keeps every event before the cut.
     */
    suspend fun event(event: TurnEvent)

    /**
     * The run's closing events (plan 8A): queued in their order without waiting for the store, so that "stop" or a touch
     * ends the goal as fast as it did; nothing of the run acts after them.
     */
    fun lastEvents(events: List<TurnEvent>)

    /**
     * Takes the screen's turn as a wait for the owner ends (design 6.5 of sub-project 7; `TaskRun.waitForOwner`): returns
     * once no instant command holds the screen; true when it waited, because the screen may have changed meanwhile. A run
     * without a goal around it, as "save that as", acts on no screen and takes nothing.
     */
    suspend fun takeScreen(): Boolean = false

    /**
     * Lets go of the screen's turn as a wait for the owner starts (design 6.5 of sub-project 7; `TaskRun.waitForOwner`), so
     * that his instant commands can run while he has the phone. A run without a goal around it holds no turn.
     */
    fun releaseScreen() = Unit

    /**
     * Whether a round of this goal typed a vault value (plan 8E), which the goal's record keeps ([TraceEntry.SecretTyped]):
     * a goal that did gives no route to the learning (spec 22.5.7). A run without a goal around it knows none.
     */
    val secretTyped: Boolean get() = false

    /**
     * Whether a round of this goal used a web tool (D55), which the goal's record keeps ([TraceEntry.WebUsed]): such a goal
     * gives no recording, because its later steps can hold what the web said that day.
     */
    val webUsed: Boolean get() = false

    /** No later round may record actions without the screen condition that they depended on (spec 11.7). */
    val screenWaitUsed: Boolean get() = false

    /**
     * The id of the conversation whose goal this is (plan 8H): a skill offer keeps it, so that its draft uses that
     * conversation's model choice. A run without a goal around it has none.
     */
    val conversation: String? get() = null
}

/** How the owner gave a steering message (design 7.3 and D9 of sub-project 7): spoken after "Kestrel", or typed. */
enum class SteerChannel(val wire: String) { SPOKEN("spoken"), TYPED("typed") }

/**
 * One steering message of the owner's while the goal acts (design 7.3 of sub-project 7): his own words, which count as his
 * and extend the run's allowance. The loop names the step after which it came. toString prints only the length.
 */
data class Steer(val text: String, val channel: SteerChannel) {
    override fun toString(): String = "Steer(text=${text.length} chars, channel=$channel)"
}

/**
 * What a run traces for the command's record (design 8.1 of sub-project 7): never an observation, a screenshot, an OCR
 * line or a tool's arguments (D3), and never a vault value, which every text names by its kind's words. Every text was
 * redacted once, when it entered the run. toString prints only kinds and lengths.
 */
sealed interface TraceEntry {
    /** The owner's request of a run that is no resume. */
    data class Requested(val text: String) : TraceEntry {
        override fun toString(): String = "Requested(${text.length} chars)"
    }

    /** What Kestrel said: a `say`, a hand-over's sentence or a permission request's reason. */
    data class Said(val text: String) : TraceEntry {
        override fun toString(): String = "Said(${text.length} chars)"
    }

    /** A question or a confirmation that Kestrel asked. */
    data class Asked(val text: String) : TraceEntry {
        override fun toString(): String = "Asked(${text.length} chars)"
    }

    /** The owner's answer: his words, a number, yes or no. */
    data class Answered(val text: String) : TraceEntry {
        override fun toString(): String = "Answered(${text.length} chars)"
    }

    /**
     * A data tool's result of step [step], as the model saw it: quoted and escaped. [items] is how many items it held, as
     * the step's outcome counted them; the result's note below them, such as "3 contacts match", is none.
     */
    data class Data(val tool: String, val step: Int, val text: String, val items: Int) : TraceEntry {
        override fun toString(): String = "Data(tool=$tool, step=$step, items=$items, text=${text.length} chars)"
    }

    /** An app that an executed step acted in or opened, by its launcher [label], redacted and cut as a label on the screen is. */
    data class AppUsed(val label: String, val packageName: String) : TraceEntry {
        override fun toString(): String = "AppUsed(label=${label.length} chars, package=${packageName.length} chars)"
    }

    /** A wait for a time of the owner's ended (spec 11.4), in Kestrel's own words: "Waited until 14:33". */
    data class Waited(val text: String) : TraceEntry {
        override fun toString(): String = "Waited(${text.length} chars)"
    }

    /** A line of the ledger: what Kestrel did, in its own words (design D24 of sub-project 5). */
    data class Did(val line: String) : TraceEntry {
        override fun toString(): String = "Did(${line.length} chars)"
    }

    /** The run did something that can change the phone (spec 14.5), traced once, also when no [Did] names it. */
    data object Acted : TraceEntry

    /** The revisions that the command pinned at its first round (spec 22.5.2; plan 8C), which its record keeps. */
    data class Pinned(val pin: GuidancePin) : TraceEntry {
        override fun toString(): String = "Pinned($pin)"
    }

    /** A round typed a vault value (plan 8E): the record keeps it for good, and no later round of the goal learns a route. */
    data object SecretTyped : TraceEntry

    /** A round is about to use a web tool (D55): the record keeps it for good, and no later round of the goal is recorded as a routine. */
    data object WebUsed : TraceEntry

    /** Recorded before the first watch starts, even if it never finishes. */
    data object ScreenWaitUsed : TraceEntry

    /**
     * `skill` loaded the skill or instructions file of [name], or a file of that skill (spec 22.6.2; plan 8F), traced once
     * in a run, in its record's form: the record keeps each name once, and a resumed run's task message names them.
     */
    data class Loaded(val name: String) : TraceEntry {
        override fun toString(): String = "Loaded(${name.length} chars)"
    }

    /**
     * The run's context holds the skill that the owner started the command with by its `/` (spec 22.6.3; plan 8F): the
     * record keeps that it started, which a `/name` of no skill that he may start never did.
     */
    data object SkillStarted : TraceEntry
}

/** The goal of a round that serves no goal, as "save that as" (plan 7D): no steering, and nothing kept or shown. */
object NoGoal : GoalPort {
    override fun takeSteering(): List<Steer> = emptyList()

    override fun stepStarted(step: Int) = Unit

    override fun doing(text: String) = Unit

    override suspend fun checklistChanged(checklist: Checklist) = Unit

    override suspend fun traced(entry: TraceEntry) = Unit

    override suspend fun event(event: TurnEvent) = Unit

    override fun lastEvents(events: List<TurnEvent>) = Unit
}
