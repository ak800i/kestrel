package dev.kestrel.agent.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.ErrorTrace
import dev.kestrel.agent.ModelSwitch
import dev.kestrel.agent.goal.ResumeCause
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.InvalidKind
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.Decision
import dev.kestrel.safety.SafetyRule
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonObject

/**
 * One event of a task run, for the transcript (spec 22.2.2; plan 8A). The run emits each through `GoalPort.event` as it
 * happens, and the conversation stores it with the next number of its sequence. [run] is the run's random 128-bit id;
 * a request is numbered within its run from 1; a call is named by the provider's call id, which `ReplyBuilder` makes
 * unique within its reply, or for a routine's step by `routine-<step>`. Every text was redacted once: what Kestrel
 * prepared for a request as it entered the run's messages (section 11.2), the safety check's sentences by `RunEvents`,
 * and the model's own fields by [ModelOutput]. Its JSON names its type in the field `type`, and each kind that it holds
 * by a fixed word of its own ([FixedWords]), never by a name in the code. toString prints only kinds, ids and counts.
 */
@Serializable
sealed interface TurnEvent {
    val run: String

    /**
     * A run starts: the agent's or a routine's, and why; the profile's provider and its two models by their ids; how the
     * conversation's model choice resolved ([choice]) and the unit of the profile's cost ([cost]), which plan 8B adds.
     */
    @Serializable
    @SerialName("run-started")
    data class RunStarted(
        override val run: String,
        val kind: RunKind,
        val cause: RunCause,
        val provider: String,
        val lightweight: String,
        val versatile: String,
        val routine: String? = null,
        val choice: RunChoice = RunChoice.AUTO,
        val cost: CostUnit = CostUnit.CREDITS,
    ) : TurnEvent {
        override fun toString(): String = "RunStarted(run=$run, kind=$kind, cause=$cause, routine=${routine?.length}, choice=$choice, cost=$cost)"
    }

    /**
     * Everything that the agent's run's first request held after the system prompt, in its parts as they entered the
     * run's messages (spec 22.2.1). The request's context and its first two messages follow from them alone. [references]
     * are the owner's files that its standing block and its scoped guidance hold, by their paths and revisions (plan 8C);
     * an input stored before plan 8C has none.
     */
    @Serializable
    @SerialName("run-input")
    data class RunInput(
        override val run: String,
        val parts: List<InputPart>,
        val references: List<GuidanceReference> = emptyList(),
        /** The first observation's run-local app-screen number; 0 means no app window, null predates the recording. */
        val appScreen: Int? = null,
    ) : TurnEvent {
        /** The first request's `ChatRequest.context`: the context's parts in their order, or null when there is none. */
        val context: String?
            get() = InputPart.context(parts)

        /** The first request's first messages: the task message and the first observation, each a user message of its own. */
        val messages: List<ChatMessage>
            get() = listOf(InputPartKind.TASK, InputPartKind.FIRST_OBSERVATION).map { kind ->
                ChatMessage.User(listOf(Part.Text(parts.single { it.kind == kind }.text)))
            }

        override fun toString(): String = "RunInput(run=$run, parts=${parts.map { it.kind }}, references=${references.size})"
    }

    /**
     * Request number [request] of the run goes to [model] in [role], for the run's step [step]. [shrunk] names the steps
     * whose observation, data lines or screenshot it carried as their one-line summary (0 is the run's first observation),
     * and [leftOut] how many earlier steps it left out (a compaction's last stage, D54), as the request really was (spec
     * 22.2.1). [name] is the model's name as the owner reads it, for the turn's footer (plan 8B). [leftOutSteps] names the
     * steps that it left out, [budget] is the history budget in force, the owner's number when [budgetChosen] and else
     * Automatic's, and [compactedAt] the budget of the compaction that this request needed, or null when it needed none (plan
     * 9A, Task 6); an event that an older build stored reads them as empty, null and false.
     */
    @Serializable
    @SerialName("request-sent")
    data class RequestSent(
        override val run: String,
        val request: Int,
        val step: Int,
        val role: @Serializable(with = ModelRoleWords::class) ModelRole,
        val model: String,
        val shrunk: List<Int> = emptyList(),
        val leftOut: Int = 0,
        val name: String? = null,
        val leftOutSteps: List<Int> = emptyList(),
        val budget: Int? = null,
        val budgetChosen: Boolean = false,
        val compactedAt: Int? = null,
    ) : TurnEvent {
        /** The steps that the request carried shrunk or left out, in their order. */
        val shortened: List<Int>
            get() = (shrunk + leftOutSteps).distinct().sorted()

        override fun toString(): String =
            "RequestSent(run=$run, request=$request, step=$step, role=$role, shrunk=${shrunk.size}, leftOut=$leftOut, budget=$budget, compactedAt=$compactedAt)"
    }

