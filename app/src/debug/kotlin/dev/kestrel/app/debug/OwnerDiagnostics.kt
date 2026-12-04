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
    // The keys that hold the owner's memory outside the store from plan 8E on, in owner-check's order; the store's hash
    // covers every approved item, the memory's among them. Their names are 1.1.0's, so the hash of an unchanged state stays.
    private val MEMORY_KEYS = listOf(
        LegacyKeys.ROUTINES, LegacyKeys.SIGNATURES, SettingKeys.FOUND_CONTACTS, SettingKeys.SCREENSHOT_APPROVALS,
        SettingKeys.CUSTOMIZATION_CONVERTED,
    )

    /**
     * `conversion-state`'s answer for [store] and [settings], one context's: counts and fixed words only, and the canary
     * routines that the context holds, by their fixed shape ([OwnerCanaries.routinesIn]), from the same strict read of the
     * routines' key.
     */
    suspend fun conversionState(store: CustomizationStore, settings: SettingsStore): String {
        val routines = settings.read(LegacyKeys.ROUTINES)
        return CustomizationHookAnswers.conversionState(
            settings.read(SettingKeys.CUSTOMIZATION_CONVERTED),
            ConversionState.of(store),
            LegacyCounts(settings.read(LegacyKeys.FACTS), settings.read(LegacyKeys.ROUTE_NOTES), routines, settings.read(LegacyKeys.SIGNATURES)),
            OwnerCanaries.routinesIn(store, routines),
        )
    }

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
