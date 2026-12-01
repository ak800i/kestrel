package dev.kestrel.app.agent

import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.providers.catalog.AuthMethod
import dev.kestrel.providers.catalog.CatalogLoader
import dev.kestrel.providers.client.PlanLimits
import dev.kestrel.providers.client.ProfileClient
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.profiles.ProvidersSetting
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Which client a round's model choice takes (spec 22.2.6; plan 8B), as `AppModels.port` wires it. */
class AppModelsTest {
    private val catalog = CatalogLoader.load(
        """{"schema": 1, "openclawCommit": "e6113549fe8800b4c736c5e8a131b47f2e015143", "providers": [
             {"id": "acme", "plugin": "acme", "label": "Acme", "style": "RESPONSES", "baseUrl": "https://api.acme.test/v1", "hosts": ["api.acme.test"],
              "authChoices": [{"choiceId": "acme-key", "method": "api-key", "label": "Key"}],
              "models": [{"id": "a", "name": "Acme A"}, {"id": "b", "name": "Acme B"}]}]}""",
        """{"schema": 1, "excludeProviders": [], "excludeAuthChoices": [],
            "choices": [{"provider": "acme", "choiceId": "acme-key", "method": "API_KEY"}],
            "providers": [], "localServers": [], "models": [], "freeModels": [],
            "unknownPrice": {"input": 5.0, "output": 25.0},
            "copilot": {"pricesCopiedOn": "2026-11-17", "pricesSource": "https://docs.github.com/", "models": [], "lightweight": [], "versatile": [],
                        "runtimeHeaders": {}, "ideHeaders": {}}}""",
    )
    private val main = profile("main")
    private val other = profile("other", versatile = ProfileModel("b", images = true))
    private val setting = ProvidersSetting(profiles = listOf(main, other), defaultProfileId = "main")
    private val clients = listOf(main, other).associate { it.id to client(it) }

    private fun profile(id: String, versatile: ProfileModel = ProfileModel("b")) =
        Profile(id, "Profile $id", "acme", "acme-key", AuthMethod.API_KEY, "key-$id", lightweight = ProfileModel("a"), versatile = versatile)

    private fun client(profile: Profile) = ProfileClient(
        profile, catalog, MutableStateFlow(setting), { _, _ -> error("no request is sent") }, { error("no request is sent") }, { true },
        spend = { _, _, _, _ -> }, limits = NoLimits,
    )

    private fun select(choice: ModelChoice) =
        AppModels.select(choice, (choice as? ModelChoice.Pinned)?.let { PinnedModels.pinned(it, setting, catalog, emptyList()) }, clients::get) { clients["main"] }

    // A usable pin takes its own profile's client, which applies the pin's roles, never the default profile's.
    @Test
    fun aUsablePinTakesItsOwnProfilesClientWithBothRolesHoldingItsModel() {
        val selected = select(ModelChoice.Pinned("other", "b"))!!

        assertEquals(RunChoice.PINNED, selected.choice)
        assertEquals("other", selected.client.profile.id)
        assertNotSame(clients["other"], selected.client)
        assertEquals(ProfileModel("b", images = true) to ProfileModel("b", images = true), selected.profile.lightweight to selected.profile.versatile)
        assertEquals(selected.profile, selected.roles(other))
    }

    // A pin that can no longer be used, and Auto, take the default profile's client as it is.
    @Test
    fun aStalePinFallsBackToTheDefaultClientAndAutoTakesIt() {
        val stale = select(ModelChoice.Pinned("deleted", "a"))!!
        val auto = select(ModelChoice.Auto)!!

        assertEquals(RunChoice.FELL_BACK, stale.choice)
        assertEquals(RunChoice.AUTO, auto.choice)
        assertSame(clients["main"], stale.client)
        assertSame(clients["main"], auto.client)
        assertEquals(main, auto.profile)
        assertEquals(main, auto.roles(main))
        assertNull(AppModels.select(ModelChoice.Auto, null, clients::get) { null })
    }

    // One rule for the run's choice in release and debug builds (review M1 of plan 8B): a usable pin whose profile has no
    // client now falls back, also by the choice that an installed model takes (`runChoice`).
    @Test
    fun aPinWhoseProfileHasNoClientFallsBackByTheOneRuleOfBothPaths() {
        val pin = ModelChoice.Pinned("other", "b")
        val pinned = PinnedModels.pinned(pin, setting, catalog, emptyList())
        val noClient: (String) -> ProfileClient? = { null }

        assertEquals(RunChoice.FELL_BACK, AppModels.resolve(pin, pinned, noClient).choice)
        assertEquals(RunChoice.FELL_BACK, AppModels.select(pin, pinned, noClient) { clients["main"] }!!.choice)
        assertEquals(RunChoice.PINNED, AppModels.resolve(pin, pinned, clients::get).choice)
        assertEquals(RunChoice.AUTO, AppModels.resolve(ModelChoice.Auto, null, clients::get).choice)
    }

    private object NoLimits : PlanLimits {
        override fun reached(profileId: String) = Unit

        override fun cleared(profileId: String) = Unit
    }
}
