package dev.kestrel.customization.folder

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The folder's records, states, backoff and cursor (main spec 22.4.2 and 22.4.3; plan 8D). */
class FolderRecordsTest {
    private val json = Json { encodeDefaults = true }

    // Spec 22.3.2: the folder's grant and state are an operational setting, stored by fixed words.
    @Test
    fun theFoldersSettingIsStoredByFixedWordsAndReadBack() {
        val setting = FolderSetting(FolderRecord("r1", FolderTree("content://t", "auth", "primary:Documents/Kestrel")), FolderState.READ_ONLY, FolderHealth(10, 2, 70))
        val cursor = ScanCursor(
            "r1", mapOf("README.md" to SeenFile("d1", 3, null, "f", ReadOutcome.READ, 2)), "README.md", listOf(NotUsedFile(".stfolder", NotUsedKind.HIDDEN)), 4, 5,
        )

        val stored = json.encodeToString(FolderSetting.serializer(), setting)
        val storedCursor = json.encodeToString(ScanCursor.serializer(), cursor)

        assertEquals(
            """{"record":{"id":"r1","tree":{"uri":"content://t","authority":"auth","root":"primary:Documents/Kestrel"}},"state":"read-only",""" +
                """"health":{"failingSince":10,"failures":2,"nextTry":70},"taking":null,"releasing":[],"deleting":null,"ignored":[],"readme":null}""",
            stored,
        )
        assertEquals(setting, json.decodeFromString(FolderSetting.serializer(), stored))
        assertEquals(
            """{"folder":"r1","files":{"README.md":{"id":"d1","size":3,"modified":null,"fingerprint":"f","outcome":"read","attempt":2}},""" +
                """"rotation":"README.md","notUsed":[{"path":".stfolder","kind":"hidden"}],"left":4,"scans":5}""",
            storedCursor,
        )
        assertEquals(cursor, json.decodeFromString(ScanCursor.serializer(), storedCursor))
        assertEquals(listOf("none", "ready", "read-only", "revoked", "missing", "unavailable"), FolderState.entries.map { json.encodeToString(FolderState.serializer(), it).trim('"') })
        assertEquals(listOf("read", "too-large", "failed"), ReadOutcome.entries.map { json.encodeToString(ReadOutcome.serializer(), it).trim('"') })
    }

    // Spec 22.4.3: a failure retries after 1 minute, then 2, 4 and so on up to an hour; spec 22.4.2: an hour of failures is said.
    @Test
    fun theBackoffDoublesUpToAnHourAndAnHourOfFailuresIsLong() {
        var health = FolderHealth()
        val waits = (1..8).map { step ->
            val now = step * 10_000_000L
            health = health.failed(now)
            (health.nextTry!! - now) / 60_000
        }

        assertEquals(listOf(1L, 2, 4, 8, 16, 32, 60, 60), waits)
        assertTrue(health.waits(health.nextTry!! - 1))
        assertFalse(health.waits(health.nextTry))
        assertFalse(FolderHealth().failed(0).longFailing(59 * 60_000L))
        assertTrue(FolderHealth().failed(0).failed(30 * 60_000L).longFailing(60 * 60_000L))
        assertEquals(FolderHealth(), health.succeeded())
    }

    // Plan 8D: the cursor of another folder counts as none, so a new folder is scanned from the start.
    @Test
    fun aCursorOfAnotherFolderCountsAsNone() {
        val cursor = ScanCursor("r1", mapOf("a" to SeenFile("d1")), "a", emptyList(), 2)

        assertEquals(cursor, cursor.of("r1"))
        assertEquals(ScanCursor("r2"), cursor.of("r2"))
    }
}
