package dev.kestrel.agent

import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.Recording
import dev.kestrel.providers.http.ProviderError
import kotlinx.coroutines.CancellationException

/** Why a task ended (design D7, D13, D16, D18, D21 and D24). `:app`'s `AgentTexts` turns it into the spoken sentence. */
enum class EndReason {
    FINISHED,
    UNVERIFIED,
    FAILED_BY_MODEL,
    CANCELLED,
    DECLINED,
    HAND_OVER_EXPIRED,

    /** The owner said no to "Continue?" at a round's limit (design 7.4 of sub-project 7). */
    STOPPED_AT_LIMIT,

    /** "Continue?" at a round's limit got no answer; a goal stays open and is held (design 7.4 of sub-project 7). */
    PAUSED_AT_LIMIT,

    /**
     * The owner's touch interrupted a goal (D13 of sub-project 7), or Kestrel's own screen stayed in front (design 10.2);
     * [TaskReport.interruption] says which. A goal stays open and is held.
     */
    INTERRUPTED,
    STUCK,
    INVALID_CALLS,
    PROVIDER,
    NO_PROFILE,
    NO_SCREEN,
    AGENT_FREE,
    PAUSED_TOO_LONG,

    /** Test mode blocked a send, a call or `compose_sms` (D18). */
    TEST_MODE,

    /** A local Ollama model cannot hold the fixed part and two observations (D32 item 10). */
    CONTEXT_TOO_SMALL,

    /** The profile check refused the model that the task needs (D32 items 36 and 37); [TaskReport.detail] says why. */
    MODEL_UNUSABLE,

    /** An unexpected failure inside the agent; it is reported through `graph.errors` by its class (D32 item 48). */
    KESTREL_ERROR,
}

/**
 * How `:app` cancels a task's job with a reason (design D2): "stop" or a new task after "stop" give [EndReason.CANCELLED],
 * the end of a 30-minute pause gives [EndReason.PAUSED_TOO_LONG], and a touch gives [EndReason.CANCELLED] for today's
 * tasks and [EndReason.INTERRUPTED] with [Interruption.TOUCH] for a goal (D13 of sub-project 7). An interruption always
 * has its cause, and no other reason has one. Any other CancellationException counts as [EndReason.CANCELLED].
 */
class TaskCancellation(val reason: EndReason, val interruption: Interruption? = null) : CancellationException("The task was cancelled: $reason") {
    init {
        require((reason == EndReason.INTERRUPTED) == (interruption != null)) { "An interruption has a cause, and only it has one." }
    }
}

/** What interrupted a run that ended as [EndReason.INTERRUPTED] (plan 7A; D13 and design 10.2 of sub-project 7). */
enum class Interruption {
    /** The owner touched the screen while a goal acted, which held the goal. */
    TOUCH,

    /** Kestrel's own screen stayed in front of the app that the run would observe, longer than the owner port waits. */
    KESTREL_SCREEN,

    /**
     * Android refused the goal service, so the goal could not go on working in the background (plan 7E; design 10.6 of
     * sub-project 7).
     */
    BACKGROUND_REFUSED,
}

/**
 * What entered one run's sent requests (spec 22.9.4; plan 8I, change 8), by count only: the distinct instructions files
 * whose text entered ([files]: always-on, by scope, steered or loaded), the distinct memory entries ([entries]), the
 * distinct skills whose `SKILL.md` entered, loaded or started with `/` ([skills]), the model's calls of `skill` and
 * `memory` ([skillCalls], [memoryCalls]), the tokens of the standing block as it entered the run's first request
 * ([standingTokens]) and the sum of the tokens of each distinct guidance text that entered after it ([guidanceTokens]:
 * the scoped parts, the loads, the linked files and the skill started with `/`), each by `GuidanceText.tokens`, the
 * budgets' one rule. A text that a budget left out never entered and counts nothing. Never a text, a name or a path.
 */
