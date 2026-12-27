package dev.kestrel.agent.loop

import dev.kestrel.agent.EarText
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.safety.Category

/**
 * What Kestrel knows of a step that acts, from the step's own data: the [category] that the safety check rated, the [app]
 * that it acts in or opens, the purpose of the [field] that it types into, and the texts that the step or the task types or
 * a field holds ([payloads]).
 */
internal class Deed(val category: Category, val app: String?, val field: String? = null, val payloads: List<String> = emptyList()) {
    override fun toString(): String = "Deed(category=$category, app=${app != null}, field=${field != null}, payloads=${payloads.size})"
}

/**
 * What Kestrel is doing, for the owner's eyes and ears alike (spec 8.9): "Typing into "Title" in Keep", or null for a step
 * that only reads and for one that names nothing concrete. No message's words are in it: a step that types, sends or opens
 * something is named by its [Deed] alone, because the model's reason for it can hold them. Only another press has the
 * reason's words, without a quoted text and without what it is for.
 */
internal object Doing {
    fun of(call: AgentCall, deed: Deed): String? = when (call) {
        is AgentCall.TypeText -> "Typing${field(deed)}${place(deed)}"
        is AgentCall.Tap, is AgentCall.LongPress, is AgentCall.SetSlider -> press(call.reason.orEmpty(), deed)
        is AgentCall.OpenApp -> deed.app?.let { "Opening $it" }
        is AgentCall.OpenUrl, is AgentCall.OpenDeepLink -> "Opening ${deed.app ?: "a link"}"
        is AgentCall.OpenSettings -> "Opening Android's settings"
        else -> null
    }

    private fun press(reason: String, deed: Deed): String? {
        if (deed.category == Category.SENDING) return "Sending${place(deed)}"
        val words = concrete(reason) ?: return null
        val verb = words.substringBefore(' ')
        if (verb.lowercase() in TEXT_DEEDS) return "$verb${place(deed)}"
        val quoted = if (deed.category in TYPING) 0 else EarText.QUOTED_WORDS
        val said = concrete(EarText.withoutQuotes(words.replace(PURPOSE, ""), longerThan = quoted)) ?: return null
        return said.takeUnless { deed.payloads.any { text -> text.isNotBlank() && said.contains(text.trim(), ignoreCase = true) } }
    }

    private fun place(deed: Deed): String = deed.app?.let { " in $it" }.orEmpty()

    // A field's purpose of a few words; a longer one is a sentence of the app's that names no field.
    private fun field(deed: Deed): String {
        val name = deed.field?.trim()?.trimEnd('.', '…', ':', ' ')?.takeIf { it.isNotEmpty() } ?: return ""
        return if (name.split(SPACES).size > EarText.QUOTED_WORDS) "" else " into \"$name\""
    }

    private fun concrete(reason: String): String? =
        EarText.of(reason).trimEnd('.', '…', ' ').takeIf { STARTS_WITH_A_DEED.containsMatchIn(it) && !NAMES_A_STEP.containsMatchIn(it) }

    private val SPACES = Regex("""\s+""")
    private val STARTS_WITH_A_DEED = Regex("""^\p{L}+ing\s+\S""", RegexOption.IGNORE_CASE)
    private val NAMES_A_STEP = Regex("""\bstep \d""", RegexOption.IGNORE_CASE)
    private val TYPING = setOf(Category.TYPING_REQUEST, Category.TYPING_SCREEN_TEXT)

    // The deeds whose object is a text: the words after them can be the text itself.
    private val TEXT_DEEDS = setOf(
        "typing", "writing", "entering", "inserting", "pasting", "sending", "resending", "replying", "responding", "answering", "texting",
        "messaging", "emailing", "telling", "asking", "saying", "composing", "drafting", "sharing", "posting", "commenting", "forwarding", "submitting",
    )

    // What a press is for, which can be a text that a later step types: "Opening Ana's chat to say …".
    private val PURPOSE = Regex(
        """\s+(?:(?:to|and)\s+(?:say|tell|write|type|enter|paste|send|text|reply|respond|ask|message|let|inform|answer|share|post)|saying|telling|with the (?:text|message|words))\b.*""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
}
