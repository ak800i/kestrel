package dev.kestrel.app.customization

import dev.kestrel.app.SettingKeys
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyMemory
import dev.kestrel.customization.conversion.LegacyRead
import dev.kestrel.customization.conversion.LegacyRouteNote
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsTables
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * 1.1.0's settings keys of the memory that plan 8E converts (spec 22.5.6), by the names and forms that 1.1.0 stored. Only
 * the conversion and the debug hooks' counts read them, strictly: nothing else names them once plan 8E's Task 13 has
 * removed the old memory.
 */
internal object LegacyKeys {
    val FACTS = SettingKey("memory-facts", ListSerializer(LegacyFact.serializer()), emptyList())
    val ROUTE_NOTES = SettingKey("route-notes", MapSerializer(String.serializer(), ListSerializer(LegacyRouteNote.serializer())), emptyMap())
}

/** The old memory and the markers of one database's settings, inside the conversion's transaction (spec 22.5.6; plan 8E). */
internal class SettingsLegacyMemory(private val settings: SettingsTables) : LegacyMemory {
    override fun converted(): LegacyRead<List<ConvertedDomain>> = legacy(settings.read(SettingKeys.CUSTOMIZATION_CONVERTED))

    override fun markConverted(domain: ConvertedDomain) {
        val earlier = (converted() as? LegacyRead.Value)?.value.orEmpty()
        settings.set(SettingKeys.CUSTOMIZATION_CONVERTED, earlier.filterNot { it.domain == domain.domain } + domain)
    }

    override fun facts(): LegacyRead<List<LegacyFact>> = legacy(settings.read(LegacyKeys.FACTS))

    override fun deleteFacts() = settings.delete(LegacyKeys.FACTS)

    override fun routeNotes(): LegacyRead<Map<String, List<LegacyRouteNote>>> = legacy(settings.read(LegacyKeys.ROUTE_NOTES))

    override fun deleteRouteNotes() = settings.delete(LegacyKeys.ROUTE_NOTES)

    private fun <T> legacy(read: StoredSetting<T>): LegacyRead<T> = when (read) {
        StoredSetting.Absent -> LegacyRead.Absent
        is StoredSetting.Unreadable -> LegacyRead.Unreadable
        is StoredSetting.Value -> LegacyRead.Value(read.value)
    }

    override fun toString(): String = "SettingsLegacyMemory"
}
