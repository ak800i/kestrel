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
    NOT_RESPONDING,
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

    /** The page that the task watched was lost, or the phone was locked or in a call. */
    SCREEN_LOST,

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
 * budgets' one rule. A text that a budget left out never entered and counts nothing. Never a text, a name or a path. A
 * command runs the agent once (a goal's round is one `Agent.run`), so these are its counts too; `:tools:eval` joins the
 * counts of a run of several commands by its own `ContextCounts.ofCommand` (plan 8I, change 8).
 */
data class ContextCounts(
    val files: Int,
    val entries: Int,
    val skills: Int,
    val skillCalls: Int,
    val memoryCalls: Int,
    val standingTokens: Int,
    val guidanceTokens: Int,
)

/**
 * What the working memory did in one run (plan 9A, decision 2's measure): the requests that a compaction changed
 * ([compactions]); the facts, a data tool's lines or a `look_closer` step's observation, that a compaction shrank or left
 * out ([factsShrunk]); how many of those the run then read again by the same data tool with the same arguments
 * ([factsReread]); and the steps that brought an observation whose fingerprint belongs to an observation that a compaction
 * had shrunk or left out ([screensReopenedAfterShrink]). Counts only.
 */
data class MemoryCounts(
    val compactions: Int = 0,
    val factsShrunk: Int = 0,
    val factsReread: Int = 0,
    val screensReopenedAfterShrink: Int = 0,
)

/**
 * One model's part of a run (spec 11.7; plan 8I's fix round, F1): the model that answered ([modelId], the profile's model
 * of the role that it answered in), and the AI Credits and tokens of every response that it gave in the run. A run that
 * escalated to the versatile model has one for each model, so that its cost is explained by the model that caused it.
 * Model IDs and numbers only.
 */
data class ModelUsage(
    val modelId: String,
    val credits: Double = 0.0,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cacheRead: Long = 0,
    val cacheWrite: Long = 0,
) {
    /** This model's usage with [other]'s added, which must be the same model's. */
    operator fun plus(other: ModelUsage): ModelUsage {
        require(other.modelId == modelId) { "Only one model's usage adds up." }
        return ModelUsage(
            modelId, credits + other.credits, inputTokens + other.inputTokens, outputTokens + other.outputTokens,
            cacheRead + other.cacheRead, cacheWrite + other.cacheWrite,
        )
    }

    override fun toString(): String =
        "ModelUsage(modelIdLength=${modelId.length}, credits=$credits, in=$inputTokens, out=$outputTokens, cacheRead=$cacheRead, cacheWrite=$cacheWrite)"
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
 * run's sent requests (spec 22.9.4; plan 8I): present means measured, so only the run's own `TaskRun` gives it, and a
 * report built anywhere else (a refusal, a local end, a cancelled or failed round, a held goal's end) holds none rather
 * than zeros that nothing measured. [claim] is the run's final claim ([Claim]; plan 9B, decision 25), and [said] holds the
 * texts of its `say` calls as the owner heard them, and [answer] the exact answer of its `finish` in its spoken form, which
 * only a debug build's benchmark session hands on (`BenchmarkAnswer`). [failure] is where Kestrel's own failure ended an [EndReason.KESTREL_ERROR] run. [modelId] is the model that the run started with, the profile's lightweight model, and [usage] each model that answered the run, in the order of their first answers, with its own credits and tokens
 * (spec 11.7; plan 8I's fix round, F1): the run's [credits] and tokens are their sums, so that every reader of the report,
 * the debug hook and the evaluation's budget alike, reads one record. toString prints only kinds and counts (D25).
 */
data class TaskReport(
    val end: EndReason,
    val detail: String? = null,
    val summary: String? = null,
    val error: ProviderError? = null,
    val ledger: List<String> = emptyList(),
    /** Whether the run did something that can change the phone, also when [ledger] has no line for it (spec 14.5). */
    val acted: Boolean = false,
    val sends: List<String> = emptyList(),
    val recipients: List<String> = emptyList(),
    val steps: Int = 0,
    val workMillis: Long = 0,
    val usage: List<ModelUsage> = emptyList(),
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
    val context: ContextCounts? = null,
    /**
     * How many times spec 11.7's escalation switched the run to the versatile model, also when both roles name one model
     * and the switch only resets the counts (plan 9A, Task 4), which the measurements of the working memory compare.
     */
    val modelSwitch: ModelSwitch? = null,
    /** What the run's working memory did (plan 9A, Task 7), which the measurements of decision 2 read. */
    val memory: MemoryCounts = MemoryCounts(),
    val claim: Claim = Claim.NONE,
    val said: List<String> = emptyList(),
    val answer: String? = null,
    val failure: ErrorTrace? = null,
    /** The completion audit's outcome (plan 9B, Task 11; decision 25), kept apart from the end and the claim. */
    val audit: AuditOutcome = AuditOutcome.NotRun,
    /** The vision parses of the run (plan 9B, Task 10), by their outcomes. */
    val vision: VisionCounts = VisionCounts(),
    /** The run's readings of a list's formatting (spec 11.6), by counts and time. */
    val formatting: FormattingCounts = FormattingCounts(),
) {
    init {
        require((end == EndReason.INTERRUPTED) == (interruption != null)) { "An interruption has a cause, and only it has one." }
        require(usage.map { it.modelId }.distinct().size == usage.size) { "Each model has one usage." }
    }

    /** The run's AI Credits, over every model that answered it. */
    val credits: Double get() = usage.sumOf { it.credits }
    val switches: Int get() = if (modelSwitch == null) 0 else 1
    val inputTokens: Long get() = usage.sumOf { it.inputTokens }
    val outputTokens: Long get() = usage.sumOf { it.outputTokens }
    val cacheRead: Long get() = usage.sumOf { it.cacheRead }
    val cacheWrite: Long get() = usage.sumOf { it.cacheWrite }

    override fun toString(): String =
        "TaskReport(end=$end, error=$error, detail=${detail?.length}, summary=${summary?.length}, ledger=${ledger.size}, acted=$acted, " +
            "sends=${sends.size}, recipients=${recipients.size}, steps=$steps, workMillis=$workMillis, credits=$credits, " +
            "tokens=${inputTokens + outputTokens}, cacheRead=$cacheRead, models=${usage.size}, confirmed=$confirmed, unconfirmed=$unconfirmed, " +
            "beforeTestMode=$beforeTestMode, shareItems=$shareItems, recording=${recording != null}, " +
            "suggestions=${suggestions.size}, checklist=$checklist, interruption=$interruption, path=${path.size}, context=$context, " +
            "switches=$switches, memory=$memory, claim=$claim, audit=${audit.wire}, said=${said.size}, answer=${answer?.length}, failure=${failure?.exceptions?.firstOrNull()})"
}

/**
 * A run's final claim (plan 9B, decision 25), kept apart from its end: [COMPLETE] for a `finish` that the host's check
 * accepted, or that it could not verify ([EndReason.UNVERIFIED]); [IMPOSSIBLE] for `fail`, the model's report that the
 * task cannot be done; [NONE] for every other end, such as a limit or a provider's error.
 */
enum class Claim(val wire: String) {
    COMPLETE("complete"),
    IMPOSSIBLE("impossible"),
    NONE("none"),
}

/**
 * A run's audit outcome as its report and its line name it (plan 9B, decision 25): `not-run` when no claim reached the
 * audit, `accepted`, `rejected:<n>` after n rejections without an accepted claim, or `unavailable`.
 */
sealed interface AuditOutcome {
    val wire: String

    data object NotRun : AuditOutcome {
        override val wire: String get() = "not-run"
    }

    data object Accepted : AuditOutcome {
        override val wire: String get() = "accepted"
    }

    data class Rejected(val times: Int) : AuditOutcome {
        override val wire: String get() = "rejected:$times"
    }

    data object Unavailable : AuditOutcome {
        override val wire: String get() = "unavailable"
    }
}

/**
 * How a run's vision parses went (plan 9B, Task 10): how many were [asked], and of those how many [failed] (a provider's
 * error or a timeout), were [malformed], [disagreed] with OCR, or gave lines that an observation [shown]; [wire] is
 * `asked/failed/malformed/disagreed/shown`, which a run's line names.
 */
data class VisionCounts(val asked: Int = 0, val failed: Int = 0, val malformed: Int = 0, val disagreed: Int = 0, val shown: Int = 0) {
    val wire: String get() = "$asked/$failed/$malformed/$disagreed/$shown"
}

/**
 * How a run's readings of a list's formatting went (spec 11.6): of the [screens] that it read, at how many it [looked],
 * how many eligible [texts] those had, how many of them it [checked] and found [marked], and the [millis] that the
 * captures and readings took in all; [wire] is `screens/looked/texts/checked/marked/millis`, which a run's line names.
 */
data class FormattingCounts(val screens: Int = 0, val looked: Int = 0, val texts: Int = 0, val checked: Int = 0, val marked: Int = 0, val millis: Long = 0) {
    val wire: String get() = "$screens/$looked/$texts/$checked/$marked/$millis"
}
