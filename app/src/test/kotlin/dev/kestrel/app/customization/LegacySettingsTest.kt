package dev.kestrel.app.customization

import dev.kestrel.app.SettingKeys
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyFactKind
import dev.kestrel.customization.conversion.LegacyRead
import dev.kestrel.customization.conversion.LegacyRouteNote
import dev.kestrel.privacy.settings.StoredSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The old memory's keys as 1.1.0 wrote them, read for the conversion only (spec 22.5.6; plan 8E). */
class LegacySettingsTest {
    // 1.1.0's own words: the keys memory-facts and route-notes, FactKind's names, and RouteNote's fields.
    @Test
    fun theOldKeysAreReadAs110WroteThem() {
        val tables = JsonSettingsTables(
            mutableMapOf(
                "memory-facts" to """[{"key":"mom","value":"contact Mama","kind":"ALIAS","created":5},{"key":"gate","value":"blue","kind":"FACT","created":6}]""",
                "route-notes" to """{"org.telegram.messenger":[{"packageName":"org.telegram.messenger","path":"tap \"Chats\"","version":"13.3.1","language":"en-US","proposals":2,"strikes":1,"created":7}]}""",
            ),
        )
        val legacy = SettingsLegacyMemory(tables)

        assertEquals(
            LegacyRead.Value(listOf(LegacyFact("mom", "contact Mama", LegacyFactKind.ALIAS, 5), LegacyFact("gate", "blue", LegacyFactKind.FACT, 6))),
            legacy.facts(),
        )
        assertEquals(
            LegacyRead.Value(mapOf("org.telegram.messenger" to listOf(LegacyRouteNote("org.telegram.messenger", "tap \"Chats\"", "13.3.1", "en-US", 2, 1, 7)))),
            legacy.routeNotes(),
        )
        legacy.deleteFacts()
        legacy.deleteRouteNotes()
        assertFalse("memory-facts" in tables.stored || "route-notes" in tables.stored)
        assertEquals(LegacyRead.Absent, legacy.facts())
    }

    // Review: a key that does not decode is unreadable, never an empty memory, and it stays.
    @Test
    fun aKeyThatDoesNotDecodeIsUnreadableAndStays() {
        val tables = JsonSettingsTables(mutableMapOf("memory-facts" to """[{"key":"mom","value":"contact Mama","kind":"NICKNAME"}]"""))

        assertEquals(LegacyRead.Unreadable, SettingsLegacyMemory(tables).facts())
        assertEquals(setOf("memory-facts"), tables.stored.keys)
    }

    // Spec 22.3.2: the markers are one setting of the domains, each kept by its fixed word with its counts.
    @Test
    fun theMarkersKeepEachDomainOnce() {
        val tables = JsonSettingsTables(mutableMapOf())
        val legacy = SettingsLegacyMemory(tables)

        legacy.markConverted(ConvertedDomain("facts", mapOf("facts" to 1)))
        legacy.markConverted(ConvertedDomain("route-notes", mapOf("lines" to 2)))
        legacy.markConverted(ConvertedDomain("facts", mapOf("facts" to 3)))

        val both = listOf(ConvertedDomain("route-notes", mapOf("lines" to 2)), ConvertedDomain("facts", mapOf("facts" to 3)))
        assertEquals(LegacyRead.Value(both), legacy.converted())
        assertEquals(StoredSetting.Value(both), tables.read(SettingKeys.CUSTOMIZATION_CONVERTED))
        assertEquals("""[{"domain":"route-notes","counts":{"lines":2}},{"domain":"facts","counts":{"facts":3}}]""", tables.stored["customization-converted"])
    }
}
