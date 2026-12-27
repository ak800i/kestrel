package dev.kestrel.app.agent

import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.providers.catalog.AuthMethod
import dev.kestrel.providers.catalog.CatalogLoader
import dev.kestrel.providers.cost.Price
import dev.kestrel.providers.cost.PriceChoice
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.profiles.ProvidersSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The models that a conversation may pin (spec 22.2.6; plan 8B), one rule for the picker and each round. */
class PinnedModelsTest {
    private val catalog = CatalogLoader.load(
        """{"schema": 1, "openclawCommit": "e6113549fe8800b4c736c5e8a131b47f2e015143", "providers": [
             {"id": "acme", "plugin": "acme", "label": "Acme", "style": "RESPONSES", "baseUrl": "https://api.acme.test/v1", "hosts": ["api.acme.test"],
              "authChoices": [{"choiceId": "acme-key", "method": "api-key", "label": "Key"}],
              "models": [{"id": "a", "name": "Acme A"}, {"id": "b", "name": "Acme B"}, {"id": "c", "name": "Acme C", "compat": {"supportsTools": false}}]}]}""",
        """{"schema": 1, "excludeProviders": [], "excludeAuthChoices": [],
            "choices": [{"provider": "acme", "choiceId": "acme-key", "method": "API_KEY"}],
            "providers": [], "localServers": [], "models": [], "freeModels": [],
            "unknownPrice": {"input": 5.0, "output": 25.0},
            "copilot": {"pricesCopiedOn": "2026-11-17", "pricesSource": "https://docs.github.com/", "models": [], "lightweight": [], "versatile": [],
                        "runtimeHeaders": {}, "ideHeaders": {}}}""",
    )

    private fun profile(id: String, providerId: String = "acme", light: ProfileModel = ProfileModel("a"), versatile: ProfileModel = ProfileModel("b")) =
        Profile(id, "Profile $id", providerId, "acme-key", AuthMethod.API_KEY, "key-$id", lightweight = light, versatile = versatile)

    // A model whose tools are not native, by the catalog or by the owner's "Use JSON actions" on its role, is not offered.
    @Test
    fun aProfilesModelsAreTheOfferedOnesThatTakeToolCalls() {
        assertEquals(listOf("a", "b"), PinnedModels.models(profile("p1"), catalog, emptyList()).map { it.id })
        val jsonB = profile("p2", versatile = ProfileModel("b", jsonActions = true))
        assertEquals(listOf("a"), PinnedModels.models(jsonB, catalog, emptyList()).map { it.id })
    }

    private val price = PriceChoice(Price(0.1, 0.5), known = true)

    // The picker lists the profiles that can be used now, the default first, each with its models by their names.
    @Test
    fun thePickerListsTheUsableProfilesWithTheirModelsAndTheDefaultFirst() {
        val setting = ProvidersSetting(profiles = listOf(profile("p1"), profile("gone", providerId = "gone"), profile("p2")), defaultProfileId = "p2")

        val choices = PinnedModels.choices(setting, catalog, { _, _ -> price }) { emptyList() }

        assertEquals(listOf("p2", "p1"), choices.map { it.profileId })
        assertEquals(
            listOf(ModelChoice.Pinned("p2", "a") to "Acme A", ModelChoice.Pinned("p2", "b") to "Acme B"),
            choices.first().models.map { it.choice to it.name },
        )
        assertTrue(choices.flatMap { it.models }.all { it.price == price })
        assertTrue(PinnedModels.choices(null, catalog, { _, _ -> price }) { emptyList() }.isEmpty())
    }

    // A pin's profile has both roles holding its model, with the owner's switches when one of the profile's roles is it.
    @Test
    fun aPinResolvesToItsProfileWithBothRolesHoldingItsModelAndTheOwnersSwitches() {
        val owners = ProfileModel("b", images = true)
        val setting = ProvidersSetting(profiles = listOf(profile("p1", versatile = owners)), defaultProfileId = "p1")

        val versatile = PinnedModels.pinned(ModelChoice.Pinned("p1", "b"), setting, catalog, emptyList())!!
        val light = PinnedModels.pinned(ModelChoice.Pinned("p1", "a"), setting, catalog, emptyList())!!

        assertEquals(owners to owners, versatile.lightweight to versatile.versatile)
        assertEquals(ProfileModel("a") to ProfileModel("a"), light.lightweight to light.versatile)
        assertEquals("p1", light.id)
    }

    // Spec 22.2.6: a pin whose profile was deleted or can no longer be used, or whose model no longer takes tool calls or is
    // no longer offered, resolves to nothing, and its round falls back to Auto.
    @Test
    fun aPinThatCanNoLongerBeUsedResolvesToNothing() {
        val setting = ProvidersSetting(profiles = listOf(profile("p1"), profile("gone", providerId = "gone")), defaultProfileId = "p1")

        assertNull(PinnedModels.pinned(ModelChoice.Pinned("deleted", "a"), setting, catalog, emptyList()))
        assertNull(PinnedModels.pinned(ModelChoice.Pinned("gone", "a"), setting, catalog, emptyList()))
        assertNull(PinnedModels.pinned(ModelChoice.Pinned("p1", "c"), setting, catalog, emptyList()))
        assertNull(PinnedModels.pinned(ModelChoice.Pinned("p1", "z"), setting, catalog, emptyList()))
        assertNull(PinnedModels.pinned(ModelChoice.Pinned("p1", "a"), null, catalog, emptyList()))
    }

    // Spec 22.2.6: the roles' rewrite follows the profile as it is stored now, with the owner's switches of the pinned
    // model, and the run's two models are the pinned one.
    @Test
    fun aPinsRolesHoldItsModelAndTheRunNamesItForBothRoles() {
        val stored = profile("p1", versatile = ProfileModel("b", images = true))

        val pinned = PinnedModels.roles("b")(stored)
        val info = ModelInfos.of(pinned, catalog.provider("acme"), emptyList())

        assertEquals(ProfileModel("b", images = true) to ProfileModel("b", images = true), pinned.lightweight to pinned.versatile)
        assertEquals("b" to "b", info.lightweight.id to info.versatile.id)
        assertEquals(ProfileModel("c") to ProfileModel("c"), PinnedModels.roles("c")(stored).let { it.lightweight to it.versatile })
    }
}