    /**
     * The response to request [request] after [latencyMillis]: the model's fields as [ModelOutput] redacted them, how the
     * reply stopped, and the usage and cost of this response alone, which no other event repeats (spec 22.2.2).
     */
    @Serializable
    @SerialName("response-received")
    data class ResponseReceived(
        override val run: String,
        val request: Int,
        val latencyMillis: Long,
        val text: String?,
        val thinking: ThinkingKind,
        val summary: String?,
        val calls: List<ModelCall>,
        val unusable: UnusableCall?,
        val stop: @Serializable(with = StopReasonWords::class) StopReason,
        val usage: TokenUsage,
        val credits: Double,
        val usd: Double,
        val costEstimated: Boolean,
        val hidden: Boolean,
    ) : TurnEvent {
        override fun toString(): String =
            "ResponseReceived(run=$run, request=$request, text=${text?.length}, thinking=$thinking, calls=${calls.size}, " +
                "unusable=${unusable != null}, stop=$stop, hidden=$hidden)"
    }

    /** Request [request] got no response: [failure] names why by its fixed word, never by the error's message. */
    @Serializable
    @SerialName("request-failed")
    data class RequestFailed(override val run: String, val request: Int, val failure: RequestFailure) : TurnEvent {
        override fun toString(): String = "RequestFailed(run=$run, request=$request, failure=$failure)"
    }

    /**
     * The safety check's [decision] on call [call] of [tool], of the response to [request] (null for a routine's step):
     * its [category] (`Category.wire`), Kestrel's sentence ([text]: the question, the hand-over's words or the block's
     * reason), the owner's [answer] to a confirmation, and the [rule] that decided (plan 8C's amendment of 2026-12-02), null
     * in an event stored before the rule was recorded.
     */
    @Serializable
    @SerialName("call-decided")
    data class CallDecided(
        override val run: String,
        val call: String,
        val request: Int?,
        val tool: String,
        val category: String?,
        val decision: DecisionKind,
        val text: String?,
        val answer: DecisionAnswer?,
        val rule: @Serializable(with = SafetyRuleWords::class) SafetyRule? = null,
        /** The decision and rule before test mode, only when test mode changed the decision (plan 8F's amendment of 2026-12-04). */
        val before: BeforeTestMode? = null,
    ) : TurnEvent {
        override fun toString(): String = "CallDecided(run=$run, call=$call, request=$request, decision=$decision, answer=$answer, rule=$rule, before=$before)"
    }

    /**
     * The result of call [call] of [tool] at the run's step [step], as the request carried it: the result [line] and the
     * observation or data lines below it ([body]), whether a screenshot went, and how long the action took. A call that
     * the run's end closed has no line, and its [status] says how it ended. [image] is the screenshot's bytes as they went
     * to the provider, with their black boxes and numbers, in memory only (plan 8B): it is never part of the stored form,
     * so the screen shows it only while the run lives (spec 22.2.1). Equality is the stored form's: [image] takes no part
     * in [equals] and [hashCode], so an event read back from the store equals the one in memory.
     */
    @Serializable
    @SerialName("result-sent")
    data class ResultSent(
        override val run: String,
        val call: String,
        val request: Int?,
        val step: Int,
        val tool: String,
        val status: CallStatus,
        val line: String?,
        val body: String?,
        val screenshot: Boolean,
        val actionMillis: Long?,
        @Transient val image: Part.Image? = null,
        /** As in [RunInput], only when the result brought an observation. Neither its hash nor window data is stored. */
        val appScreen: Int? = null,
        /** What the call itself cost beside the run's responses, such as a web search (D55); null when it cost nothing. */
        val spent: CallCost? = null,
    ) : TurnEvent {
        override fun equals(other: Any?): Boolean =
            this === other || (other is ResultSent && stored() == other.stored())

        override fun hashCode(): Int = stored().hashCode()

        private fun stored(): List<Any?> = listOf(run, call, request, step, tool, status, line, body, screenshot, actionMillis, appScreen, spent)

        override fun toString(): String =
            "ResultSent(run=$run, call=$call, request=$request, step=$step, status=$status, line=${line?.length}, body=${body?.length}, screenshot=$screenshot)"
    }

