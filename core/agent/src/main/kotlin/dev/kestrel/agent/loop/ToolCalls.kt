package dev.kestrel.agent.loop

import dev.kestrel.agent.CallFault
import dev.kestrel.agent.CallRule
import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.agent.tools.ParsedCall
import dev.kestrel.agent.tools.ToolArguments
import dev.kestrel.agent.tools.Tools
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.InvalidKind
import dev.kestrel.providers.chat.ReasoningLevel
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.ToolChoice
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.safety.Vault
import kotlinx.serialization.json.JsonObject

/** What Kestrel does with one reply of the model (design D4). */
sealed interface Reply {
    /**
     * The reply's first call [call] runs; [notRun] answers each other call of the reply (D32 item 6); [arguments] are the
     * call's arguments as Kestrel read them, without datamarking's marks, which a routine records (design D13 of
     * sub-project 6); [ride] is the checklist's update, which a recorded routine never replays.
     */
    data class Act(
        val callId: String,
        val name: String,
        val call: AgentCall,
        val notRun: List<ResultText>,
        val arguments: JsonObject,
        val ride: AgentCall.UpdateChecklist? = null,
    ) : Reply {
        override fun toString(): String = "Act(call=$call, notRun=${notRun.size}, ride=${ride != null})"
    }

    /**
     * No call that Kestrel can use: [results] answer every call of the reply, the first (or each, beside a call that the
     * adapter could not use) with what was wrong, and [reprompt]
     * follows when the reply had no call to answer (D32 item 7). It counts as one invalid tool call (spec 11.7, 14.2).
     * [fault] is the rule that the reply broke, and [tool] the call's tool when Kestrel has that tool, for the evaluation's
     * record (spec 16.5); a tool that Kestrel does not have is never named, because its name is the model's own text.
     */
    data class Invalid(val results: List<ResultText>, val reprompt: Redacted?, val tool: String?, val fault: CallFault) : Reply {
        override fun toString(): String = "Invalid(results=${results.size}, reprompt=${reprompt != null}, tool=$tool, fault=$fault)"
    }
}

/**
 * The rules for the model's replies (design D4; D32 items 6 and 7): Kestrel runs only the first tool call of a reply and
 * answers every other call with [NOT_RUN], which does not count as an invalid call. A reply with text and no call, a call
 * that the adapter could not use, a call whose arguments break its schema or name a number that the newest observation
 * does not have, and a reply cut by `MAX_TOKENS` or stopped as `FILTERED` are invalid: a call with an ID gets a failed
 * result with a fixed sentence (never the model's text), and a reply without one gets a re-prompt. A reply with a call that
 * the adapter could not use is invalid also when it holds usable calls: none of them runs, and each gets a failed result.
 */
object ToolCalls {
    const val NOT_RUN = "Not run: Kestrel runs one action per step."
    const val REPROMPT = "Reply with exactly one tool call."
    const val CUT = "The reply was cut off before it ended."
    const val FILTERED = "The provider's filter stopped the reply."
    private const val OTHER_UNUSABLE = "Not run: another call of this reply could not be used."

