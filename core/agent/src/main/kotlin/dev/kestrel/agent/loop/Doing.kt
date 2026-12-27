package dev.kestrel.agent.loop

import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.Category
import dev.kestrel.safety.LabelWords

/**
 * What Kestrel knows of a step that acts, from the step's own data: the [category] that the safety check rated, the [app]
 * that it acts in or opens, the purpose of the [field] that it types into, the label of the [control] that it presses, and
 * the texts that the step or the task types or a field holds ([payloads]).
 */
internal class Deed(
    val category: Category,
    val app: String?,
    val field: String? = null,
    val control: String? = null,
    val payloads: List<String> = emptyList(),
) {
    override fun toString(): String =
        "Deed(category=$category, app=${app != null}, field=${field != null}, control=${control != null}, payloads=${payloads.size})"
}

/**
 * What Kestrel is doing, for the owner's eyes and ears alike (spec 8.9): "Typing into "Title" in Keep" or "Tapping Save in
 * Keep", or null for a step that only reads and for one that names nothing. It names a step by its [Deed] alone, never by the
 * model's reason for it, which can hold a message's words.
 */
internal object Doing {
    fun of(call: AgentCall, deed: Deed): String? = when (call) {
        is AgentCall.TypeText -> "Typing${field(deed)}${place(deed)}"
        is AgentCall.Tap -> press("Tapping", deed)
        is AgentCall.LongPress -> press("Holding", deed)
        is AgentCall.SetSlider -> "Moving a slider${place(deed)}"
        is AgentCall.OpenApp -> deed.app?.let { "Opening $it" }
        is AgentCall.OpenUrl, is AgentCall.OpenDeepLink -> "Opening ${deed.app ?: "a link"}"
        is AgentCall.OpenSettings -> "Opening Android's settings"
        else -> null
    }

    private fun press(verb: String, deed: Deed): String? {
        if (deed.category == Category.SENDING) return "Sending${place(deed)}"
        val control = deed.control?.trim()?.takeIf { label -> LabelWords.isAction(label) && deed.payloads.none { same(label, it) } }
        if (control == null && deed.app == null) return null
        return "$verb${control?.let { " $it" }.orEmpty()}${place(deed)}"
    }

    // A typed "OK" is a message, also when a control has the same label.
    private fun same(label: String, payload: String): Boolean = Normalizer.normalize(label) == Normalizer.normalize(payload)
    private fun place(deed: Deed): String = deed.app?.let { " in $it" }.orEmpty()

    private fun field(deed: Deed): String = name(deed.field)?.let { " into \"$it\"" }.orEmpty()

    // A field's purpose has a few words; a longer one is a sentence of the app's that names no field.
    private fun name(text: String?): String? =
        text?.trim()?.trimEnd('.', '…', ':', ' ')?.takeIf { it.isNotEmpty() && it.split(SPACES).size <= NAME_WORDS }

    private const val NAME_WORDS = 4
    private val SPACES = Regex("""\s+""")
}
