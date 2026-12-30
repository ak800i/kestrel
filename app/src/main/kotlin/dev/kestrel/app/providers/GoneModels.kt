package dev.kestrel.app.providers

import dev.kestrel.providers.catalog.Catalog
import dev.kestrel.providers.catalog.CatalogLoader
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.client.ModelEntries
import dev.kestrel.providers.client.OfferedModels
import dev.kestrel.providers.discovery.ModelList
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProvidersSetting
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * A model [id], called [name], that [provider] refused as one that it does not have (spec 10.6), chosen for [role] in the
 * profile [profileId], and the model that Kestrel suggests in its place. toString prints no name, because a local server's
 * may be the owner's own.
 */
internal data class GoneModel(
    val profileId: String,
    val provider: String,
    val role: ModelRole,
    val id: String,
    val name: String,
    val replacement: ModelEntry?,
) {
    override fun toString(): String = "GoneModel(role=$role, replacement=${replacement != null})"
}

/**
 * The models that a provider said it does not have (spec 10.6), kept as marks in the profiles' [lists], so that the profile's
 * page, the pickers and the conversation screen agree. Kestrel never changes the chosen model by itself.
 */
internal class GoneModels(private val catalog: () -> Catalog, private val lists: ModelLists, private val stored: Flow<ProvidersSetting?>) {
    /** The default profile's refused models, which the conversation screen offers to replace. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val ofDefault: Flow<List<GoneModel>> = stored.filterNotNull().map { it.defaultProfile }.distinctUntilChanged().flatMapLatest { profile ->
        if (profile == null) {
            flowOf(emptyList())
        } else {
            lists.observe(profile.id).map { list -> ModelRole.entries.filter { role -> list.models.any { it.refused && it.id == profile.model(role).id } }.map { of(profile, it, list) } }
        }
    }.distinctUntilChanged()

    /**
     * The provider refused [profile]'s model for [role]: it is marked, and the result says what to use instead. Null for a
     * Copilot row that an older Kestrel stored without its route, whose failure says nothing about the model.
     */
    suspend fun refused(profile: Profile, role: ModelRole): GoneModel? {
        val id = profile.model(role).id
        val before = lists.stored(profile.id)
        val row = before.models.firstOrNull { it.id == id }
        if (profile.providerId == CatalogLoader.COPILOT && row != null && row.copilotPath == null && !row.refused) return null
        lists.mark(profile.id, id, of(profile, role, before).name, refused = true)
        return of(profile, role, lists.stored(profile.id))
    }

    /** The model [modelId], which was marked, answered after all, as after a provider's outage. */
    suspend fun answered(profileId: String, modelId: String) = lists.mark(profileId, modelId, modelId, refused = false)

    private fun of(profile: Profile, role: ModelRole, list: ModelList): GoneModel {
        val provider = catalog().provider(profile.providerId)
        val id = profile.model(role).id
        val rows = OfferedModels.rows(catalog(), profile.providerId, profile.choiceId, list.models)
        val name = ModelEntries.entryFor(provider, id, list.models).name
        return GoneModel(profile.id, provider?.label ?: profile.providerId, role, id, name, OfferedModels.replacement(catalog(), profile.providerId, role, id, rows))
    }
}
