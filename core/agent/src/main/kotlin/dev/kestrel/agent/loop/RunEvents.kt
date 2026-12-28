package dev.kestrel.agent.loop

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.ErrorTrace
import dev.kestrel.agent.ModelSwitch
import dev.kestrel.agent.ModelUsage
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.goal.GoalPort
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.observe.Observation
import dev.kestrel.agent.port.AgentClock
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.RoleModel
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.agent.transcript.BeforeTestMode
import dev.kestrel.agent.transcript.CallCost
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.DecisionAnswer
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.InputPart
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.ModelOutput
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.Category
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.SafetyRule
import kotlinx.coroutines.CancellationException
import java.security.SecureRandom

/**
 * The run's events for the transcript (spec 22.2.2; plan 8A), which it gives [goal] as they happen. A run starts when
 * Kestrel commits to it ([started]): a routine's run when its routine matched, the agent's run when its first request is
 * built, whose [input] follows at once; a task that ends before either shows no run. The class keeps the open run with its
 * totals, its open request and its open call with the question that the safety check asks about it, so that the run's
 * end closes them: a question that still showed was answered as cancelled, a call that got no result ended as its task
 * did ([CallStatus.atEnd]), the other calls of its reply were not run, and a request that got no response failed as
 * cancelled. A run's working time is [work]'s, the task's time without the waits for the owner, as the round's limits
 * count it. Every text that it is given was redacted once already, as it entered the run's messages or by
 * [ModelOutput], except the safety check's sentences, which it redacts here with [redactor], once, as the activity log
 * does. A failure of the goal's store is logged by its class through [log] and never ends the task, as `RunTrace`'s are;
 * a cancellation goes on.
 */
