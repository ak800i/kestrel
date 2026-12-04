package dev.kestrel.app.customization

import dev.kestrel.agent.memory.Routine
import dev.kestrel.app.SettingKeys
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyMemory
import dev.kestrel.customization.conversion.LegacyRead
import dev.kestrel.customization.conversion.LegacyRouteNote
import dev.kestrel.privacy.customizations.CustomizationArchive
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsTables
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * 1.1.0's settings keys of the memory that plans 8E and 8F convert (spec 22.5.6), by the names and forms that 1.1.0
 * stored: the only code that names them. Every reader reads them strictly, so that a row that fails its check stays byte
 * for byte for its conversion: the conversion, its deletion of the old memory, and the debug hooks' counts and hashes; the
 * debug canaries take plan 8C's canaries out of the facts and route notes before the conversion. Nothing else reads or
 * writes them (plan 8F).
 */
internal object LegacyKeys {
    val FACTS = SettingKey("memory-facts", ListSerializer(LegacyFact.serializer()), emptyList())
    val ROUTE_NOTES = SettingKey("route-notes", MapSerializer(String.serializer(), ListSerializer(LegacyRouteNote.serializer())), emptyMap())

    /** The saved routines (design D23 of sub-project 5), in `Routine`'s stored form. */
    val ROUTINES = SettingKey("routines", ListSerializer(Routine.serializer()), emptyList())

    /** How many tasks finished with each `finish` signature, for the routine offer (design D23 of sub-project 5). */
    val SIGNATURES = SettingKey("routine-signatures", MapSerializer(String.serializer(), Int.serializer()), emptyMap())
}

/**
 * One transaction of a database's settings, strict, in which its conversion and its deletion of the old memory read and
 * write the old keys and the markers too (plans 8E and 8F): so what [write] does runs before or after them, never between.
 */
internal interface SettingsTransaction {
    suspend fun <T> write(block: (SettingsTables) -> T): T
}

/** The settings of [archive]'s database, in one transaction of the archive's ([CustomizationArchive.writeWithSettings]). */
internal class ArchiveSettings(private val archive: CustomizationArchive) : SettingsTransaction {
    override suspend fun <T> write(block: (SettingsTables) -> T): T = archive.writeWithSettings { _, settings -> block(settings) }

    override fun toString(): String = "ArchiveSettings"
}

/** The old memory and the markers of one database's settings, inside the conversion's transaction (spec 22.5.6; plans 8E and 8F). */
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

    override fun routines(): LegacyRead<List<Routine>> = legacy(settings.read(LegacyKeys.ROUTINES))

    override fun signatures(): LegacyRead<Map<String, Int>> = legacy(settings.read(LegacyKeys.SIGNATURES))

    override fun deleteRoutines() {
        settings.delete(LegacyKeys.ROUTINES)
        settings.delete(LegacyKeys.SIGNATURES)
    }

    private fun <T> legacy(read: StoredSetting<T>): LegacyRead<T> = when (read) {
        StoredSetting.Absent -> LegacyRead.Absent
        is StoredSetting.Unreadable -> LegacyRead.Unreadable
        is StoredSetting.Value -> LegacyRead.Value(read.value)
    }

    override fun toString(): String = "SettingsLegacyMemory"
}