data class ContextCounts(
    val files: Int,
    val entries: Int,
    val skills: Int,
    val skillCalls: Int,
    val memoryCalls: Int,
    val standingTokens: Int,
    val guidanceTokens: Int,
) {
    companion object {
        val NONE = ContextCounts(0, 0, 0, 0, 0, 0, 0)

        /**
         * A command's counts over its [runs] (plan 8I, change 8): the sum of their `skill` and `memory` calls and the largest
         * of each other count, because a union of counts cannot be computed and the largest is what the command held at its
         * largest; [NONE] for a command without a run.
         */
        fun ofCommand(runs: List<ContextCounts>): ContextCounts = ContextCounts(
            files = runs.maxOfOrNull { it.files } ?: 0,
            entries = runs.maxOfOrNull { it.entries } ?: 0,
            skills = runs.maxOfOrNull { it.skills } ?: 0,
            skillCalls = runs.sumOf { it.skillCalls },
            memoryCalls = runs.sumOf { it.memoryCalls },
            standingTokens = runs.maxOfOrNull { it.standingTokens } ?: 0,
            guidanceTokens = runs.maxOfOrNull { it.guidanceTokens } ?: 0,
        )
    }
}

/**
 * The end of one task (design D24 and D28), which `Agent.run` hands to its caller once on every path. [summary] is the
 * model's `finish` summary or the task's last words, already in their spoken form (placeholders as their kind's words, at
 * most 600 characters); it is null after a declined confirmation. [detail] is Kestrel's own part of the sentence: the
 * agent-free app's label, a block's reason, the model's `fail` reason or the profile check's sentence. [sends] are
 * Kestrel's lines for the confirmed sends ("Sent to My Notes on Viber."), [recipients] the confirmed recipients, and the
 * counts are those that the debug hook `agent-task -Result` reports (D28). A `FINISHED` task that typed no vault value
 * carries its [recording], which `:app` keeps for 10 minutes for "Kestrel, save that as <name>" (D23). [checklist] is the run's checklist at its end, which the
 * report of a round's limit names (plan 7A; design 7.4 of sub-project 7). [interruption] is what interrupted an
 * [EndReason.INTERRUPTED] run, and null for every other end. [path] names each of the run's steps for the evaluation's
 * record ([StepNote]; spec 16.5), which `agent-task -Result` answers. [suggestions] are the suggestions of a verified task:
 * its memory entries' first, then its routes', then its skill offer (plans 8E and 8H). [context] counts what entered the
 * run's sent requests (spec 22.9.4; plan 8I). toString prints only kinds and counts (D25).
 */
data class TaskReport(
    val end: EndReason,
    val detail: String? = null,
    val summary: String? = null,
    val error: ProviderError? = null,
    val ledger: List<String> = emptyList(),
    val sends: List<String> = emptyList(),
    val recipients: List<String> = emptyList(),
    val steps: Int = 0,
    val workMillis: Long = 0,
    val credits: Double = 0.0,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cacheRead: Long = 0,
    val cacheWrite: Long = 0,
    val confirmed: Int = 0,
    val unconfirmed: Int = 0,
    val beforeTestMode: Int = 0,
    val shareItems: Int = 0,
    val modelId: String? = null,
    val recording: Recording? = null,
    /**
     * The suggestions that this verified task made (spec 22.5.7 and 22.8.1), which the conversation offers the owner: its
     * memory entries' first, then its routes', then the offer to save it as a skill (plan 8H, "Changes to the design" 15 and 16).
     */
    val suggestions: List<SuggestionRef> = emptyList(),
    val checklist: Checklist? = null,
    val interruption: Interruption? = null,
    val path: List<StepNote> = emptyList(),
    val context: ContextCounts = ContextCounts.NONE,
) {
    init {
        require((end == EndReason.INTERRUPTED) == (interruption != null)) { "An interruption has a cause, and only it has one." }
    }

    override fun toString(): String =
        "TaskReport(end=$end, error=$error, detail=${detail?.length}, summary=${summary?.length}, ledger=${ledger.size}, " +
            "sends=${sends.size}, recipients=${recipients.size}, steps=$steps, workMillis=$workMillis, credits=$credits, " +
            "tokens=${inputTokens + outputTokens}, cacheRead=$cacheRead, confirmed=$confirmed, unconfirmed=$unconfirmed, " +
            "beforeTestMode=$beforeTestMode, shareItems=$shareItems, recording=${recording != null}, " +
            "suggestions=${suggestions.size}, checklist=$checklist, interruption=$interruption, path=${path.size}, context=$context)"
}
