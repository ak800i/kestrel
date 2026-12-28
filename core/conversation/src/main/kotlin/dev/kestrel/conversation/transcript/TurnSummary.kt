package dev.kestrel.conversation.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.ModelSwitch
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.transcript.BeforeTestMode
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.CostUnit
import dev.kestrel.agent.transcript.DecisionAnswer
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.EndReasonWords
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.ModelRoleWords
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.SafetyRuleWords
import dev.kestrel.agent.transcript.StopReasonWords
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.SafetyRule
import kotlinx.serialization.Serializable

/**
 * What a collapsed row shows of an event (spec 22.2.1 and 22.2.3; plan 8A), so that plan 8B draws and labels a row without
 * the event's details. Each field has one meaning, and each kind is stored by its fixed word in a field of its type:
 * - a record's line: [ownerLine] or [kestrelLine], and the owner's [channel];
 * - a run's start: [runKind], [cause], the profile's [provider] and its [lightweight] and [versatile] models;
 * - a request: its number [request], the run's [step] that it served, the model's [role] and [model];
 * - a response: [stop], how many [calls] it held, and whether Kestrel [hidden] values in it; a request's [failure];
 * - a call: [call], [tool], the safety check's [category], [decision] and the [rule] that made it (plan 8C), the decision
 *   and rule [before] test mode when test mode changed them (plan 8F), the owner's [answer], and its result's [status];
 * - a message that Kestrel added: its kind ([message]) and the step after which it went ([afterStep]);
 * - the owner's instructions (plan 8C): the files that a run's input used, and those that arrived during a run after the
 *   step [afterStep], by their paths and revisions ([references]), which the screen lists and opens;
 * - a turn's suggestions (plan 8E): their ids ([suggestions]);
 * - a run's end: [end], whether it [handedToAgent], and its totals of [requests] and [steps];
 * - time and cost: [millis] (a response's latency, an action's time, or a run's working time, which the turn's footer shows), [credits], [usd], whether the cost was
 *   [costEstimated], and the tokens in, out and cached, and whether they were [tokensEstimated];
 * - [text]: only ever text to show: a line's words, a result line, a routine's name, Kestrel's question or reason, or a
 *   message as the model got it, at most [TranscriptCodec.SUMMARY_TEXT] characters, the "…" of a cut included;
 * - [cut]: how many characters the event's own bound left out of its details;
 * - plan 8B's, for the screen: a run start's [choice] and its cost's unit ([cost]), a request's model name ([modelName]),
 *   the tools of a response's calls in their order ([tools]), and the names of a run's models ([models]).
 *
 * toString prints only kinds and counts.
 */
