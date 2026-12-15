package dev.kestrel.conversation.goal

import dev.kestrel.agent.AgentPorts
import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.goal.GoalPort
import dev.kestrel.agent.goal.HistoryPort
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.OwnerPort
import kotlinx.coroutines.flow.Flow

/**
 * What a goal's round needs from Kestrel's phone (design 5.5 and 7.1 of sub-project 7). `:app`'s `AppGoalEnvironment`
 * (plan 7D) implements it, with `RoundModels` for the model choice: the model or the debug build's scripted model and
 * live session, the screen and the touch watcher, the data tools, the self-chat aliases and the call backstop. The JVM
 * tests use the fixtures' `FakeGoalEnvironment`.
 */
interface GoalEnvironment {
    /** The ports and settings of one round of [start], or why it cannot start. */
    suspend fun prepare(start: RoundStart): RoundSetup

    /** Kestrel's final words for [report], `:app`'s `AgentTexts.sentence` with the profile's provider name. */
    fun sentence(report: TaskReport): String

    /**
     * The command whose pin is [pin] has ended for good, and the conversation has stored that end (spec 22.5.2; plan 8C):
     * the store may now let go of the revisions that only this pin kept, and keeps those that any other open pin names.
     * It returns at once; the environment does its work in the background and reports a failure by its class.
     */
    fun commandEnded(pin: GuidancePin)
}

/**
 * One round to prepare: the input's [command] number, the debug hook's [options] (`live`, `model`, and in a debug build
 * the evaluation's session), the round's own [owner], [goal] and [history], which the environment puts into the agent's
 * ports, the conversation's [model] choice, which the environment resolves into the round's model (spec 22.2.6; plan 8B),
 * and what the round reads of the customizations, [guidance] (spec 22.5.2; plan 8C), which also says whether it is a round
 * of a goal or the model call of "save that as" ([RoundGuidance.Routine]; D23 of sub-project 5), which needs no screen and
 * no touches.
 */
class RoundStart(
    val command: Int,
    val options: Map<String, String>,
    val owner: OwnerPort,
    val goal: GoalPort,
    val history: HistoryPort,
    val model: ModelChoice,
    val guidance: RoundGuidance,
) {
    override fun toString(): String = "RoundStart(command=$command, options=${options.keys.sorted()}, model=$model, guidance=$guidance)"
}

/**
 * What a round reads of the customizations (spec 22.5.2; plan 8C). A command's record is the one source of its pin: its
 * first round pins, and every later round reads the pin that its record keeps.
 */
sealed interface RoundGuidance {
    /**
     * A command's first round: the environment pins the approved revisions of the context that the round's options name,
     * and names the pin in [RoundSetup.Ready.pin] (none when it reads no customizations).
     */
    data object PinFirst : RoundGuidance

    /** A later round of a command, which reads [pin], its record's; its [RoundSetup.Ready.pin] is that same pin. */
    data class Pinned(val pin: GuidancePin) : RoundGuidance {
        override fun toString(): String = "Pinned($pin)"
    }

    /**
     * "Save that as": the round reads no customizations, so its [RoundSetup.Ready.pin] is null, and the routine goes into
     * the memory of [context], the context that the saved goal ran in ([RoundSetup.Ready.context]), never another's.
     */
    data class Routine(val context: CustomizationContext) : RoundGuidance {
        override fun toString(): String = "Routine(context=${context::class.simpleName})"
    }
}

/** What [GoalEnvironment.prepare] gives. */
sealed interface RoundSetup {
    /**
     * Everything that the round's agent needs: its [ports] and [settings], its [taskId] for the logs, the contact names
     * that the allowance may read ([knownNames]), the owner's [touches] while the watcher runs, whether a finished goal
     * may ask after its report, by voice its first suggestion ([asksAfterReport]: never in a debuggable build, plan 8E),
     * the customization [context] that the round runs in, whose memory its ports hold, the [pin] that the round reads, as
     * its start's [RoundGuidance] says, which is of that context, [testModeLifted], whether the round runs with test mode's
     * recipient rule lifted, which only a debug build's benchmark session on a verified kestrel-aw asks (plan 9B,
     * decision 6), [limits], the command's own limits in place of the conversation's, which only such a session gives
     * (decision 23), and [release], which stops the watcher.
     */
    class Ready(
        val ports: AgentPorts,
        val settings: AgentSettings,
        val taskId: String,
        val knownNames: Set<String>,
        val touches: Flow<Unit>,
        val asksAfterReport: Boolean,
        val context: CustomizationContext,
        val pin: GuidancePin?,
        val testModeLifted: Boolean = false,
        val limits: GoalLimits? = null,
        val release: suspend () -> Unit,
    ) : RoundSetup {
        init {
            require(pin == null || pin.context == context) { "A round's pin is of the round's context" }
        }

        override fun toString(): String =
            "Ready(knownNames=${knownNames.size}, asksAfterReport=$asksAfterReport, context=${context::class.simpleName}, pin=$pin, testModeLifted=$testModeLifted, limits=$limits)"
    }

    /** The round cannot start: [sentence] is what Kestrel says, and [end] the goal's end, as `NO_PROFILE` or `MODEL_UNUSABLE`. */
    data class Refused(val sentence: String, val end: EndReason) : RoundSetup {
        override fun toString(): String = "Refused(${sentence.length} chars, end=$end)"
    }
}

/**
 * The screen's turn (spec 7.3; design 6.5 and 7.1 of sub-project 7), the one rule for who acts on the screen, in both
 * directions: [take] gives a goal's round the turn once no instant command holds the screen, and the round holds it until
 * [release], so that no instant command starts while it acts. [after] is the number of the owner's input that lets the round act
 * now (`OwnerInput.id`), or null for a round that goes on by itself. A command that the owner started before that input is
 * asked to let go (the Orchestrator cancels it), because his newer input chose the goal; a command that he started after
 * it, or while the round goes on by itself, is his newest act, so the round waits until its job has ended (D15; spec 7.3).
 * [take] is true when it waited, because the screen may have changed meanwhile. Each round takes the turn at its start and
 * as every wait for the owner ends, and lets go as each such wait starts, so that the instant commands work during its
 * hand-overs and pauses, and when it ends, on every path (`GoalRunner`, `TaskRun.waitForOwner`); a pause that the
 * conversation starts lets go of it as soon as no step that a gate let through can act any more, at once while the round
 * waits for its model (`ScreenTakingGoal`; plan 7E).
 * [waiting] hears it each time a [take] starts to wait for an instant command that goes on, the owner's newest act, so
 * that the conversation's view can say why the goal does not move (plan 7E); a command that the round has asked to let go
 * is no such wait. `:app`'s `ScreenTurns` (plan 7D) implements it.
 */
interface ScreenTurn {
    suspend fun take(after: Long?, waiting: () -> Unit): Boolean

    fun release()
}
