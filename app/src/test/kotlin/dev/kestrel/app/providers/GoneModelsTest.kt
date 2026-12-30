package dev.kestrel.app.providers

import dev.kestrel.app.SettingKeys
import dev.kestrel.app.agent.MemorySettings
import dev.kestrel.app.providerModels
import dev.kestrel.providers.catalog.AuthMethod
import dev.kestrel.providers.catalog.CatalogLoader
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.discovery.ModelList
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.profiles.ProvidersSetting
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A model that its provider says it does not have (spec 10.6): kept, suggested against, and taken back when it answers. */
class GoneModelsTest {
    private val catalog = CatalogLoader.load(
        """{"schema": 1, "openclawCommit": "e6113549fe8800b4c736c5e8a131b47f2e015143", "providers": [
             {"id": "acme", "plugin": "acme", "label": "Acme", "style": "RESPONSES", "baseUrl": "https://api.acme.test/v1", "hosts": ["api.acme.test"],
              "authChoices": [{"choiceId": "acme-key", "method": "api-key", "label": "Key"}], "models": []}]}""",
        """{"schema": 1, "excludeProviders": [], "excludeAuthChoices": [],
            "choices": [{"provider": "acme", "choiceId": "acme-key", "method": "API_KEY"}],
            "providers": [], "localServers": [], "models": [], "freeModels": [],
            "unknownPrice": {"input": 5.0, "output": 25.0},
            "copilot": {"pricesCopiedOn": "2026-11-17", "pricesSource": "https://docs.github.com/", "models": [], "lightweight": [], "versatile": [],
                        "runtimeHeaders": {}, "ideHeaders": {}}}""",
    )
    private val profile = Profile(
        "p1", "Mine", "acme", "acme-key", AuthMethod.API_KEY, null, lightweight = ProfileModel("bolt-1"), versatile = ProfileModel("anvil-1"),
    )
    private val fresh = listOf(
        DiscoveredModel("bolt-1", "Bolt 1", tools = true), DiscoveredModel("bolt-2", "Bolt 2", tools = true), DiscoveredModel("anvil-1", "Anvil 1", tools = true),
    )
    private val settings = MemorySettings.store()
    private val lists = ModelLists(settings, { fresh }, { 2L }) { _, _ -> }
    private val gone = GoneModels({ catalog }, lists, flowOf(ProvidersSetting(listOf(profile), profile.id)))

    private suspend fun shown() = gone.ofDefault.first().map { Triple(it.role, it.name, it.replacement?.name) }

    @Test
    fun aRefusedModelIsSuggestedAgainstUntilANewListOrAnAnswer() = runTest {
        settings.set(SettingKeys.providerModels("p1"), ModelList(fresh, 1L))
        assertEquals(emptyList<Any>(), shown())

        val refused = checkNotNull(gone.refused(profile, ModelRole.LIGHTWEIGHT))
        assertEquals("Acme doesn't offer Bolt 1 any more. Open Kestrel to use Bolt 2 instead, or choose another model.", ProviderTexts.gone(refused))
        assertEquals(listOf(Triple(ModelRole.LIGHTWEIGHT, "Bolt 1", "Bolt 2")), shown())

        lists.refresh(profile)
        assertEquals("a new list starts anew", emptyList<Any>(), shown())

        gone.refused(profile, ModelRole.VERSATILE)
        assertEquals(1, shown().size)
        gone.answered("p1", "anvil-1")
        assertEquals(emptyList<Any>(), shown())
        assertEquals(fresh, lists.stored("p1").models)
    }

    @Test
    fun aModelThatTheListLacksIsKeptToo() = runTest {
        settings.set(SettingKeys.providerModels("p1"), ModelList(fresh.drop(1), 1L))

        gone.refused(profile, ModelRole.LIGHTWEIGHT)

        assertEquals(listOf(Triple(ModelRole.LIGHTWEIGHT, "bolt-1", "Bolt 2")), shown())
    }

    // A Copilot list that an older Kestrel stored has no routes, so that its models fail although they exist.
    @Test
    fun aCopilotRowWithoutItsRouteSaysNothingAboutTheModel() = runTest {
        settings.set(SettingKeys.providerModels("p1"), ModelList(fresh, 1L))

        assertNull(gone.refused(profile.copy(providerId = CatalogLoader.COPILOT), ModelRole.LIGHTWEIGHT))
        assertEquals(fresh, lists.stored("p1").models)
    }
}
