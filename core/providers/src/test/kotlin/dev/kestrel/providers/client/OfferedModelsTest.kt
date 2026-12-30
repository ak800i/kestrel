package dev.kestrel.providers.client

import dev.kestrel.providers.catalog.InputKind
import dev.kestrel.providers.catalog.ToolMode
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.providers.signin.SignInFixtures.catalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rows that a profile offers per choice, and the defaults among them (design D12 and D13). */
class OfferedModelsTest {
    private fun listed(vararg ids: Pair<String, String>, tools: Boolean? = true) = ids.map { (id, name) -> DiscoveredModel(id, name, tools = tools) }

    @Test
    fun anApiKeyProfileOffersTheCatalogsRowsBesideItsList() {
        val rows = OfferedModels.rows(catalog, "amazon-bedrock-mantle", "mantle-api-key", listed("mistral.test-model" to "Mistral test"))

        val claudeRows = catalog.provider("amazon-bedrock-mantle")!!.models.map { it.id }
        assertTrue(claudeRows.isNotEmpty())
        assertEquals(claudeRows + "mistral.test-model", rows.map { it.id })
    }

    @Test
    fun anEmptyCopilotCatalogueCannotOfferTheDraftOrTheSavedRoleAsAFallback() {
        val error = assertThrows(ProviderException::class.java) { OfferedModels.defaults(catalog, "github-copilot", emptyList()) }
        assertEquals(ProviderError.ModelUnavailable, error.error)
        assertTrue(OfferedModels.unavailable("github-copilot", "claude-opus-5.5", emptyList()))
        assertFalse(OfferedModels.unavailable("github-copilot", "claude-opus-5.5", null))
        assertFalse(OfferedModels.unavailable("ollama", "custom", emptyList()))
    }

    @Test
    fun copilotAndTheChatGptPlanOfferOnlyTheirListsWithTheCatalogsPrices() {
        val copilot = OfferedModels.rows(catalog, "github-copilot", "github-copilot", listed("claude-sonnet-5.5" to "Claude Sonnet 5.5", "copilot-new" to "New"))
        val plan = OfferedModels.rows(catalog, "openai", "chatgpt-plan", listed("gpt-6.1-sol" to "GPT-6.1 Sol", "gpt-plan-only" to "Plan only"))
        val noTools = OfferedModels.rows(catalog, "github-copilot", "github-copilot", listed("gpt-5.4-nano" to "GPT-5.4 nano", tools = false))

        assertEquals(listOf("claude-sonnet-5.5", "copilot-new"), copilot.map { it.id })
        assertTrue(copilot[0].prices.isNotEmpty())
        assertEquals(listOf("gpt-6.1-sol", "gpt-plan-only"), plan.map { it.id })
        assertEquals(ToolMode.NATIVE, plan[1].toolMode)
        assertEquals(setOf(InputKind.TEXT), plan[1].input)
        assertEquals(ToolMode.JSON, noTools.single().toolMode)
    }

    // Spec 10.6: the provider's refusal counts for a model of its list and for one that only the catalog knows.
    @Test
    fun aModelThatTheProviderRefusedIsNotOffered() {
        val openai = catalog.provider("openai")!!.models.first().id
        val refused = listOf(DiscoveredModel(openai, openai, refused = true), DiscoveredModel("gpt-own", "Own", refused = true), DiscoveredModel("gpt-new", "New"))

        val rows = OfferedModels.rows(catalog, "openai", "openai-api-key", refused).map { it.id }

        assertEquals(listOf(false, false, true), listOf(openai, "gpt-own", "gpt-new").map { it in rows })
    }

    @Test
    fun theSuggestionIsTheNewestOfTheSameFamilyElseTheRolesDefault() {
        fun suggested(gone: String, vararg ids: String, role: ModelRole = ModelRole.VERSATILE, tools: Boolean? = true): String? {
            val rows = OfferedModels.rows(catalog, "github-copilot", "github-copilot", listed(*ids.map { it to it }.toTypedArray(), tools = tools))
            return OfferedModels.replacement(catalog, "github-copilot", role, gone, rows)?.id
        }
        val sonnets = arrayOf("gpt-6-luna", "claude-sonnet-5.5", "claude-sonnet-5.10", "claude-sonnet-5.6", "gpt-6.1-terra")

        assertEquals("claude-sonnet-5.10", suggested("claude-sonnet-5.4", *sonnets))
        assertEquals("the refused model itself is still in the list", "claude-sonnet-5.6", suggested("claude-sonnet-5.10", *sonnets))
        assertEquals("gemini-4-pro", suggested("gemini-3-pro-preview", "gpt-6-luna", "gemini-4-pro"))
        assertEquals("gpt-6.1-terra", suggested("grok-4", *sonnets))
        assertEquals("gpt-6-luna", suggested("grok-4", *sonnets, role = ModelRole.LIGHTWEIGHT))
        assertEquals("a model without tool calls is better than none", "gpt-old", suggested("grok-4", "gpt-old", tools = false))
        assertEquals(null, suggested("grok-4", "grok-4"))
    }

    @Test
    fun copilotsDefaultsComeByNameAndTheOthersFromTheCatalogOrTheFirstRow() {
        fun copilot(vararg names: Pair<String, String>) =
            OfferedModels.defaults(catalog, "github-copilot", OfferedModels.rows(catalog, "github-copilot", "github-copilot", listed(*names)))

        assertEquals(
            ModelDefaults("gpt-6-luna", "gpt-6.1-terra"),
            copilot("claude-haiku-5.5" to "Claude Haiku 5.5", "gpt-6-luna" to "GPT-6 Luna", "gpt-6.1-terra" to "GPT-6.1 Terra"),
        )
        assertEquals(ModelDefaults("claude-haiku-5.5", "claude-haiku-5.5"), copilot("claude-haiku-5.5" to "Claude Haiku 5.5"))
        val openai = OfferedModels.rows(catalog, "openai", "openai-api-key", emptyList())
        assertEquals(ModelDefaults("gpt-6-luna", openai.first().id), OfferedModels.defaults(catalog, "openai", openai))
        assertEquals(ModelDefaults(null, null), OfferedModels.defaults(catalog, "ollama", emptyList()))
    }
}