    /**
     * [quoting] is the run's: with datamarking the call's arguments lose their marks first (design D13 of sub-project 6).
     * [capabilities] are the round's: a call of a tool that it does not offer is invalid (plan 9B, decision 20).
     */
    fun read(response: ChatResponse, table: ObservationTable, vault: Vault, quoting: Quoting, capabilities: Capabilities = Capabilities.ALL): Reply {
        val calls = response.message.toolCalls
        val known = calls.firstOrNull()?.name?.takeIf { name -> Tools.offered(capabilities).any { it.name == name } }
        when (response.stop) {
            StopReason.MAX_TOKENS -> return invalid(response, CUT, known, CallFault(CallRule.CUT))
            StopReason.FILTERED -> return invalid(response, FILTERED, known, CallFault(CallRule.FILTERED))
            else -> Unit
        }
        // The adapter leaves an unusable call out of the message and keeps the others, so a usable call beside it may be the
        // model's second one: no call of such a reply runs. The unusable call's tool is unknown.
        response.invalidToolCall?.let { unusable ->
            // The adapter knows only the request's tools, so a tool that a setting turned off is unknown to it (D55).
            val off = unusable.tool?.let { ToolArguments.turnedOff(it, capabilities) }
            val what = off?.reason ?: sentence(unusable.kind)
            return invalid(response, if (calls.isEmpty()) what else "$OTHER_UNUSABLE $what", null, off?.fault ?: CallFault(rule(unusable.kind)))
        }
        val first = calls.firstOrNull() ?: return invalid(response, null, null, CallFault(CallRule.NO_CALL))
        val notRun = calls.drop(1).map { ResultText(it.id, it.name, Redacted.kestrel(NOT_RUN), failed = true) }
        // The model sometimes copies marked text, so with datamarking every mark is a space before anything reads the
        // arguments, and Kestrel never types, speaks, compares or stores one (design D13 of sub-project 6).
        val arguments = quoting.unmarkedArguments(first.arguments)
        return when (val parsed = ToolArguments.parse(first.name, arguments, table, vault, capabilities)) {
            is ParsedCall.Valid -> {
                val action = if (parsed.ride == null) arguments else JsonObject(arguments - Tools.CHECKLIST_FIELDS)
                Reply.Act(first.id, first.name, parsed.call, notRun, action, parsed.ride)
            }
            is ParsedCall.Invalid ->
                Reply.Invalid(listOf(ResultText(first.id, first.name, Redacted.kestrel(parsed.reason), failed = true)) + notRun, null, known, parsed.fault)
        }
    }

    // Every call gets [what] as its failed result; a reply without calls gets [what] and the re-prompt as a user message.
    private fun invalid(response: ChatResponse, what: String?, tool: String?, fault: CallFault): Reply.Invalid {
        val calls = response.message.toolCalls
        if (calls.isEmpty()) return Reply.Invalid(emptyList(), Redacted.kestrel(listOfNotNull(what, REPROMPT).joinToString(" ")), tool, fault)
        return Reply.Invalid(calls.map { ResultText(it.id, it.name, Redacted.kestrel(what ?: REPROMPT), failed = true) }, null, tool, fault)
    }

    /** The rule that a call which the adapter could not use broke. */
    private fun rule(kind: InvalidKind): CallRule = when (kind) {
        InvalidKind.ARGUMENTS_NOT_OBJECT -> CallRule.ARGUMENTS_NOT_OBJECT
        InvalidKind.UNKNOWN_TOOL -> CallRule.UNKNOWN_TOOL
        InvalidKind.MISSING_ARGUMENT -> CallRule.MISSING_ARGUMENT
        InvalidKind.NO_ACTION -> CallRule.NO_ACTION
        InvalidKind.BAD_JSON -> CallRule.BAD_JSON
    }

    /** Kestrel's sentence for a call that the adapter could not use; the model's own text is never repeated. */
    fun sentence(kind: InvalidKind): String = when (kind) {
        InvalidKind.ARGUMENTS_NOT_OBJECT -> "The call's arguments were not a JSON object."
        InvalidKind.UNKNOWN_TOOL -> "That tool does not exist."
        InvalidKind.MISSING_ARGUMENT -> "The call lacked a required argument."
        InvalidKind.NO_ACTION -> "The reply named no action."
        InvalidKind.BAD_JSON -> "The call was not valid JSON."
    }
}

/**
 * The tool choice per model (design D4; r59): `REQUIRED` asks for exactly one call where the style allows it; a model that
 * runs with a reasoning level gets `AUTO`; and after a 400 that names the tool choice, the same request goes once more
 * with `AUTO`, which that model keeps for the rest of the task.
 */
class ToolChoices {
    private val automatic = mutableSetOf<String>()

    fun choice(modelId: String, reasoning: ReasoningLevel?): ToolChoice =
        if (reasoning != null || modelId in automatic) ToolChoice.AUTO else ToolChoice.REQUIRED

    /** Whether the request that got [error] with [sent] goes once more with `AUTO`; from now on [modelId] gets `AUTO`. */
    fun fallBack(modelId: String, sent: ToolChoice, error: ProviderError): Boolean =
        error is ProviderError.BadRequest && error.toolChoice && sent != ToolChoice.AUTO && automatic.add(modelId)

    override fun toString(): String = "ToolChoices(automatic=${automatic.size})"
}
