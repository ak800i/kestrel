package dev.kestrel.agent.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.goal.ResumeCause
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.InvalidKind
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * One event of a task run, for the transcript (spec 22.2.2; plan 8A). The run emits each through `GoalPort.event` as it
 * happens, and the conversation stores it with the next number of its sequence. [run] is the run's random 128-bit id;
 * a request is numbered within its run from 1; a call is named by the provider's call id, which `ReplyBuilder` makes
 * unique within its reply, or for a routine's step by `routine-<step>`. Every text was redacted once: what Kestrel
 * prepared for a request as it entered the run's messages (section 11.2), the safety check's sentences by `RunEvents`,
 * and the model's own fields by [ModelOutput]. Its JSON names its type in the field `type`. toString prints only kinds,
 * ids and counts.
 */
@Serializable
sealed interface TurnEvent {
    val run: String

    /** A run starts: the agent's or a routine's, and why; the profile's provider and its two models by their ids. */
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
    ) : TurnEvent {
        override fun toString(): String = "RunStarted(run=$run, kind=$kind, cause=$cause, routine=${routine?.length})"
    }

    /**
     * Everything that the agent's run's first request held after the system prompt, in its parts as they entered the
     * run's messages (spec 22.2.1). The request's context and its first two messages follow from them alone.
     */
    @Serializable
    @SerialName("run-input")
    data class RunInput(override val run: String, val parts: List<InputPart>) : TurnEvent {
        /** The first request's `ChatRequest.context`: the context's parts in their order, or null when there is none. */
        val context: String?
            get() = parts.filter { it.kind.inContext }.takeIf { it.isNotEmpty() }?.joinToString(CONTEXT_SEPARATOR) { it.text }

        /** The first request's first messages: the task message and the first observation, each a user message of its own. */
        val messages: List<ChatMessage>
            get() = listOf(InputPartKind.TASK, InputPartKind.FIRST_OBSERVATION).map { kind ->
                ChatMessage.User(listOf(Part.Text(parts.single { it.kind == kind }.text)))
            }

        override fun toString(): String = "RunInput(run=$run, parts=${parts.map { it.kind }})"

        companion object {
            /** What stands between two parts of a run's context (`TaskText.context`). */
            const val CONTEXT_SEPARATOR = "\n\n"
        }
    }

    /**
     * Request number [request] of the run goes to [model] in [role], for the run's step [step]. [shrunk] names the steps
     * whose observation, data lines or screenshot it carried as their one-line summary (0 is the run's first observation),
     * and [leftOut] how many earlier steps it left out (a local model's budget), as the request really was (spec 22.2.1).
     */
    @Serializable
    @SerialName("request-sent")
    data class RequestSent(
        override val run: String,
        val request: Int,
        val step: Int,
        val role: ModelRole,
        val model: String,
        val shrunk: List<Int> = emptyList(),
        val leftOut: Int = 0,
    ) : TurnEvent {
        override fun toString(): String = "RequestSent(run=$run, request=$request, step=$step, role=$role, shrunk=${shrunk.size}, leftOut=$leftOut)"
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
        val stop: StopReason,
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

    /** Request [request] got no response: [failure] names a provider error's kind ([RequestFailures]), never its message. */
    @Serializable
    @SerialName("request-failed")
    data class RequestFailed(override val run: String, val request: Int, val failure: String) : TurnEvent {
        override fun toString(): String = "RequestFailed(run=$run, request=$request, failure=$failure)"
    }

    /**
     * The safety check's [decision] on call [call] of [tool], of the response to [request] (null for a routine's step):
     * its [category] (`Category.wire`), Kestrel's sentence ([text]: the question, the hand-over's words or the block's
     * reason) and the owner's [answer] to a confirmation.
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
    ) : TurnEvent {
        override fun toString(): String = "CallDecided(run=$run, call=$call, request=$request, decision=$decision, answer=$answer)"
    }

    /**
     * The result of call [call] of [tool] at the run's step [step], as the request carried it: the result [line] and the
     * observation or data lines below it ([body]), whether a screenshot went, and how long the action took. A call that
     * the run's end closed has no line, and its [status] says how it ended.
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
    ) : TurnEvent {
        override fun toString(): String =
            "ResultSent(run=$run, call=$call, request=$request, step=$step, status=$status, line=${line?.length}, body=${body?.length}, screenshot=$screenshot)"
    }

    /** A message that Kestrel added to the run's history without a call, after step [afterStep] (0: before the first). */
    @Serializable
    @SerialName("message-sent")
    data class MessageSent(override val run: String, val afterStep: Int, val kind: MessageKind, val text: String) : TurnEvent {
        override fun toString(): String = "MessageSent(run=$run, afterStep=$afterStep, kind=$kind, text=${text.length})"
    }

    /**
     * The run ends, with the task's [end], or by handing over to the agent ([handedToAgent]: a routine's run). Its totals
     * are its own: its requests, its steps, its time on Kestrel's clock, and the sums of its responses' credits and usage.
     */
    @Serializable
    @SerialName("run-ended")
    data class RunEnded(
        override val run: String,
        val end: EndReason?,
        val handedToAgent: Boolean,
        val requests: Int,
        val steps: Int,
        val millis: Long,
        val credits: Double,
        val usage: TokenUsage,
    ) : TurnEvent {
        override fun toString(): String = "RunEnded(run=$run, end=$end, handedToAgent=$handedToAgent, requests=$requests, steps=$steps)"
    }
}