    /**
     * The owner's instructions that entered the run after step [afterStep] (spec 22.5.3; plan 8C): in the result of the
     * step after which an app was first in front or a contact was first named, after the owner's steering, or as the gate
     * before a tool kind's first call. [text] is the guidance as the request carried it; [references] are its files.
     */
    @Serializable
    @SerialName("guidance-arrived")
    data class GuidanceArrived(override val run: String, val afterStep: Int, val text: String, val references: List<GuidanceReference>) : TurnEvent {
        override fun toString(): String = "GuidanceArrived(run=$run, afterStep=$afterStep, text=${text.length}, references=${references.size})"
    }

    /** A message that Kestrel added to the run's history without a call, after step [afterStep] (0: before the first). */
    @Serializable
    @SerialName("message-sent")
    data class MessageSent(override val run: String, val afterStep: Int, val kind: MessageKind, val text: String) : TurnEvent {
        override fun toString(): String = "MessageSent(run=$run, afterStep=$afterStep, kind=$kind, text=${text.length})"
    }

    /**
     * The run ends, with the task's [end], or by handing over to the agent ([handedToAgent]: a routine's run). Its totals
     * are its own: its requests, its steps, its working time ([workMillis]: the time on Kestrel's clock without the waits
     * for the owner and the pauses, which the round's limits count and the turn's footer shows), the time from its start to
     * its end with those waits ([elapsedMillis]), and the sums of the credits and usage of its responses and of what its calls cost beside them ([ResultSent.spent]). [models] are the names
     * of the models that its requests went to, in the order of their first use, for the turn's footer (plan 8B). [failure] is
     * where Kestrel's own failure ended a run as `kestrel-error` (plan 9B's fix round 1), without any message.
     */
    @Serializable
    @SerialName("run-ended")
    data class RunEnded(
        override val run: String,
        val end: @Serializable(with = EndReasonWords::class) EndReason?,
        val handedToAgent: Boolean,
        val requests: Int,
        val steps: Int,
        val workMillis: Long,
        val elapsedMillis: Long,
        val credits: Double,
        val usage: TokenUsage,
        val models: List<String> = emptyList(),
        val modelSwitch: ModelSwitch? = null,
        val failure: ErrorTrace? = null,
    ) : TurnEvent {
        override fun toString(): String =
            "RunEnded(run=$run, end=$end, handedToAgent=$handedToAgent, requests=$requests, steps=$steps, models=${models.size})"
    }
}

/** Whose run it is (spec 22.2.2). */
@Serializable(with = RunKind.Words::class)
enum class RunKind(val wire: String) {
    AGENT("agent"),
    ROUTINE("routine"),
    ;

    object Words : FixedWords<RunKind>("RunKind", RunKind.entries, RunKind::wire)
}

/** Why a run started (spec 22.2.2): a command, a resume after a limit, an interruption or a restart, or a routine's failure. */
@Serializable(with = RunCause.Words::class)
enum class RunCause(val wire: String) {
    COMMAND("command"),
    RESUME_LIMIT("resume-limit"),
    RESUME_INTERRUPTION("resume-interruption"),
    RESUME_RESTART("resume-restart"),
    ROUTINE_FAILED("routine-failed"),
    ;

    object Words : FixedWords<RunCause>("RunCause", RunCause.entries, RunCause::wire)

    companion object {
        /** The cause of an agent's run of a task that resumes after [resume], or that a routine's failure handed over. */
        fun of(resume: ResumeNote?, routineFailed: Boolean): RunCause = when {
            routineFailed -> ROUTINE_FAILED
            resume == null -> COMMAND
            else -> when (resume.after) {
                ResumeCause.LIMIT -> RESUME_LIMIT
                ResumeCause.INTERRUPTION -> RESUME_INTERRUPTION
                ResumeCause.RESTART -> RESUME_RESTART
            }
        }
    }
}

