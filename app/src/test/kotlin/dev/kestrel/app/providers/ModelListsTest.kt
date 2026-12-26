package dev.kestrel.app.providers

import dev.kestrel.agent.loop.HistoryBudget
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.agent.MemorySettings
import dev.kestrel.app.agent.ModelInfos
import dev.kestrel.app.providerModels
import dev.kestrel.app.settings.HistoryBudgetField
import dev.kestrel.app.settings.ModelWindow
import dev.kestrel.app.settings.ModelWindows
import dev.kestrel.providers.catalog.AuthMethod
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.discovery.ModelList
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Plan 9A's fix round, finding 1: a Copilot list that an older Kestrel stored lacks a field that the agent's budget or the
// request's route needs; its first use refreshes and saves it once, by the path of "Refresh models".
class ModelListsTest {
    private val copilot = Profile(
        "p1", "Copilot", "github-copilot", "github-copilot", AuthMethod.DEVICE_CODE, "c1",
        lightweight = ProfileModel("gpt-6-luna"), versatile = ProfileModel("gpt-6-luna"),
    )
    private val fresh = listOf(
        DiscoveredModel("gpt-6-luna", "GPT-6 Luna", contextWindow = 400_000, maxTokens = 128_000, promptLimit = 272_000, copilotPath = "/responses"),
    )

    // The form in which release 1.2.1 stored a Copilot list: each row's route, but no prompt limit.
    private val storedBy121 = Json { ignoreUnknownKeys = true }.decodeFromString(
        ModelList.serializer(),
        """{"models":[{"id":"gpt-6-luna","name":"GPT-6 Luna","input":["TEXT"],"reasoning":false,"reasoningEfforts":null,""" +
            """"contextWindow":400000,"maxTokens":128000,"tools":true,"streaming":true,"style":"RESPONSES","copilotPath":"/responses"}],"refreshedAt":1}""",
    )

    private val settings = MemorySettings.store()
    private val fetched = mutableListOf<String>()
    private val reported = mutableListOf<String>()
    private var answer: suspend () -> List<DiscoveredModel> = { fresh }
    private val lists = ModelLists(settings, { fetched += it.id; answer() }, { 2L }) { what, _ -> reported += what }

    private fun windows(models: List<DiscoveredModel>): ModelWindows {
        val info = ModelInfos.of(copilot, null, models)
        return ModelWindows(ModelWindow(info.lightweight.contextWindow, info.lightweight.promptLimit), ModelWindow(info.versatile.contextWindow, info.versatile.promptLimit), false)
    }

    @Test
    fun aListStoredBy121IsRefreshedAndSavedAtItsFirstUseSoThatAutomaticIsThePromptLimitAndThePageShowsIt() = runTest {
        settings.set(SettingKeys.providerModels(copilot.id), storedBy121)

        val used = lists.current(copilot).models
        val info = ModelInfos.of(copilot, null, used)

        assertEquals(272_000, HistoryBudget.automatic(info.lightweight.contextWindow, info.lightweight.promptLimit, info.localOllama))
        assertTrue(HistoryBudgetField.lines(windows(used)).first().contains("a request may hold up to 272,000 tokens"))
        assertEquals(ModelList(fresh, 2L), settings.get(SettingKeys.providerModels(copilot.id)))
        lists.current(copilot)
        assertEquals(listOf(copilot.id), fetched)
    }

    @Test
    fun aListStoredBeforeItsRoutesIsRefreshedAtItsFirstUse() = runTest {
        settings.set(SettingKeys.providerModels(copilot.id), ModelList(fresh.map { it.copy(copilotPath = null) }, 1L))

        assertEquals(fresh, lists.current(copilot).models)
        assertEquals(listOf(copilot.id), fetched)
    }

    @Test
    fun aCurrentListAndAnotherProvidersListAreNeverFetchedAgain() = runTest {
        settings.set(SettingKeys.providerModels(copilot.id), ModelList(fresh, 1L))
        val openai = copilot.copy(id = "p2", providerId = "openai", choiceId = "openai-api-key", method = AuthMethod.API_KEY)
        val unlimited = ModelList(listOf(DiscoveredModel("gpt-6-luna", "GPT-6 Luna", contextWindow = 400_000)), 1L)
        settings.set(SettingKeys.providerModels(openai.id), unlimited)

        assertEquals(ModelList(fresh, 1L), lists.current(copilot))
        assertEquals(unlimited, lists.current(openai))
        assertEquals(emptyList<String>(), fetched)
    }

    @Test
    fun aRefreshThatCopilotAnswersWithoutLimitsRunsOncePerProcess() = runTest {
        settings.set(SettingKeys.providerModels(copilot.id), storedBy121)
        answer = { storedBy121.models }

        lists.current(copilot)
        lists.current(copilot)

        assertEquals(listOf(copilot.id), fetched)
    }

    @Test
    fun aFailedRefreshKeepsTheStoredListAndTheNextUseTriesAgain() = runTest {
        settings.set(SettingKeys.providerModels(copilot.id), storedBy121)
        answer = { throw ProviderException(ProviderError.Unreachable) }

        assertEquals(storedBy121, lists.current(copilot))
        assertEquals(1, reported.size)
        answer = { fresh }
        assertEquals(fresh, lists.current(copilot).models)
        assertEquals(listOf(copilot.id, copilot.id), fetched)
    }

    // "Refresh models" on the profile page (plan 2026-12-26): a failure, such as no network, keeps the list that Kestrel
    // uses and reaches the page as the provider's error.
    @Test
    fun aRefreshThatFailsKeepsTheStoredListAndReportsTheError() = runTest {
        val stored = ModelList(fresh, 1L)
        settings.set(SettingKeys.providerModels(copilot.id), stored)
        answer = { throw ProviderException(ProviderError.Unreachable) }

        val error = runCatching { lists.refresh(copilot) }.exceptionOrNull()

        assertEquals(ProviderError.Unreachable, (error as? ProviderException)?.error)
        assertEquals(stored, settings.get(SettingKeys.providerModels(copilot.id)))
        assertEquals(stored, lists.current(copilot))
    }
}
