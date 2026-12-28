package dev.kestrel.agent.replay

import dev.kestrel.agent.loop.Audit
import dev.kestrel.agent.loop.CompletionAudits
import dev.kestrel.agent.loop.Conversation
import dev.kestrel.agent.loop.Reply
import dev.kestrel.agent.loop.StepFrame
import dev.kestrel.agent.loop.ToolCalls
import dev.kestrel.agent.tools.ActionMapper
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.safety.SafetyCheck
import dev.kestrel.safety.Vault
import kotlinx.serialization.json.JsonObject

/**
 * A replay of one recorded request (plan 9B's fast loop): the request built again with the code of this build
 * ([rebuild]), and the model's choice in a reply to it ([choice]), judged by this build's safety check on the screen that
 * the step recorded, so that a fix of the prompt, the tools or the safety rules shows its effect without a run.
 */
object RequestReplay {
    /**
     * [record]'s request as this build sends it: a step's with this build's system prompt and tools for the run's settings
     * ([StepFrame]), its output limit and its role's reasoning, the rest (the messages, the context and the tool choice
     * that the run's state gave) as recorded; an audit's built from its evidence by [CompletionAudits.request]. Null for a
     * vision parse, whose screenshot is never recorded.
     */
    fun rebuild(record: RequestRecord): ChatRequest? = when (record) {
        is RequestRecord.Step -> {
            val frame = StepFrame.of(record.settings)
            record.request.copy(
                system = frame.system,
                tools = frame.tools,
                maxOutputTokens = Conversation.MAX_OUTPUT_TOKENS,
                reasoning = Conversation.reasoning(record.role),
            )
        }
        is RequestRecord.Audit -> CompletionAudits.request(record.evidence)
        is RequestRecord.Parse -> null
    }

    /**
     * The model's choice in [response] to [record]: for a step, its tool call, read as the run reads it, with the free
     * texts that change no action left out of [Choice.key], and the safety check's judgement of it on the recorded screen;
     * for an audit, its verdict.
     */
    fun choice(record: RequestRecord, response: ChatResponse): Choice = when (record) {
        is RequestRecord.Step -> step(record, response)
        is RequestRecord.Audit -> Choice(
            when (CompletionAudits.verdict(response)) {
                Audit.Accepted -> ACCEPTED
                is Audit.Rejected -> REJECTED
                Audit.Unavailable -> UNAVAILABLE
            },
            judgement = null,
        )
        is RequestRecord.Parse -> Choice(PARSE, judgement = null)
    }

    // The step's reply as the run reads it (ToolCalls.read), and its call as the run would act on it.
    private fun step(record: RequestRecord.Step, response: ChatResponse): Choice {
        val judge = record.judge
        return when (val reply = ToolCalls.read(response, judge.table, Vault(), record.settings.quoting, Capabilities.of(record.settings))) {
            is Reply.Invalid -> Choice("${reply.tool ?: NO_CALL} invalid", judgement = null, invalid = reply.fault.wire)
            is Reply.Act -> {
                val number = (reply.call as? AgentCall.WebFetch)?.number
                val resultAddress = number?.let(judge.webAddresses::get)
                val key = "${reply.name} ${JsonObject(reply.arguments.filterKeys { it !in FREE_TEXTS }.toSortedMap())}"
                // The run fails a fetch of a number that no web result has before the safety check.
                if (number != null && resultAddress == null) return Choice(key, judgement = null)
                val proposal = ActionMapper.proposal(reply.call, judge.table, judge.appLabel, resultAddress = resultAddress)
                val assessment = SafetyCheck.assess(proposal, judge.screen, judge.safety, record.settings.safety, record.settings.environment)
                Choice(key, Judgement(assessment.category.wire, DecisionKind.of(assessment.decision).wire, assessment.rule.wire))
            }
        }
    }

    /** A reply's choice: [key] names it, [judgement] is the safety check's, and [invalid] the rule of a call that the run would refuse. */
    data class Choice(val key: String, val judgement: Judgement?, val invalid: String? = null)

    /** The safety check's judgement of a step's call: its category, its decision's kind and the rule that decided it. */
    data class Judgement(val category: String, val decision: String, val rule: String)

    const val ACCEPTED = "accepted"
    const val REJECTED = "rejected"
    const val UNAVAILABLE = "unavailable"
    const val NO_CALL = "no-call"
    const val PARSE = "parse"

    // The arguments that hold the model's own words about a call, which change nothing of what it does.
    private val FREE_TEXTS = setOf("reason", "checklist", "notes", "signature")
}