internal class RunEvents(
    private val goal: GoalPort,
    private val clock: AgentClock,
    private val work: () -> Long,
    private val redactor: Redactor,
    private val newRun: () -> String = ::randomRunId,
    private val log: suspend (TaskLog.Kind, String) -> Unit,
) {
    // The open run and its totals; [startedAt] on Kestrel's clock and [workAt] on [work]'s; [models] the names of the
    // models that its requests went to, in the order of their first use (plan 8B).
    private class Open(val id: String, val startedAt: Long, val workAt: Long) {
        var requests = 0
        var steps = 0
        var credits = 0.0
        var usage = TokenUsage.NONE
        val models = mutableListOf<String>()
        private val appScreens = mutableMapOf<String, Int>()

        /** Replay needs equality within this run, not a persistent hash of what was on screen. */
        fun appScreen(observation: Observation): Int = observation.fingerprint?.let { appScreens.getOrPut(it) { appScreens.size + 1 } } ?: 0
    }

    // The call whose result has not been sent: its id, its tool, its response's request (null for a routine's step), its
    // step, the other calls of its reply, which no step runs, and the confirmation's question while it shows.
    private class Call(val id: String, val tool: String, val request: Int?, val step: Int, val others: List<ResultText>) {
        var asking: Question? = null
        var spent: CallCost? = null
    }

    // A confirmation's question on the open call, with the safety check's category.
    private class Question(val category: Category?, val text: String, val rule: SafetyRule)

    private var run: Open? = null

    // The request that waits for its response, when it was sent, and the request of the newest response.
    private var request: Int? = null
    private var requestAt = 0L
    private var answered: Int? = null
    private var call: Call? = null

    /**
     * A run of [kind] starts, for [cause], with [model]'s profile, its resolved choice and its cost's unit; a routine's run
     * names its [routine].
     */
    suspend fun started(kind: RunKind, cause: RunCause, model: ModelInfo, routine: String? = null) {
        val open = Open(newRun(), clock.elapsedMillis(), work())
        run = open
        answered = null
        emit(TurnEvent.RunStarted(open.id, kind, cause, model.providerName, model.lightweight.id, model.versatile.id, routine, model.choice, model.cost))
    }

    /** The agent's run's first request after the system prompt, in its [parts], with the owner's files that it holds. */
    suspend fun input(parts: List<InputPart>, references: List<GuidanceReference>, first: Observation) =
        within { emit(TurnEvent.RunInput(it.id, parts, references, it.appScreen(first))) }

    /** The owner's instructions that entered after step [afterStep], as the request carried them (spec 22.5.3; plan 8C). */
    suspend fun guidanceArrived(afterStep: Int, text: String, references: List<GuidanceReference>) =
        within { emit(TurnEvent.GuidanceArrived(it.id, afterStep, text, references)) }

    /**
     * The run's next request goes to [model] in [role], for step [step]; [shrunk] and [leftOut] say what of the history it
     * carried shrunk or left out ([Conversation.shrunkSteps], [Conversation.leftOutSteps]), within [budget], after the
     * compaction at [compactedAt] when it needed one ([Conversation.compactedAt]).
     */
    suspend fun requestSent(step: Int, role: ModelRole, model: RoleModel, shrunk: List<Int>, leftOut: List<Int>, budget: HistoryBudget, compactedAt: Int?) =
        within { open ->
            open.requests++
            request = open.requests
            requestAt = clock.elapsedMillis()
            if (model.name !in open.models) open.models += model.name
            emit(
                TurnEvent.RequestSent(
                    open.id, open.requests, step, role, model.id, shrunk, leftOut.size, model.name, leftOut, budget.tokens, budget.chosen, compactedAt,
                ),
            )
        }

    /** The request that waits got no response: [failure] names why, by its fixed word ([RequestFailure]). */
    suspend fun requestFailed(failure: RequestFailure) = within { open ->
        val number = request ?: return@within
        request = null
        emit(TurnEvent.RequestFailed(open.id, number, failure))
    }

    /** The response to the request that waits, with the model's fields as [output] redacted them, and its usage, once. */
    suspend fun responseReceived(priced: PricedResponse, output: ModelOutput) = within { open ->
        val number = request ?: return@within
        request = null
        answered = number
        val counted = priced.response.usage
        val usage = TokenUsage(counted.input, counted.output, counted.cacheRead, counted.cacheWrite, counted.reasoning, counted.estimated)
        open.credits += priced.cost.credits
        open.usage += usage
        emit(
            TurnEvent.ResponseReceived(
                open.id, number, clock.elapsedMillis() - requestAt, output.text, output.thinking, output.summary, output.calls,
                output.unusable, priced.response.stop, usage, priced.cost.credits, priced.cost.usd, priced.cost.estimated, output.hidden,
            ),
        )
    }

    /**
     * The run paid [answered] beside its responses, such as for a web search: it joins the run's totals, and the result of
     * the call that caused it, so that the totals of a run that the end of Kestrel's process cut know it too.
     */
    fun spent(answered: ModelUsage) {
        val cost = CallCost(answered.credits, TokenUsage(answered.inputTokens, answered.outputTokens, answered.cacheRead, answered.cacheWrite, 0, estimated = false))
        run?.let {
            it.credits += cost.credits
            it.usage += cost.usage
        }
        call?.let { it.spent = it.spent?.plus(cost) ?: cost }
    }

    /**
     * Call [id] of [tool] starts at step [step]: the newest response's call when [ofResponse], else a routine's step.
     * [others] are the other calls of its reply, which no step runs (section 11.2).
     */
    fun calling(id: String, tool: String, step: Int, ofResponse: Boolean, others: List<ResultText> = emptyList()) {
        call = Call(id, tool, if (ofResponse) answered else null, step, others)
    }

    /**
     * The safety check asks the owner [question] about the call that runs, of [category], by [rule]; [decided] gives his
     * answer.
     */
    fun asking(category: Category?, question: String, rule: SafetyRule) {
        call?.asking = Question(category, question, rule)
    }

    /**
     * The safety check's [decision] on the call that runs, by [rule] (plan 8C), with Kestrel's sentence [text] and the
     * owner's [answer], and the decision and rule [before] test mode when test mode changed them (plan 8F).
     */
    suspend fun decided(category: Category?, decision: DecisionKind, text: String?, answer: DecisionAnswer?, rule: SafetyRule, before: BeforeTestMode? = null) = within { open ->
        val current = call ?: return@within
        current.asking = null
        emit(decision(open, current, category, decision, text, answer, rule, before))
    }

    /**
     * The result of the call that ran, as the request carries it: its [line], the [observation] or [data] below it, and
     * the [screenshot] that went with it, whose bytes the event carries in memory only (plan 8B); the other calls of its
     * reply follow it, not run.
     */
    suspend fun resultSent(status: CallStatus, line: String, data: String?, screenshot: Part.Image?, actionMillis: Long, observation: Observation? = null) = within { open ->
        val current = call ?: return@within
        call = null
        open.steps++
        emit(
            TurnEvent.ResultSent(
                open.id, current.id, current.request, current.step, current.tool, status, line, observation?.text ?: data, screenshot != null,
                actionMillis, image = screenshot, appScreen = observation?.let(open::appScreen), spent = current.spent,
            ),
        )
        for (other in current.others) emit(other(open, other, current.request, current.step))
    }

    /** A result of the newest response that no step ran: a call of a reply that Kestrel could not use. */
    suspend fun otherResult(result: ResultText, step: Int) = within { open -> emit(other(open, result, answered, step)) }

    /** A message of Kestrel's own after step [afterStep], as the model gets it. */
    suspend fun messageSent(kind: MessageKind, afterStep: Int, text: String) = within { emit(TurnEvent.MessageSent(it.id, afterStep, kind, text)) }

    /** The routine's run hands over to the agent's run, which starts next. */
    suspend fun handedToAgent() = close(end = null)

    /** The task ended with [report]: the open run ends, and its open call and its open request with it. */
    suspend fun ended(report: TaskReport) = close(report.end, report.modelSwitch, report.failure)

    // The run's closing events are queued without waiting for the store (GoalPort.lastEvents), so that "stop" or a touch
    // ends the goal as fast as before; nothing of the run acts after them. Their order: the open question's answer, the
    // open call's result and its reply's other calls, the open request's failure, and the run's end.
    private suspend fun close(end: EndReason?, modelSwitch: ModelSwitch? = null, failure: ErrorTrace? = null) {
        val open = run ?: return
        val closing = buildList {
            call?.let { current ->
                call = null
                current.asking?.let { add(decision(open, current, it.category, DecisionKind.CONFIRM, it.text, DecisionAnswer.CANCELLED, it.rule, before = null)) }
                open.steps++
                add(TurnEvent.ResultSent(open.id, current.id, current.request, current.step, current.tool, CallStatus.atEnd(end), null, null, screenshot = false, actionMillis = null, spent = current.spent))
                for (other in current.others) add(other(open, other, current.request, current.step))
            }
            request?.let { number ->
                request = null
                add(TurnEvent.RequestFailed(open.id, number, RequestFailure.CANCELLED))
            }
            add(
                TurnEvent.RunEnded(
                    open.id, end, handedToAgent = end == null, open.requests, open.steps,
                    workMillis = work() - open.workAt, elapsedMillis = clock.elapsedMillis() - open.startedAt, open.credits, open.usage,
                    models = open.models.toList(),
                    modelSwitch = modelSwitch,
                    failure = failure,
                ),
            )
        }
        run = null
        try {
            goal.lastEvents(closing)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TaskLog.Kind.ERROR, "goal: ${e.javaClass.name}")
        }
    }

    // The safety check's decision on [current], with its sentence redacted once.
    private fun decision(
        open: Open,
        current: Call,
        category: Category?,
        decision: DecisionKind,
        text: String?,
        answer: DecisionAnswer?,
        rule: SafetyRule,
        before: BeforeTestMode?,
    ) = TurnEvent.CallDecided(open.id, current.id, current.request, current.tool, category?.wire, decision, text?.let(redactor::redact), answer, rule, before)

    // A call of response [request] that no step ran: not run, or invalid when Kestrel could not use its reply.
    private fun other(open: Open, result: ResultText, request: Int?, step: Int): TurnEvent.ResultSent {
        val status = if (result.text.text == ToolCalls.NOT_RUN) CallStatus.NOT_RUN else CallStatus.INVALID
        return TurnEvent.ResultSent(open.id, result.callId, request, step, result.name, status, result.text.text, null, screenshot = false, actionMillis = null)
    }

    // Only an open run has events; before a run starts, and between a routine's run and the agent's, nothing is emitted.
    private suspend fun within(block: suspend (Open) -> Unit) {
        run?.let { block(it) }
    }

    private suspend fun emit(event: TurnEvent) {
        try {
            goal.event(event)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TaskLog.Kind.ERROR, "goal: ${e.javaClass.name}")
        }
    }

    override fun toString(): String = "RunEvents(open=${run != null}, request=$request, call=${call != null})"

    companion object {
        /** The call id of a routine's step [step], which no provider gives (spec 22.2.2). */
        fun routineCall(step: Int): String = "routine-$step"
    }
}

// A run's random 128-bit id, as 32 lowercase hexadecimal characters.
private fun randomRunId(): String = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

/** How a step's call ended, for its result (spec 22.2.1). */
internal fun Done.status(): CallStatus = when {
    invalid -> CallStatus.INVALID
    !executed -> CallStatus.NOT_RUN
    repair != null || outcome is Outcome.Refused || outcome is Outcome.CheckFailed -> CallStatus.REFUSED
    outcome is Outcome.Failed || outcome == Outcome.PermissionRefused -> CallStatus.FAILED
    else -> CallStatus.DONE
}
