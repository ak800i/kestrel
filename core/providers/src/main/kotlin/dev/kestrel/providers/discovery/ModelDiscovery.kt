package dev.kestrel.providers.discovery

import dev.kestrel.providers.catalog.InputKind
import dev.kestrel.providers.chat.RequestStyle
import kotlinx.serialization.Serializable

/**
 * A model that a provider's own list reports (design D13). A local server's model names may be the owner's own, so
 * toString prints only lengths and kinds.
 */
@Serializable
data class DiscoveredModel(
    val id: String,
    val name: String,
    val input: Set<InputKind> = setOf(InputKind.TEXT),
    val reasoning: Boolean = false,
    val reasoningEfforts: List<String>? = null,
    val contextWindow: Int? = null,
    val maxTokens: Int? = null,
    /**
     * The most tokens that a request may hold by the provider's own list, apart from its window (Copilot's
     * `max_prompt_tokens`), or null when the list reports none, as in lists stored before Kestrel kept it.
     */
    val promptLimit: Int? = null,
    val tools: Boolean? = null,
    val streaming: Boolean? = null,
    val style: RequestStyle? = null,
    /** The exact supported endpoint of a Copilot row. Lists saved before this field need a new catalogue lookup. */
    val copilotPath: String? = null,
    /**
     * Whether the provider said that it has no such model since the list was read, so that the profile no longer offers it
     * (spec 10.6). A new list and an answer of the model take it back.
     */
    val refused: Boolean = false,
) {
    override fun toString(): String =
        "DiscoveredModel(idLength=${id.length}, input=$input, reasoning=$reasoning, tools=$tools, style=$style)"
}

/** Reads a provider's model list; it runs only when a profile is created, when the owner taps "Refresh models", or at the first use of a Copilot list that an older Kestrel saved. */
fun interface ModelDiscovery {
    suspend fun list(): List<DiscoveredModel>
}
