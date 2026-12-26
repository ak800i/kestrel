package dev.kestrel.app.settings

import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.providers.BundledCatalog
import dev.kestrel.app.providers.CheckResult
import dev.kestrel.app.providers.SignInState
import dev.kestrel.providers.catalog.Catalog
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.client.ModelDefaults
import dev.kestrel.providers.client.ModelOffer
import dev.kestrel.providers.client.ModelRefresh
import dev.kestrel.providers.client.OfferedModels
import dev.kestrel.providers.copilot.CopilotQuota
import dev.kestrel.providers.cost.PriceChoice
import dev.kestrel.providers.cost.PriceTable
import dev.kestrel.providers.cost.Spending
import dev.kestrel.providers.credentials.Credential
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.discovery.ModelList
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.profiles.HistoryBudgetChoice
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.profiles.ProvidersSetting
import dev.kestrel.providers.signin.SignInResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * The page's data in memory, for the page's tests on a device and on Robolectric; the catalog is the app's own, read
 * from its assets. As ProviderGraph does, a profile's "Sign in again" carries the profile's ID, and leaving the add flow
 * ends only the add flow's sign-in. The model lists are one stored list for every profile ([stored]) and what the provider
 * answers to a refresh ([providerList] or [refreshError]), merged with the catalog by the app's own rules.
 */
internal class FakeProviderData : ProviderData {
    override val catalog: Catalog = BundledCatalog.read(InstrumentationRegistry.getInstrumentation().targetContext)
    override val setting = MutableStateFlow(ProvidersSetting())
    override val spending = MutableStateFlow(Spending())
    override val signIn = MutableStateFlow<SignInState>(SignInState.Idle)
    override val browserPage = MutableStateFlow<String?>(null)
    override val planLimitReached = MutableStateFlow(emptySet<String>())
    var onSignIn: (consent: Boolean) -> Unit = {}

    /** When set, each save waits for it, as a save that is still writing. */
    var saveGate: CompletableDeferred<Unit>? = null
    var saving = 0
    var modelsError: ProviderError? = null
    var stored = ModelList()
    var providerList: List<DiscoveredModel> = emptyList()
    var refreshError: ProviderError? = null

    /** When set, each refresh waits for it, as a request that is still running. */
    var refreshGate: CompletableDeferred<Unit>? = null
    val saved = mutableListOf<Pair<Profile, Credential?>>()
    val defaults = mutableListOf<String>()
    val replaced = mutableListOf<Pair<String, Credential>>()
    val deleted = mutableListOf<String>()
    val switches = mutableListOf<Pair<String, Boolean>>()
    val models = mutableListOf<Triple<String, ModelRole, ProfileModel>>()
    private val keys = mutableMapOf<String, Credential.ApiKey>()
    private val prices by lazy { PriceTable(catalog) }

    override fun pageOpened() {
        browserPage.value = null
    }

    override fun reopenPage() = Unit

    override suspend fun signInAgain(profileId: String) {
        val profile = setting.value.profiles.first { it.id == profileId }
        startSignIn(profile.providerId, profile.choiceId, null, consent = false, newRegistration = false, profileId = profileId)
    }

    override fun startSignIn(providerId: String, choiceId: String, tenant: String?, consent: Boolean, newRegistration: Boolean, profileId: String?) {
        signIn.value = SignInState.Waiting(providerId, choiceId, profileId = profileId)
        onSignIn(consent)
    }

    override fun cancelSignIn() {
        signIn.value = SignInState.Idle
    }

    override fun leaveAddFlow() {
        if (signIn.value.profileId == null) cancelSignIn()
    }

    override fun localNetworkAllowed(host: String) = true

    override suspend fun check(draft: Profile, credential: Credential?): CheckResult {
        val row = ModelEntry("llama-test", "Llama test")
        return CheckResult(draft, listOf(row), listOf(DiscoveredModel(row.id, row.name)), ModelDefaults(row.id, row.id))
    }

    override suspend fun save(draft: Profile, credential: Credential?, discovered: List<DiscoveredModel>, makeDefault: Boolean): Profile {
        saving++
        saveGate?.await()
        val profile = draft.copy(credentialId = credential?.let { "test-${draft.id}" })
        saved += profile to credential
        (credential as? Credential.ApiKey)?.let { keys[profile.id] = it }
        val current = setting.value
        setting.value = current.copy(profiles = current.profiles + profile, defaultProfileId = current.defaultProfileId ?: profile.id)
        return profile
    }

    override suspend fun delete(profileId: String): Boolean {
        deleted += profileId
        setting.value = setting.value.copy(profiles = setting.value.profiles.filterNot { it.id == profileId })
        return true
    }

    override suspend fun setDefault(profileId: String) {
        defaults += profileId
        setting.value = setting.value.copy(defaultProfileId = profileId)
    }

    override suspend fun rename(profileId: String, name: String) = Unit

    override suspend fun setModel(profileId: String, role: ModelRole, model: ProfileModel) {
        models += Triple(profileId, role, model)
        val change = { profile: Profile -> if (role == ModelRole.LIGHTWEIGHT) profile.copy(lightweight = model) else profile.copy(versatile = model) }
        setting.value = setting.value.copy(profiles = setting.value.profiles.map { if (it.id == profileId) change(it) else it })
    }

    override suspend fun setHistoryBudget(profileId: String, choice: HistoryBudgetChoice) {
        setting.value = setting.value.copy(profiles = setting.value.profiles.map { if (it.id == profileId) it.copy(historyBudget = choice) else it })
    }

    // The fake's lists report no window, so neither model reports one.
    override suspend fun windows(profileId: String): ModelWindows = ModelWindows(ModelWindow(null), ModelWindow(null), localOllama = false)

    override suspend fun setSwitch(identity: String, on: Boolean) {
        switches += identity to on
    }

    override suspend fun replaceCredential(profileId: String, result: SignInResult) {
        replaced += profileId to result.credential
        (result.credential as? Credential.ApiKey)?.let { keys[profileId] = it }
    }

    override suspend fun maskedKey(profileId: String): String? = keys[profileId]?.let { "…" + it.key.takeLast(4) }

    override suspend fun models(profileId: String): ModelOffer {
        modelsError?.let { throw ProviderException(it) }
        val profile = setting.value.profiles.first { it.id == profileId }
        return ModelOffer(OfferedModels.rows(catalog, profile.providerId, profile.choiceId, stored.models), stored.refreshedAt)
    }

    override suspend fun refreshModels(profileId: String): ModelRefresh {
        refreshGate?.await()
        refreshError?.let { throw ProviderException(it) }
        val profile = setting.value.profiles.first { it.id == profileId }
        val before = stored
        stored = ModelList(providerList, (before.refreshedAt ?: 0L) + 1)
        return ModelRefresh.of(catalog, profile, before, stored)
    }

    override suspend fun allowance(profileId: String): List<CopilotQuota> = emptyList()

    override fun price(profile: Profile, modelId: String): PriceChoice = prices.priceFor(profile, modelId, null, LocalDate.now(ZoneOffset.UTC))
}
