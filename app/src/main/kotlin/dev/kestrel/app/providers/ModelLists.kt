package dev.kestrel.app.providers

import dev.kestrel.app.SettingKeys
import dev.kestrel.app.providerModels
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.providers.catalog.CatalogLoader
import dev.kestrel.providers.copilot.CopilotModels
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.discovery.ModelList
import dev.kestrel.providers.profiles.Profile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * The profiles' model lists (design D13 of sub-project 4), kept in the setting `provider-models-<profile ID>`. [refresh] is
 * "Refresh models": the provider's list from [fetch], which leases its hosts, saved with its time. [current] is the list
 * that Kestrel uses: the stored one, except that a Copilot list that an older Kestrel saved without a field that its
 * requests or its history budget need ([CopilotModels.outdated]) is refreshed and saved by [refresh] at its first use, once
 * per process. A failed refresh is reported by [report], the stored list is used, and the next use tries again.
 */
internal class ModelLists(
    private val settings: SettingsStore,
    private val fetch: suspend (Profile) -> List<DiscoveredModel>,
    private val clock: () -> Long,
    private val report: (String, Throwable) -> Unit,
) {
    private val refreshes = Mutex()
    private val refreshed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The list as stored, which only the debug hooks read apart from [current]. */
    suspend fun stored(profileId: String): ModelList = settings.get(SettingKeys.providerModels(profileId))

    /** Saves the list that the add flow's check found for a new profile. */
    suspend fun save(profileId: String, models: List<DiscoveredModel>): ModelList =
        ModelList(models, clock()).also { settings.set(SettingKeys.providerModels(profileId), it) }

    /** Deleting a profile writes an empty list. */
    suspend fun clear(profileId: String) = settings.set(SettingKeys.providerModels(profileId), ModelList())

    /** The list as saved after a fetch; a failed fetch throws and keeps the stored list. */
    suspend fun refresh(profile: Profile): ModelList = refreshes.withLock { fetchAndSave(profile) }

    suspend fun current(profile: Profile): ModelList {
        val stored = stored(profile.id)
        if (!outdated(profile, stored)) return stored
        return try {
            // Uses that start together refresh once: the later ones find the first one's list.
            refreshes.withLock { if (profile.id !in refreshed) fetchAndSave(profile) }
            stored(profile.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Refreshing an older model list", e)
            stored
        }
    }

    fun observe(profileId: String): Flow<ModelList> = settings.observe(SettingKeys.providerModels(profileId))

    /**
     * Keeps in the profile's list whether the provider [refused] the model [modelId], called [name], also one that only the
     * catalog lists. The next refresh starts anew.
     */
    suspend fun mark(profileId: String, modelId: String, name: String, refused: Boolean) = refreshes.withLock {
        val list = stored(profileId)
        val known = list.models.any { it.id == modelId }
        val rows = list.models.map { if (it.id == modelId) it.copy(refused = refused) else it }
        val added = listOf(DiscoveredModel(modelId, name, refused = true)).takeIf { refused && !known }.orEmpty()
        settings.set(SettingKeys.providerModels(profileId), list.copy(models = rows + added))
    }

    private suspend fun fetchAndSave(profile: Profile): ModelList {
        val list = save(profile.id, fetch(profile))
        refreshed += profile.id
        return list
    }

    private fun outdated(profile: Profile, list: ModelList): Boolean =
        profile.providerId == CatalogLoader.COPILOT && profile.id !in refreshed && CopilotModels.outdated(list.models)
}