@Serializable
data class TurnSummary(
    val ownerLine: OwnerLineKind? = null,
    val kestrelLine: KestrelLineKind? = null,
    val channel: @Serializable(with = InputChannelWords::class) InputChannel? = null,
    val runKind: RunKind? = null,
    val cause: RunCause? = null,
    val provider: String? = null,
    val lightweight: String? = null,
    val versatile: String? = null,
    val request: Int? = null,
    val step: Int? = null,
    val role: @Serializable(with = ModelRoleWords::class) ModelRole? = null,
    val model: String? = null,
    val stop: @Serializable(with = StopReasonWords::class) StopReason? = null,
    val calls: Int? = null,
    val hidden: Boolean = false,
    val failure: RequestFailure? = null,
    val call: String? = null,
    val tool: String? = null,
    val category: String? = null,
    val decision: DecisionKind? = null,
    val answer: DecisionAnswer? = null,
    val rule: @Serializable(with = SafetyRuleWords::class) SafetyRule? = null,
    val before: BeforeTestMode? = null,
    val status: CallStatus? = null,
    val message: MessageKind? = null,
    val afterStep: Int? = null,
    val end: @Serializable(with = EndReasonWords::class) EndReason? = null,
    val handedToAgent: Boolean = false,
    val requests: Int? = null,
    val steps: Int? = null,
    val millis: Long? = null,
    val credits: Double? = null,
    val usd: Double? = null,
    val costEstimated: Boolean = false,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val cachedTokens: Long? = null,
    val tokensEstimated: Boolean = false,
    val text: String? = null,
    val cut: Int = 0,
    val choice: RunChoice? = null,
    val cost: CostUnit? = null,
    val modelName: String? = null,
    val tools: List<String> = emptyList(),
    val models: List<String> = emptyList(),
    val references: List<GuidanceReference> = emptyList(),
    /** A turn's suggestions by their ids (plan 8E). */
    val suggestions: List<String> = emptyList(),
    val modelSwitch: ModelSwitch? = null,
) {
    override fun toString(): String =
        "TurnSummary(ownerLine=$ownerLine, kestrelLine=$kestrelLine, runKind=$runKind, cause=$cause, status=$status, " +
            "decision=$decision, failure=$failure, message=$message, text=${text?.length}, end=$end, cut=$cut, choice=$choice, " +
            "tools=${tools.size}, models=${models.size}, references=${references.size}, suggestions=${suggestions.size})"

    companion object {
        fun of(event: TranscriptEvent, cut: Int): TurnSummary = when (event) {
            is TranscriptEvent.OwnerLine -> TurnSummary(ownerLine = event.line, channel = event.channel, text = short(event.text), cut = cut)
            is TranscriptEvent.KestrelLine -> TurnSummary(kestrelLine = event.line, text = short(event.text), cut = cut)
            is TranscriptEvent.Suggested -> TurnSummary(suggestions = event.suggestions, cut = cut)
            is TranscriptEvent.Run -> of(event.event, cut)
        }

        private fun of(run: TurnEvent, cut: Int): TurnSummary = when (run) {
            is TurnEvent.RunStarted -> TurnSummary(
                runKind = run.kind, cause = run.cause, provider = run.provider, lightweight = run.lightweight, versatile = run.versatile,
                text = run.routine?.let(::short), cut = cut, choice = run.choice, cost = run.cost,
            )
            is TurnEvent.RunInput -> TurnSummary(cut = cut, references = run.references)
            is TurnEvent.RequestSent -> TurnSummary(request = run.request, step = run.step, role = run.role, model = run.model, cut = cut, modelName = run.name)
            is TurnEvent.ResponseReceived -> TurnSummary(
                request = run.request, stop = run.stop, calls = run.calls.size, hidden = run.hidden, millis = run.latencyMillis,
                credits = run.credits, usd = run.usd, costEstimated = run.costEstimated, cut = cut, tools = run.calls.map { it.name },
            ).withTokens(run.usage)
            is TurnEvent.RequestFailed -> TurnSummary(request = run.request, failure = run.failure, cut = cut)
            is TurnEvent.CallDecided -> TurnSummary(
                request = run.request, call = run.call, tool = run.tool, category = run.category, decision = run.decision,
                answer = run.answer, rule = run.rule, before = run.before, text = run.text?.let(::short), cut = cut,
            )
            is TurnEvent.ResultSent -> TurnSummary(
                request = run.request, step = run.step, call = run.call, tool = run.tool, status = run.status,
                text = run.line?.let(::short), millis = run.actionMillis, cut = cut, credits = run.spent?.credits,
            ).let { summary -> run.spent?.let { summary.withTokens(it.usage) } ?: summary }
            is TurnEvent.MessageSent -> TurnSummary(message = run.kind, afterStep = run.afterStep, text = short(run.text), cut = cut)
            is TurnEvent.GuidanceArrived -> TurnSummary(afterStep = run.afterStep, references = run.references, cut = cut)
            is TurnEvent.RunEnded -> TurnSummary(
                end = run.end, handedToAgent = run.handedToAgent, requests = run.requests, steps = run.steps, millis = run.workMillis,
                credits = run.credits, cut = cut, models = run.models, modelSwitch = run.modelSwitch,
            ).withTokens(run.usage)
        }

        private fun TurnSummary.withTokens(usage: TokenUsage) =
            copy(inputTokens = usage.input, outputTokens = usage.output, cachedTokens = usage.cacheRead, tokensEstimated = usage.estimated)

        // At most SUMMARY_TEXT characters, the mark of the cut included.
        private fun short(text: String): String = if (text.length <= TranscriptCodec.SUMMARY_TEXT) text else ScreenText.cut(text, TranscriptCodec.SUMMARY_TEXT - 1)
    }
}
