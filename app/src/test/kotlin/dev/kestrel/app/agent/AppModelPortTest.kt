package dev.kestrel.app.agent

import dev.kestrel.providers.catalog.AuthMethod
import dev.kestrel.providers.catalog.LocalServerKind
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.chat.CacheFields
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.cost.Cost
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.profiles.HistoryBudgetChoice
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppModelPortTest {
    private fun profile(providerId: String, lightweight: String, versatile: String = lightweight, region: String? = null, local: LocalServerKind? = null) =
        Profile(
            "p1", "Mine", providerId, "key", AuthMethod.API_KEY, null, region = region, localServer = local,
            lightweight = ProfileModel(lightweight), versatile = ProfileModel(versatile),
        )

    @Test
    fun theProfileChecksRefuseTheModelsThatCannotWork() {
        val vertex = profile("google-vertex", "claude-opus-5@20261001", region = "europe-west4")

        assertEquals(ProfileChecks.VERTEX_LOCATION, ProfileChecks.unusable(vertex, RequestStyle.VERTEX, ModelEntry("claude-opus-5@20261001", "Claude Opus 5")))
        assertNull(ProfileChecks.unusable(vertex.copy(region = "global"), RequestStyle.VERTEX, ModelEntry("claude-opus-5", "Claude Opus 5")))
        assertNull(ProfileChecks.unusable(vertex, RequestStyle.VERTEX, ModelEntry("claude-opus-5-5", "Claude Opus 5.5")))
        val arn = "arn:aws:bedrock:eu-west-1:123456789012:application-inference-profile/abc"
        assertEquals(ProfileChecks.BEDROCK_PROFILE, ProfileChecks.unusable(profile("amazon-bedrock", arn), RequestStyle.BEDROCK, ModelEntry(arn, arn)))
        val ollama = profile("ollama", "qwen3:4b", local = LocalServerKind.OLLAMA)
        assertEquals(ProfileChecks.OLLAMA_WINDOW, ProfileChecks.unusable(ollama, null, ModelEntry("qwen3:4b", "qwen3:4b", contextWindow = 8_192)))
        assertNull(ProfileChecks.unusable(ollama, null, ModelEntry("qwen3:4b", "qwen3:4b", contextWindow = 32_768)))
    }

    @Test
    fun theModelInfoTakesTheTasksLightweightModelAndTheSignedThinking() {
        val anthropic = profile("anthropic", "claude-haiku-4-5", versatile = "claude-sonnet-5-5")

        val info = ModelInfos.of(anthropic, null, emptyList(), lightweight = "claude-haiku-5-5")

        assertEquals("claude-haiku-5-5", info.lightweight.id)
        assertTrue(info.lightweight.signedThinking)
        assertTrue(info.versatile.signedThinking)
        assertTrue(ModelInfos.of(profile("github-copilot", "claude-opus-5.6"), null, emptyList()).versatile.signedThinking)
        assertFalse(ModelInfos.of(anthropic, null, emptyList()).lightweight.signedThinking)
        val local = ModelInfos.of(profile("ollama", "qwen3:4b", local = LocalServerKind.OLLAMA), null, listOf(DiscoveredModel("qwen3:4b", "qwen3:4b", contextWindow = 8_192)))
        assertTrue(local.localOllama)
        assertEquals(ProfileChecks.OLLAMA_WINDOW, local.lightweight.unusable)
    }

    // Plan 9A, Task 5B: the agent takes the profile's history budget, null for Automatic, also with a task's own lightweight
    // model; a pinned model's profile is the profile that AppModels gives here.
    @Test
    fun theModelInfoCarriesTheProfilesHistoryBudget() {
        val automatic = profile("anthropic", "claude-haiku-4-5", versatile = "claude-sonnet-5-5")
        val chosen = automatic.copy(historyBudget = HistoryBudgetChoice.Tokens(400_000))

        assertNull(ModelInfos.of(automatic, null, emptyList()).historyBudget)
        assertEquals(400_000, ModelInfos.of(chosen, null, emptyList()).historyBudget)
        assertEquals(400_000, ModelInfos.of(chosen, null, emptyList(), lightweight = "claude-haiku-5-5").historyBudget)
    }

    // Plan 9A, decision 1: each role's model carries the prompt limit that the profile's list reports, for the agent's ceiling
    // and the page's maximum; a model that the list reports without one has none.
    @Test
    fun theModelInfoCarriesTheListsPromptLimit() {
        val copilot = profile("github-copilot", "gpt-6-luna", versatile = "claude-haiku-5.5")
        val listed = listOf(
            DiscoveredModel("gpt-6-luna", "GPT-6 Luna", contextWindow = 400_000, promptLimit = 272_000),
            DiscoveredModel("claude-haiku-5.5", "Claude Haiku 5.5", contextWindow = 200_000),
        )

        val info = ModelInfos.of(copilot, null, listed)

        assertEquals(400_000, info.lightweight.contextWindow)
        assertEquals(272_000, info.lightweight.promptLimit)
        assertNull(info.versatile.promptLimit)
    }

    // Plan 8B: the debug hook's lightweight model has the owner's switches of a role only when that role is the model, so
    // that no other model takes the lightweight role's price or switches (review M1 of Task 4).
    @Test
    fun theHooksLightweightModelHasOnlyTheSwitchesOfARoleThatIsIt() {
        val owned = Profile(
            "p1", "Mine", "anthropic", "key", AuthMethod.API_KEY, null,
            lightweight = ProfileModel("claude-haiku-4-5", images = true), versatile = ProfileModel("claude-sonnet-5-5", images = true),
        )

        assertTrue(ModelInfos.of(owned, null, emptyList()).lightweight.takesImages)
        assertFalse(ModelInfos.of(owned, null, emptyList(), lightweight = "claude-haiku-5-5").lightweight.takesImages)
        assertTrue(ModelInfos.of(owned, null, emptyList(), lightweight = "claude-sonnet-5-5").lightweight.takesImages)
    }

    // Spec 10.6: only the provider's word that it has no such model counts, never another failure.
    @Test
    fun aPortTellsWhetherTheProviderStillHasTheModel() = runTest {
        val seen = mutableListOf<String>()
        val watch = object : ModelWatch {
            override suspend fun refused(role: ModelRole) = Unit.also { seen += "refused $role" }

            override suspend fun answered(modelId: String) = Unit.also { seen += "answered $modelId" }
        }
        var error: ProviderError? = ProviderError.Timeout
        val info = ModelInfos.of(profile("github-copilot", "gpt-6-luna", versatile = "gpt-6.1-terra"), null, emptyList())
        val port = AppModelPort(info, CacheState { CacheFields.ALL }, watch = watch) { _, _ ->
            error?.let { throw ProviderException(it) }
            PricedResponse(ChatResponse(ChatMessage.Assistant(emptyList()), StopReason.END, Usage(input = 1, output = 1, cacheRead = 0), "gpt-6-luna"), Cost(0.0, 0.0, estimated = false, priceKnown = true, planUsage = false), RequestStyle.RESPONSES)
        }
        val request = ChatRequest("system", listOf(ChatMessage.User(listOf(Part.Text("hi")))), maxOutputTokens = 100)
        suspend fun call(role: ModelRole) = runCatching { port.call(role, request, step = 1) }.exceptionOrNull()

        call(ModelRole.LIGHTWEIGHT)
        error = ProviderError.ModelUnavailable
        assertEquals(ProviderError.ModelUnavailable, (call(ModelRole.VERSATILE) as ProviderException).error)
        error = null
        call(ModelRole.LIGHTWEIGHT)

        assertEquals(listOf("refused VERSATILE", "answered gpt-6-luna"), seen)
    }

    @Test
    fun aModelWhoseExplicitCacheReadsNothingFromStepThreeLosesTheExplicitMode() = runTest {
        val sent = mutableListOf<CacheFields>()
        var usage = Usage(input = 500, output = 10, cacheRead = 0)
        val info = ModelInfos.of(profile("github-copilot", "gpt-6-luna", versatile = "gpt-6.1-terra"), null, emptyList())
        val port = AppModelPort(info, CacheState { CacheFields.ALL }) { _, request ->
            sent += request.cacheFields
            PricedResponse(ChatResponse(ChatMessage.Assistant(emptyList()), StopReason.END, usage, "gpt-6-luna"), Cost(0.0, 0.0, estimated = false, priceKnown = true, planUsage = false), RequestStyle.RESPONSES)
        }
        val request = ChatRequest("system", listOf(ChatMessage.User(listOf(Part.Text("hi")))), maxOutputTokens = 100)

        port.call(ModelRole.LIGHTWEIGHT, request, step = 3)
        usage = Usage(input = 2_000, output = 10, cacheRead = 0)
        port.call(ModelRole.LIGHTWEIGHT, request, step = 2)
        port.call(ModelRole.LIGHTWEIGHT, request, step = 3)
        port.call(ModelRole.LIGHTWEIGHT, request, step = 4)
        port.call(ModelRole.VERSATILE, request, step = 4)

        // The first request had too few tokens and the second came before step 3; the versatile model keeps the mode.
        assertEquals(listOf(true, true, true, false, true), sent.map { it.responsesExplicit })
    }
}
