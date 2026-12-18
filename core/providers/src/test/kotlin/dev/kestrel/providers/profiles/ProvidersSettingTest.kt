package dev.kestrel.providers.profiles

import dev.kestrel.providers.catalog.AuthMethod
import dev.kestrel.providers.catalog.CatalogLoader
import dev.kestrel.providers.cost.Price
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProvidersSettingTest {
    private val catalog = CatalogLoader.load(
        """{"schema": 1, "openclawCommit": "e6113549fe8800b4c736c5e8a131b47f2e015143", "providers": [
             {"id": "acme", "plugin": "acme", "label": "Acme", "style": "RESPONSES", "baseUrl": "https://api.acme.test/v1", "hosts": ["api.acme.test"],
              "authChoices": [{"choiceId": "acme-key", "method": "api-key", "label": "Key"}, {"choiceId": "acme-borrowed", "method": "oauth", "label": "Sign in"},
                              {"choiceId": "acme-on", "method": "oauth", "label": "Sign in"}],
              "models": []}]}""",
        """{"schema": 1, "excludeProviders": [], "excludeAuthChoices": [],
            "choices": [{"provider": "acme", "choiceId": "acme-key", "method": "API_KEY"},
                        {"provider": "acme", "choiceId": "acme-borrowed", "method": "DEVICE_CODE", "borrowedIdentity": "acme-cli", "defaultOn": false},
                        {"provider": "acme", "choiceId": "acme-on", "method": "DEVICE_CODE", "borrowedIdentity": "acme-ide", "defaultOn": true}],
            "providers": [], "localServers": [], "models": [], "freeModels": [],
            "unknownPrice": {"input": 5.0, "output": 25.0},
            "copilot": {"pricesCopiedOn": "2026-11-17", "pricesSource": "https://docs.github.com/", "models": [], "lightweight": [], "versatile": [],
                        "runtimeHeaders": {}, "ideHeaders": {}}}""",
    )

    private fun profile(id: String, choice: String) =
        Profile(id, "Name of $id", "acme", choice, AuthMethod.DEVICE_CODE, "cred-$id", lightweight = ProfileModel("a"), versatile = ProfileModel("b"))

    @Test
    fun aSwitchFollowsTheOwnersChoiceElseTheChoicesDefault() {
        val setting = ProvidersSetting()

        assertFalse(setting.switchedOn("acme-cli", catalog))
        assertTrue(setting.switchedOn("acme-ide", catalog))
        assertTrue(setting.copy(signInSwitches = mapOf("acme-cli" to true)).switchedOn("acme-cli", catalog))
        assertFalse(setting.copy(signInSwitches = mapOf("acme-ide" to false)).switchedOn("acme-ide", catalog))
    }

    @Test
    fun aProfileIsUsableUnlessItsBorrowedIdentityIsSwitchedOff() {
        val setting = ProvidersSetting(profiles = listOf(profile("p1", "acme-key"), profile("p2", "acme-borrowed")), defaultProfileId = "p2")

        assertTrue(setting.usable(setting.profiles[0], catalog))
        assertFalse(setting.usable(setting.profiles[1], catalog))
        assertEquals("p2", setting.defaultProfile?.id)
    }

    @Test
    fun aProfileWhoseChoiceOrProviderTheCatalogNoLongerHasIsNotUsableAndNeedsNoHosts() {
        val noChoice = profile("p1", "acme-removed")
        val noProvider = profile("p2", "acme-key").copy(providerId = "gone", discoveredHosts = listOf("api.gone.test"))
        val setting = ProvidersSetting(profiles = listOf(noChoice, noProvider))

        assertFalse(setting.known(noChoice, catalog))
        assertFalse(setting.usable(noChoice, catalog))
        assertFalse(setting.usable(noProvider, catalog))
        assertEquals(emptySet<String>(), ProfileHosts.hosts(noChoice, catalog))
        assertEquals(emptySet<String>(), ProfileHosts.hosts(noProvider, catalog))
        assertEquals(setOf("api.acme.test"), ProfileHosts.hosts(profile("p3", "acme-key"), catalog))
    }

    @Test
    fun theSettingSurvivesJsonAndPrintsNoNamesClientIdsOrAccounts() {
        val setting = ProvidersSetting(
            profiles = listOf(profile("p1", "acme-key").copy(lightweight = ProfileModel("secret-model", price = Price(1.0, 2.0)))),
            chatgptHostId = "urn:uuid:00000000-0000-4000-8000-000000000000",
            chatgptRegistration = ChatGptRegistration("oaiapp_secret", "secret-subject"),
        )

        val json = Json.encodeToString(ProvidersSetting.serializer(), setting)
        val printed = setting.toString() + setting.profiles.single().lightweight.toString()

        assertEquals(setting, Json.decodeFromString(ProvidersSetting.serializer(), json))
        assertFalse(printed, Regex("secret|Name of|urn:uuid").containsMatchIn(printed))
        assertEquals(
            "ProvidersSetting(profiles=[Profile(id=p1, provider=acme, historyBudget=automatic)], defaultProfileId=null, signInSwitches={}, chatgptHostId=set, " +
                "chatgptRegistration=ChatGptRegistration(clientIdLength=13, subject=set))",
            setting.toString(),
        )
    }

    // Plan 9A, Task 5B, behaviour 1: a profile stored by 1.2.1, which has no history budget, reads as Automatic; the owner's
    // number is stored with the profile and printed, as it is a setting and no data of his.
    @Test
    fun aProfileStoredWithoutAHistoryBudgetIsAutomaticAndAChosenNumberIsStoredWithIt() {
        val stored = Json.decodeFromString(ProvidersSetting.serializer(), STORED_BY_1_2_1)
        assertEquals(HistoryBudgetChoice.Automatic, stored.profiles.single().historyBudget)

        val chosen = stored.copy(profiles = listOf(stored.profiles.single().copy(historyBudget = HistoryBudgetChoice.Tokens(400_000))))
        val json = Json { encodeDefaults = true }.encodeToString(ProvidersSetting.serializer(), chosen)

        assertEquals(chosen, Json.decodeFromString(ProvidersSetting.serializer(), json))
        assertEquals(
            "ProvidersSetting(profiles=[Profile(id=p1, provider=acme, historyBudget=400000)], defaultProfileId=p1, signInSwitches={}, " +
                "chatgptHostId=none, chatgptRegistration=null)",
            chosen.toString(),
        )
    }

    @Test
    fun aProfileGivesTheModelOfEachRole() {
        val profile = profile("p1", "acme-key")

        assertEquals("a", profile.model(ModelRole.LIGHTWEIGHT).id)
        assertEquals("b", profile.model(ModelRole.VERSATILE).id)
    }

    private companion object {
        // The setting as 1.2.1 stored it (SettingsStore encodes the defaults), before profiles had a history budget.
        const val STORED_BY_1_2_1 =
            """{"profiles":[{"id":"p1","name":"Name of p1","providerId":"acme","choiceId":"acme-key","method":"API_KEY","credentialId":"cred-p1",""" +
                """"baseUrl":null,"region":null,"localServer":null,""" +
                """"lightweight":{"id":"a","style":null,"jsonActions":false,"price":null,"images":null,"tools":null},""" +
                """"versatile":{"id":"b","style":null,"jsonActions":false,"price":null,"images":null,"tools":null},""" +
                """"discoveredHosts":[],"signedInAt":null}],"defaultProfileId":"p1","signInSwitches":{},"chatgptHostId":null,"chatgptRegistration":null}"""
    }
}
