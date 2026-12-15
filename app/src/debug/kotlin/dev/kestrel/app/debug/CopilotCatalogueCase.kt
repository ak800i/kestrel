package dev.kestrel.app.debug

import dev.kestrel.providers.catalog.CatalogLoader
import dev.kestrel.providers.copilot.CopilotModels
import dev.kestrel.providers.discovery.DiscoveredModel

internal object CopilotCatalogueCase {
    private val probes = mapOf("opus" to "Claude Opus 5.5", "sonnet" to "Claude Sonnet 5.5", "gpt" to "GPT-6 Luna")
    private val publicId = Regex("""(?:claude[-._](?:opus|sonnet)[-._]5[-._]5|gpt[-._]6[-._]luna)(?:[-._][0-9]{8})?""", RegexOption.IGNORE_CASE)

    // A limit's field name as the answer may show it: an identifier, never free text.
    private val fieldName = Regex("[A-Za-z0-9_]{1,64}")

    suspend fun run(source: CopilotModels, cached: List<DiscoveredModel>): String {
        val rows = source.catalogue()
        val offered = rows.mapNotNull { it.offered }.distinctBy { it.id }
        return buildString {
            append("case=catalogue outcome=ok")
            for ((key, name) in probes) {
                val old = selected(cached, name)
                val choice = selected(offered, name)
                val row = if (choice != null) rows.first { it.offered === choice } else rows.firstOrNull { matches(name, it.id, it.name) }
                append(" $key.cached=${safeId(old?.id)} $key.id=${safeId(row?.id)}")
                append(" $key.picker=${row?.picker ?: "unknown"} $key.policy=${row?.policy ?: "missing"}")
                append(" $key.http=${row?.routes.orEmpty().joinToString(",") { it.path }.ifEmpty { "none" }}")
                append(" $key.selected=${choice?.copilotPath ?: "none"}")
                append(" $key.cachedWindow=${window(old)} $key.window=${window(choice)} $key.cachedPrompt=${promptLimit(old)}")
                append(" $key.limits=${row?.limits.orEmpty().filter { fieldName.matches(it.first) }.joinToString(",") { (field, value) -> "$field:$value" }.ifEmpty { "none" }}")
            }
        }
    }

    // A model's window as Kestrel holds it: none without the model, unknown when its list reported no window.
    private fun window(model: DiscoveredModel?): String = model?.let { it.contextWindow?.toString() ?: "unknown" } ?: "none"

    // The prompt limit that Kestrel holds for a model, as its window: today's is among the row's limits.
    private fun promptLimit(model: DiscoveredModel?): String = model?.let { it.promptLimit?.toString() ?: "unknown" } ?: "none"

    /** The same row (and exact ID) that a named provider-live case selects, never a reconstructed model ID. */
    fun selected(rows: List<DiscoveredModel>, name: String): DiscoveredModel? = rows.firstOrNull { matches(name, it.id, it.name) }

    private fun matches(wanted: String, id: String, name: String): Boolean {
        val normal = CatalogLoader.normalise(wanted)
        return CatalogLoader.normalise(id) == normal || CatalogLoader.normalise(name) == normal
    }

    private fun safeId(id: String?): String = when {
        id == null -> "none"
        publicId.matches(id) -> id
        else -> "redacted"
    }
}
