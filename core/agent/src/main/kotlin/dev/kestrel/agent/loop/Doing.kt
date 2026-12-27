package dev.kestrel.agent.loop

import dev.kestrel.agent.EarText
import dev.kestrel.agent.tools.AgentCall

/**
 * What Kestrel is doing, for the owner's eyes and ears (spec 8.9): the reason of a call that changes something or opens
 * something, "Pasting the copied text into Keep", or null for a step that only reads and for a reason that names nothing
 * concrete. An app that opens has its name for such a reason. The words that the step types stay out of it.
 */
internal object Doing {
    fun of(call: AgentCall, app: String?): String? = when (call) {
        is AgentCall.Tap, is AgentCall.LongPress, is AgentCall.SetSlider, is AgentCall.OpenUrl, is AgentCall.OpenDeepLink, is AgentCall.OpenSettings -> concrete(call.reason)
        is AgentCall.TypeText -> concrete(if (isLong(call.text)) call.reason.replace(call.text.trim(), "the text") else call.reason)
        is AgentCall.OpenApp -> concrete(call.reason) ?: app?.let { "Opening $it" }
        else -> null
    }

    private fun isLong(text: String): Boolean = text.trim().split(Regex("""\s+""")).size > EarText.QUOTED_WORDS

    private fun concrete(reason: String?): String? =
        reason?.let(EarText::of)?.trimEnd('.', '…', ' ')?.takeIf { STARTS_WITH_A_DEED.containsMatchIn(it) && !NAMES_A_STEP.containsMatchIn(it) }

    private val STARTS_WITH_A_DEED = Regex("""^\p{L}+ing\s+\S""", RegexOption.IGNORE_CASE)
    private val NAMES_A_STEP = Regex("""\bstep \d""", RegexOption.IGNORE_CASE)
}