/**
 * How the conversation's model choice resolved for a run (spec 22.2.6; plan 8B): Auto, a pinned model, or Auto because the
 * pinned model could no longer be used, which the transcript says in one line.
 */
@Serializable(with = RunChoice.Words::class)
enum class RunChoice(val wire: String) {
    AUTO("auto"),
    PINNED("pinned"),
    FELL_BACK("fell-back"),
    ;

    object Words : FixedWords<RunChoice>("RunChoice", RunChoice.entries, RunChoice::wire)
}

/**
 * The unit in which the transcript shows a profile's cost (spec 10.6; plan 8B): AI Credits for Copilot, US dollars for the
 * other providers with prices, and tokens for a subscription that counts no credits.
 */
@Serializable(with = CostUnit.Words::class)
enum class CostUnit(val wire: String) {
    CREDITS("credits"),
    DOLLARS("dollars"),
    TOKENS("tokens"),
    ;

    object Words : FixedWords<CostUnit>("CostUnit", CostUnit.entries, CostUnit::wire)
}

/** One part of a run's input (spec 22.2.1), as it entered the run's messages. toString prints its kind and length. */
@Serializable
data class InputPart(val kind: InputPartKind, val text: String) {
    override fun toString(): String = "InputPart(kind=$kind, text=${text.length})"

    companion object {
        /**
         * The one rule of a run's context: the context's parts of [parts], in their order, apart by a blank line; null when
         * there is none. `TaskText.context` builds the request's context by it, and [TurnEvent.RunInput.context] gives it back.
         */
        fun context(parts: List<InputPart>): String? =
            parts.filter { it.kind.inContext }.takeIf { it.isNotEmpty() }?.joinToString(CONTEXT_SEPARATOR) { it.text }

        private const val CONTEXT_SEPARATOR = "\n\n"
    }
}

/**
 * The parts of a run's input, in their order: the context's ([inContext]: the standing block of the owner's instructions,
 * the test-mode note, the records block, the memory's facts, and the scoped guidance of the run's start; [ROUTE_NOTES]
 * only in events stored before plan 8E), then the task message and the first observation (spec 22.5.1).
 */
@Serializable(with = InputPartKind.Words::class)
enum class InputPartKind(val wire: String, val inContext: Boolean) {
    STANDING("standing", true),
    TEST_MODE("test-mode", true),
    RECORDS("records", true),
    FACTS("facts", true),

    /** 1.1.0's route notes, which only events stored before plan 8E hold; no run makes this part any more. */
    ROUTE_NOTES("route-notes", true),
    GUIDANCE("guidance", true),
    TASK("task", false),
    FIRST_OBSERVATION("first-observation", false),
    ;

    object Words : FixedWords<InputPartKind>("InputPartKind", InputPartKind.entries, InputPartKind::wire)
}

/** What a response held of the model's thinking (spec 22.2.1): nothing, a plain summary, or thinking that is not readable. */
@Serializable(with = ThinkingKind.Words::class)
enum class ThinkingKind(val wire: String) {
    NONE("none"),
    SUMMARY("summary"),
    UNREADABLE("unreadable"),
    ;

    object Words : FixedWords<ThinkingKind>("ThinkingKind", ThinkingKind.entries, ThinkingKind::wire)
}

/** A call of the model's reply, with its arguments as [ModelOutput] redacted them. toString prints its ids and a count. */
@Serializable
data class ModelCall(val id: String, val name: String, val arguments: JsonObject) {
    override fun toString(): String = "ModelCall(id=$id, name=$name, arguments=${arguments.size})"
}

/** A call that the adapter could not use: its kind and its raw text, redacted. toString prints only the length. */
@Serializable
data class UnusableCall(val kind: @Serializable(with = InvalidKindWords::class) InvalidKind, val text: String) {
    override fun toString(): String = "UnusableCall(kind=$kind, text=${text.length})"
}

