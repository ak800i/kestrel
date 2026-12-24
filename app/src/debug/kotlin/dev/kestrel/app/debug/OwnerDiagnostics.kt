package dev.kestrel.app.debug

import dev.kestrel.app.SettingKeys
import dev.kestrel.app.customization.LegacyKeys
import dev.kestrel.customization.conversion.ConversionState
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.serialization.json.Json

/**
 * The debug hooks' diagnostics of a context's state (plan 8E; review round 2): every read of a setting is strict
 * ([SettingsStore.read]), because `SettingsStore.get` deletes a row that fails its check, and a diagnostic must never
 * change what it looks at, least of all the old memory keys before their conversion. A row that fails its check stays byte
 * for byte, and the answer names it `unreadable`, apart from an absent one. `owner-check`'s hashes and `conversion-state`
 * read through it, also in the builds that read the owner's state before his conversions (plans 8E and 8F).
 */
internal object OwnerDiagnostics {
    suspend fun ownerConversion(store: CustomizationStore, settings: SettingsStore): String = conversionState(store, settings, canaries = null)

    // The keys of the owner's settings that owner-check's memory= hashes (plan 8F): the four old memory keys, which only the
    // conversion moves and deletes, and the contacts that recent tasks found; the store's hash covers every approved item,
    // the memory's, skills' and routines' among them.
    private val MEMORY_KEYS = listOf(LegacyKeys.FACTS, LegacyKeys.ROUTE_NOTES, LegacyKeys.ROUTINES, LegacyKeys.SIGNATURES, SettingKeys.FOUND_CONTACTS)

    /**
     * `conversion-state`'s answer for [store] and [settings], one context's: counts and fixed words only, and the canary
     * routines that the context's store holds, by their fixed shape ([OwnerCanaries.routinesIn], plan 8F).
     */
    suspend fun conversionState(store: CustomizationStore, settings: SettingsStore): String =
        conversionState(store, settings, OwnerCanaries.routinesIn(store))

    private suspend fun conversionState(store: CustomizationStore, settings: SettingsStore, canaries: Int?): String = CustomizationHookAnswers.conversionState(
        settings.read(SettingKeys.CUSTOMIZATION_CONVERTED),
        ConversionState.of(store),
        LegacyCounts(settings.read(LegacyKeys.FACTS), settings.read(LegacyKeys.ROUTE_NOTES), settings.read(LegacyKeys.ROUTINES), settings.read(LegacyKeys.SIGNATURES)),
        canaries,
    )

    /** `owner-check`'s parts of the memory's settings, each by [encoded], for its `memory=` hash. */
    suspend fun memory(settings: SettingsStore): List<String> = MEMORY_KEYS.map { encoded(settings, it) }

    /** A setting's stored form for a hash, by its name: its JSON (the default's when absent, as before), or `unreadable`. */
    suspend fun encoded(settings: SettingsStore, key: SettingKey<*>): String {
        @Suppress("UNCHECKED_CAST")
        val typed = key as SettingKey<Any?>
        return typed.name + "=" + when (val read = settings.read(typed)) {
            StoredSetting.Absent -> Json.encodeToString(typed.serializer, typed.default)
            is StoredSetting.Unreadable -> CustomizationHookAnswers.UNREADABLE
            is StoredSetting.Value -> Json.encodeToString(typed.serializer, read.value)
        }
    }
}
