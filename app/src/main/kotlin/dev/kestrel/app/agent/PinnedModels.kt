package dev.kestrel.app.agent

import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.providers.catalog.Catalog
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.catalog.ToolMode
import dev.kestrel.providers.client.ModelEntries
import dev.kestrel.providers.client.OfferedModels
import dev.kestrel.providers.cost.PriceChoice
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.profiles.ProvidersSetting

/**
 * A model that the conversation screen's picker offers (spec 22.2.6; plan 8B): its [entry] and the [price] that Kestrel
 * counts for it, whose hints the picker shows as the profile page's does. toString prints no name.
 */
internal data class PickerModel(val choice: ModelChoice.Pinned, val entry: ModelEntry, val price: PriceChoice) {
    val name: String get() = entry.name

    override fun toString(): String = "PickerModel($choice, nameLength=${name.length})"
}

/** A profile in the picker, by the owner's name for it, with its models that take tool calls. toString prints no name. */
internal data class PickerProfile(val profileId: String, val name: String, val models: List<PickerModel>) {
    override fun toString(): String = "PickerProfile(profileId=$profileId, models=${models.size})"
}

/**
 * The models that a conversation may pin (spec 22.2.6; plan 8B): one rule for the picker and for each round. A model may
 * be pinned when its profile can be used now and offers it with tool calls, as the profile page offers it
 * (`OfferedModels`), with the owner's own switches of that model when one of the profile's roles is it
 * (`ModelEntries.withOwnerChoices`, as every request decides). A pin resolves to its profile with both roles holding the
 * pinned model, so that the round's requests all name it and its escalation never leaves it.
 */
internal object PinnedModels {
    /** [profile]'s model [modelId]: the owner's switches of a role that is that model, else the model alone. */
    fun profileModel(profile: Profile, modelId: String): ProfileModel =
        listOf(profile.lightweight, profile.versatile).firstOrNull { it.id == modelId } ?: ProfileModel(modelId)

    /**
     * The rewrite of a profile whose two roles then hold model [modelId], with the owner's switches of that model when one
     * of the profile's roles is it; `ProfileClient` applies it to the profile as stored at each call.
     */
    fun roles(modelId: String): (Profile) -> Profile = { profile ->
        val model = profileModel(profile, modelId)
        profile.copy(lightweight = model, versatile = model)
    }

    /** [profile]'s models that take tool calls, in the order in which its page offers them; [discovered] is its last list. */
    fun models(profile: Profile, catalog: Catalog, discovered: List<DiscoveredModel>): List<ModelEntry> =
        OfferedModels.rows(catalog, profile.providerId, profile.choiceId, discovered)
            .filter { ModelEntries.withOwnerChoices(it, profileModel(profile, it.id)).toolMode == ToolMode.NATIVE }

    /**
     * The picker's profiles: each that can be used now and offers a model that takes tool calls, the default first, with
     * each model's [price].
     */
    fun choices(
        setting: ProvidersSetting?,
        catalog: Catalog,
        price: (Profile, ModelEntry) -> PriceChoice,
        discovered: (String) -> List<DiscoveredModel>,
    ): List<PickerProfile> {
        setting ?: return emptyList()
        return setting.profiles
            .filter { setting.usable(it, catalog) }
            .sortedByDescending { it.id == setting.defaultProfileId }
            .map { profile ->
                val models = models(profile, catalog, discovered(profile.id))
                PickerProfile(profile.id, profile.name, models.map { PickerModel(ModelChoice.Pinned(profile.id, it.id), it, price(profile, it)) })
            }
            .filter { it.models.isNotEmpty() }
    }

    /**
     * [pin]'s profile with both roles holding its model, or null when the pin can no longer be used: its profile was
     * deleted or cannot be used now, or no longer offers the model with tool calls. [discovered] is that profile's last list.
     */
    fun pinned(pin: ModelChoice.Pinned, setting: ProvidersSetting?, catalog: Catalog, discovered: List<DiscoveredModel>): Profile? {
        val profile = setting?.profiles?.firstOrNull { it.id == pin.profileId } ?: return null
        if (!setting.usable(profile, catalog) || models(profile, catalog, discovered).none { it.id == pin.modelId }) return null
        return roles(pin.modelId)(profile)
    }
}