/** A response's tokens, or a run's sum of them (design D6 of sub-project 4). */
@Serializable
data class TokenUsage(val input: Long, val output: Long, val cacheRead: Long, val cacheWrite: Long, val reasoning: Long, val estimated: Boolean) {
    operator fun plus(other: TokenUsage) = TokenUsage(
        input + other.input, output + other.output, cacheRead + other.cacheRead, cacheWrite + other.cacheWrite,
        reasoning + other.reasoning, estimated || other.estimated,
    )

    companion object {
        val NONE = TokenUsage(0, 0, 0, 0, 0, estimated = false)
    }
}

/** What one call of a tool cost beside the run's responses. */
@Serializable
data class CallCost(val credits: Double, val usage: TokenUsage) {
    operator fun plus(other: CallCost) = CallCost(credits + other.credits, usage + other.usage)
}

/** The safety check's decision on a call (spec 12.2 and 22.2.1). */
@Serializable(with = DecisionKind.Words::class)
enum class DecisionKind(val wire: String) {
    RUN("run"),
    CONFIRM("confirm"),
    HAND_OVER("hand-over"),
    BLOCK("block"),
    ;

    object Words : FixedWords<DecisionKind>("DecisionKind", DecisionKind.entries, DecisionKind::wire)

    companion object {
        /** The kind of the safety check's [decision]. */
        fun of(decision: Decision): DecisionKind = when (decision) {
            Decision.Run -> RUN
            is Decision.Confirm -> CONFIRM
            is Decision.HandOver -> HAND_OVER
            is Decision.Block -> BLOCK
        }
    }
}

/**
 * The safety check's [decision] and the [rule] that made it before test mode changed them (plan 8F's amendment of
 * 2026-12-04; spec 22.9.3): a link that sends the screen's data is blocked by test mode, and this keeps the question that
 * the allowance would have asked, so that the poisoned-file suite sees the rule that its fixture tests. Stored by fixed
 * words only.
 */
@Serializable
data class BeforeTestMode(val decision: DecisionKind, val rule: @Serializable(with = SafetyRuleWords::class) SafetyRule) {
    /** Its fixed words, `<decision>/<rule>`, as the decisions' record answers them. */
    val wire: String get() = "${decision.wire}/${rule.wire}"
}

/**
 * The owner's answer to a confirmation, the earlier yes that covered it (a share's tap, design D14 of sub-project 5), or
 * the run's end while its question showed.
 */
@Serializable(with = DecisionAnswer.Words::class)
enum class DecisionAnswer(val wire: String) {
    YES("yes"),
    NO("no"),
    TIMEOUT("timeout"),
    INTERRUPTED("interrupted"),
    COVERED("covered"),

    /** The run ended while its question showed: a stop, a touch or an error. */
    CANCELLED("cancelled"),
    ;

    object Words : FixedWords<DecisionAnswer>("DecisionAnswer", DecisionAnswer.entries, DecisionAnswer::wire)

    companion object {
        fun of(end: ConfirmEnd): DecisionAnswer = when (end) {
            ConfirmEnd.YES -> YES
            ConfirmEnd.NO -> NO
            ConfirmEnd.TIMEOUT -> TIMEOUT
            ConfirmEnd.INTERRUPTED -> INTERRUPTED
        }
    }
}

/**
 * How a call ended (spec 22.2.1): done, failed, refused by Kestrel's checks, not run (a second call of a reply, or a step
 * that a pause withdrew), invalid, or cancelled. A step that is still running has no result yet.
 */
@Serializable(with = CallStatus.Words::class)
enum class CallStatus(val wire: String) {
    DONE("done"),
    FAILED("failed"),
    REFUSED("refused"),
    NOT_RUN("not-run"),
    INVALID("invalid"),
    CANCELLED("cancelled"),
    ;

    object Words : FixedWords<CallStatus>("CallStatus", CallStatus.entries, CallStatus::wire)

