package dev.kestrel.agent.loop

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.goal.GoalPort
import dev.kestrel.agent.port.AgentClock
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.RoleModel
import dev.kestrel.agent.port.TaskLog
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
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.Category
import dev.kestrel.safety.Redactor
import kotlinx.coroutines.CancellationException
import java.security.SecureRandom

/**
 * The run's events for the transcript (spec 22.2.2; plan 8A), which it gives [goal] as they happen. A run starts when
 * Kestrel commits to it ([started]): a routine's run when its routine matched, the agent's run when its first request is
 * built, whose [input] follows at once; a task that ends before either shows no run. The class keeps the open run with its
 * totals, its open request and its open call, so that the run's end closes them: a request that got no response failed as
 * cancelled, and a call that got no result ended as its task did ([CallStatus.atEnd]). Every text that it is given was
 * redacted once already, as it entered the run's messages or by [ModelOutput], except the safety check's sentences, which
 * it redacts here with [redactor], once, as the activity log does. A failure of the goal's store is logged by its class
 * through [log] and never ends the task, as `RunTrace`'s are; a cancellation goes on.
 */
internal class RunEvents(
    private val goal: GoalPort,
    private val clock: AgentClock,
    private val redactor: Redactor,
    private val newRun: () -> String = ::randomRunId,
    private val log: suspend (TaskLog.Kind, String) -> Unit,
) {
    // The open run and its totals.
    private class Open(val id: String, val startedAt: Long) {
        var requests = 0
        var steps = 0
        var credits = 0.0
        var usage = TokenUsage.NONE
    }

    // The call whose result has not been sent: its id, its tool, its response's request (null for a routine's step) and its step.
    private class Call(val id: String, val tool: String, val request: Int?, val step: Int)

    private var run: Open? = null

    // The request that waits for its response, when it was sent, and the request of the newest response.
    private var request: Int? = null
    private var requestAt = 0L
    private var answered: Int? = null
    private var call: Call? = null

    /** A run of [kind] starts, for [cause], with [model]'s profile; a routine's run names its [routine]. */
    suspend fun started(kind: RunKind, cause: RunCause, model: ModelInfo, routine: String? = null) {
        val open = Open(newRun(), clock.elapsedMillis())
        run = open
        answered = null
        emit(TurnEvent.RunStarted(open.id, kind, cause, model.providerName, model.lightweight.id, model.versatile.id, routine))
    }

    /** The agent's run's first request after the system prompt, in its [parts]. */
    suspend fun input(parts: List<InputPart>) = within { emit(TurnEvent.RunInput(it.id, parts)) }

    /**
     * The run's next request goes to [model] in [role], for step [step]; [shrunk] and [leftOut] say what of the history it
     * carried shrunk or left out ([Conversation.shrunkSteps], [Conversation.leftOutSteps]).
     */
    suspend fun requestSent(step: Int, role: ModelRole, model: RoleModel, shrunk: List<Int>, leftOut: Int) = within { open ->
        open.requests++
        request = open.requests
        requestAt = clock.elapsedMillis()
        emit(TurnEvent.RequestSent(open.id, open.requests, step, role, model.id, shrunk, leftOut))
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

    /** Call [id] of [tool] starts at step [step]: the newest response's call when [ofResponse], else a routine's step. */
    fun calling(id: String, tool: String, step: Int, ofResponse: Boolean) {
        call = Call(id, tool, if (ofResponse) answered else null, step)
    }

    /** The safety check's [decision] on the call that runs, with Kestrel's sentence [text] and the owner's [answer]. */
    suspend fun decided(category: Category?, decision: DecisionKind, text: String?, answer: DecisionAnswer?) = within { open ->
        val current = call ?: return@within
        emit(TurnEvent.CallDecided(open.id, current.id, current.request, current.tool, category?.wire, decision, text?.let(redactor::redact), answer))
    }

    /** The result of the call that ran, as the request carries it: its [line], and the observation or data lines in [body]. */
    suspend fun resultSent(status: CallStatus, line: String, body: String?, screenshot: Boolean, actionMillis: Long) = within { open ->
        val current = call ?: return@within
        call = null
        open.steps++
        emit(TurnEvent.ResultSent(open.id, current.id, current.request, current.step, current.tool, status, line, body, screenshot, actionMillis))
    }

    /** A result of the newest response that no step ran: a second call, or a call of a reply that Kestrel could not use. */
    suspend fun otherResult(result: ResultText, step: Int) = within { open ->
        val status = if (result.text.text == ToolCalls.NOT_RUN) CallStatus.NOT_RUN else CallStatus.INVALID
        emit(TurnEvent.ResultSent(open.id, result.callId, answered, step, result.name, status, result.text.text, null, screenshot = false, actionMillis = null))
    }

    /** A message of Kestrel's own after step [afterStep], as the model gets it. */
    suspend fun messageSent(kind: MessageKind, afterStep: Int, text: String) = within { emit(TurnEvent.MessageSent(it.id, afterStep, kind, text)) }

    /** The routine's run hands over to the agent's run, which starts next. */
    suspend fun handedToAgent() = close(end = null)

    /** The task ended with [report]: the open run ends, and its open call and its open request with it. */
    suspend fun ended(report: TaskReport) = close(report.end)

    // The run's closing events are queued without waiting for the store (GoalPort.lastEvents), so that "stop" or a touch
    // ends the goal as fast as before; nothing of the run acts after them.
    private suspend fun close(end: EndReason?) {
        val open = run ?: return
        val closing = buildList {
            call?.let { current ->
                call = null
                open.steps++
                add(TurnEvent.ResultSent(open.id, current.id, current.request, current.step, current.tool, CallStatus.atEnd(end), null, null, screenshot = false, actionMillis = null))
            }
            request?.let { number ->
                request = null
                add(TurnEvent.RequestFailed(open.id, number, RequestFailure.CANCELLED))
            }
            add(TurnEvent.RunEnded(open.id, end, handedToAgent = end == null, open.requests, open.steps, clock.elapsedMillis() - open.startedAt, open.credits, open.usage))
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
    outcome is Outcome.Refused || outcome is Outcome.CheckFailed -> CallStatus.REFUSED
    outcome is Outcome.Failed || outcome == Outcome.PermissionRefused -> CallStatus.FAILED
    else -> CallStatus.DONE
}
