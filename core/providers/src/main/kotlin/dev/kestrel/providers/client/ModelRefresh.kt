package dev.kestrel.providers.client

import dev.kestrel.providers.catalog.Catalog
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.discovery.ModelList
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.providers.profiles.Profile

/**
 * The rows that a profile offers ([OfferedModels.rows]) and when its list was read, null for a list never read. A local
 * server's model names may be the owner's own, so toString prints only counts.
 */
data class ModelOffer(val rows: List<ModelEntry>, val refreshedAt: Long?) {
    override fun toString(): String = "ModelOffer(rows=${rows.size}, refreshedAt=$refreshedAt)"
}

/**
 * What "Refresh models" changed (spec 10.6): the new [offer], the rows that it [added], and the roles whose chosen model it
 * no longer offers ([notOffered]). The refresh never changes the chosen models; the page says which ones are gone.
 */
data class ModelRefresh(val offer: ModelOffer, val added: List<ModelEntry>, val notOffered: List<ModelRole>) {
    override fun toString(): String = "ModelRefresh(offer=$offer, added=${added.size}, notOffered=$notOffered)"

    companion object {
        fun of(catalog: Catalog, profile: Profile, before: ModelList, after: ModelList): ModelRefresh {
            val old = OfferedModels.rows(catalog, profile.providerId, profile.choiceId, before.models).map { it.id }.toSet()
            val rows = OfferedModels.rows(catalog, profile.providerId, profile.choiceId, after.models)
            val notOffered = ModelRole.entries.filter { OfferedModels.unavailable(profile.providerId, profile.model(it).id, rows) }
            return ModelRefresh(ModelOffer(rows, after.refreshedAt), rows.filter { it.id !in old }, notOffered)
        }
    }
}