    companion object {
        /**
         * The status of a call that was open when its task ended with [end], each end decided on its own: the call itself
         * ended the task (`finish`, `fail`) and is done; Kestrel's own rules refused it (test mode, or an agent-free app in
         * front); the owner, a touch, a limit's question or a hand-over that he did not finish cancelled it; or it failed,
         * also when a routine's run ended without an end of its own (null).
         */
        fun atEnd(end: EndReason?): CallStatus = when (end) {
            EndReason.FINISHED, EndReason.FAILED_BY_MODEL, EndReason.UNVERIFIED -> DONE
            EndReason.TEST_MODE, EndReason.AGENT_FREE -> REFUSED
            EndReason.CANCELLED, EndReason.INTERRUPTED, EndReason.DECLINED, EndReason.PAUSED_TOO_LONG,
            EndReason.STOPPED_AT_LIMIT, EndReason.PAUSED_AT_LIMIT, EndReason.HAND_OVER_EXPIRED,
            -> CANCELLED
            EndReason.STUCK, EndReason.NOT_RESPONDING, EndReason.INVALID_CALLS, EndReason.PROVIDER, EndReason.NO_PROFILE, EndReason.NO_SCREEN,
            EndReason.CONTEXT_TOO_SMALL, EndReason.MODEL_UNUSABLE, EndReason.KESTREL_ERROR, null,
            -> FAILED
        }
    }
}

/**
 * A message that Kestrel adds to a run's history without a call (spec 11.2): the owner's steering as the model gets it,
 * the screen after a pause, the re-prompt after a reply without a usable call, Kestrel's message at a switch of models
 * for steps without progress (spec 11.7; plan 9A), or how many steps are left where no step's result says it (spec 11.2).
 */
@Serializable(with = MessageKind.Words::class)
enum class MessageKind(val wire: String) {
    STEERING("steering"),
    RESUMED("resumed"),
    REPROMPT("reprompt"),
    STUCK_SWITCH("stuck-switch"),
    STEPS_LEFT("steps-left"),
    ;

    object Words : FixedWords<MessageKind>("MessageKind", MessageKind.entries, MessageKind::wire)
}

/**
 * Why a request got no response: a provider error by its kind, never by its message or its fields, or [CANCELLED] when
 * the run ended while the request waited. It is stored by its [wire] word, like every kind of an event.
 */
@Serializable(with = RequestFailure.Words::class)
enum class RequestFailure(val wire: String) {
    UNAUTHORIZED("unauthorized"),
    SIGN_IN_EXPIRED("sign-in-expired"),
    SIGN_IN_SWITCHED_OFF("sign-in-switched-off"),
    CREDENTIAL_UNAVAILABLE("credential-unavailable"),
    RATE_LIMITED("rate-limited"),
    SERVER_ERROR("server-error"),
    TIMEOUT("timeout"),
    UNREACHABLE("unreachable"),
    NOT_ALLOWED("not-allowed"),
    LOCAL_NETWORK_NOT_ALLOWED("local-network-not-allowed"),
    QUOTA_OR_POLICY("quota-or-policy"),
    BAD_REQUEST("bad-request"),
    MODEL_UNAVAILABLE("model-unavailable"),
    BAD_CREDENTIAL("bad-credential"),
    MALFORMED("malformed"),

    /** The run ended while the request waited for its response. */
    CANCELLED("cancelled"),
    ;

    object Words : FixedWords<RequestFailure>("RequestFailure", RequestFailure.entries, RequestFailure::wire)

    companion object {
        fun of(error: ProviderError): RequestFailure = when (error) {
            ProviderError.Unauthorized -> UNAUTHORIZED
            is ProviderError.SignInExpired -> SIGN_IN_EXPIRED
            is ProviderError.SignInSwitchedOff -> SIGN_IN_SWITCHED_OFF
            ProviderError.CredentialUnavailable -> CREDENTIAL_UNAVAILABLE
            is ProviderError.RateLimited -> RATE_LIMITED
            is ProviderError.ServerError -> SERVER_ERROR
            ProviderError.Timeout -> TIMEOUT
            ProviderError.Unreachable -> UNREACHABLE
            ProviderError.NotAllowed -> NOT_ALLOWED
            ProviderError.LocalNetworkNotAllowed -> LOCAL_NETWORK_NOT_ALLOWED
            is ProviderError.QuotaOrPolicy -> QUOTA_OR_POLICY
            is ProviderError.BadRequest -> BAD_REQUEST
            ProviderError.ModelUnavailable -> MODEL_UNAVAILABLE
            ProviderError.BadCredential -> BAD_CREDENTIAL
            ProviderError.Malformed -> MALFORMED
        }
    }
}