/** Whose run it is (spec 22.2.2). */
@Serializable
enum class RunKind(val wire: String) { AGENT("agent"), ROUTINE("routine") }

/** Why a run started (spec 22.2.2): a command, a resume after a limit, an interruption or a restart, or a routine's failure. */
@Serializable
enum class RunCause(val wire: String) {
    COMMAND("command"),
    RESUME_LIMIT("resume-limit"),
    RESUME_INTERRUPTION("resume-interruption"),
    RESUME_RESTART("resume-restart"),
    ROUTINE_FAILED("routine-failed"),
    ;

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

/** One part of a run's input (spec 22.2.1), as it entered the run's messages. toString prints its kind and length. */
@Serializable
data class InputPart(val kind: InputPartKind, val text: String) {
    override fun toString(): String = "InputPart(kind=$kind, text=${text.length})"
}

/**
 * The parts of a run's input, in their order: the context's ([inContext]: the test-mode note, the records block, the
 * memory's facts and its route notes), then the task message and the first observation.
 */
@Serializable
enum class InputPartKind(val inContext: Boolean) {
    TEST_MODE(true),
    RECORDS(true),
    FACTS(true),
    ROUTE_NOTES(true),
    TASK(false),
    FIRST_OBSERVATION(false),
}

/** What a response held of the model's thinking (spec 22.2.1): nothing, a plain summary, or thinking that is not readable. */
@Serializable
enum class ThinkingKind { NONE, SUMMARY, UNREADABLE }

/** A call of the model's reply, with its arguments as [ModelOutput] redacted them. toString prints only lengths and counts. */
@Serializable
data class ModelCall(val id: String, val name: String, val arguments: JsonObject) {
    override fun toString(): String = "ModelCall(idLength=${id.length}, nameLength=${name.length}, arguments=${arguments.size})"
}

/** A call that the adapter could not use: its kind and its raw text, redacted. toString prints only the length. */
@Serializable
data class UnusableCall(val kind: InvalidKind, val text: String) {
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

/** The safety check's decision on a call (spec 12.2 and 22.2.1). */
@Serializable
enum class DecisionKind { RUN, CONFIRM, HAND_OVER, BLOCK }

/** The owner's answer to a confirmation, or the earlier yes that covered it (a share's tap, design D14 of sub-project 5). */
@Serializable
enum class DecisionAnswer {
    YES,
    NO,
    TIMEOUT,
    INTERRUPTED,
    COVERED,
    ;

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
@Serializable
enum class CallStatus {
    DONE,
    FAILED,
    REFUSED,
    NOT_RUN,
    INVALID,
    CANCELLED,
    ;

    companion object {
        /**
         * The status of a call that was open when its task ended with [end]: the call itself ended the task (`finish`,
         * `fail`) and is done, test mode refused it, the owner or a touch cancelled it, or it failed.
         */
        fun atEnd(end: EndReason?): CallStatus = when (end) {
            EndReason.FINISHED, EndReason.FAILED_BY_MODEL, EndReason.UNVERIFIED -> DONE
            EndReason.TEST_MODE -> REFUSED
            EndReason.CANCELLED, EndReason.INTERRUPTED, EndReason.DECLINED, EndReason.PAUSED_TOO_LONG,
            EndReason.STOPPED_AT_LIMIT, EndReason.PAUSED_AT_LIMIT -> CANCELLED
            else -> FAILED
        }
    }
}

/**
 * A message that Kestrel adds to a run's history without a call (spec 11.2): the owner's steering as the model gets it,
 * the screen after a pause, or the re-prompt after a reply without a usable call.
 */
@Serializable
enum class MessageKind { STEERING, RESUMED, REPROMPT }

/**
 * How a request that got no response is named: a provider error by a fixed word for its kind, never by its message, its
 * fields or a class name, which a rename would change; these words are stored, so they never change either.
 */
object RequestFailures {
    /** The run ended while the request waited for its response. */
    const val CANCELLED = "cancelled"

    fun of(error: ProviderError): String = when (error) {
        ProviderError.Unauthorized -> "unauthorized"
        is ProviderError.SignInExpired -> "sign-in-expired"
        is ProviderError.SignInSwitchedOff -> "sign-in-switched-off"
        ProviderError.CredentialUnavailable -> "credential-unavailable"
        is ProviderError.RateLimited -> "rate-limited"
        is ProviderError.ServerError -> "server-error"
        ProviderError.Timeout -> "timeout"
        ProviderError.Unreachable -> "unreachable"
        ProviderError.NotAllowed -> "not-allowed"
        ProviderError.LocalNetworkNotAllowed -> "local-network-not-allowed"
        is ProviderError.QuotaOrPolicy -> "quota-or-policy"
        is ProviderError.BadRequest -> "bad-request"
        ProviderError.BadCredential -> "bad-credential"
        ProviderError.Malformed -> "malformed"
    }
}
