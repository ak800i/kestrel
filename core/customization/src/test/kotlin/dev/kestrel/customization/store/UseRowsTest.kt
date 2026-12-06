package dev.kestrel.customization.store

import dev.kestrel.customization.testing.MemoryRows
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The usage rows of the learning loop (spec 22.3.2, 22.8.2 and 22.8.3; plan 8H). */
class UseRowsTest {
    private val rows = MemoryRows()

    // Spec 22.8.2: the store counts the verified tasks in one fixed row, which starts at none.
    @Test
    fun theVerifiedCountIsNoneWithoutItsRowAndEachCountAddsOne() = runTest {
        assertEquals(0L, rows.read(UseRows::verified))

        val first = rows.write(UseRows::countVerified)
        val second = rows.write(UseRows::countVerified)

        assertEquals(listOf(1L, 2L), listOf(first, second))
        assertEquals(2L, rows.read(UseRows::verified))
        assertEquals(listOf(UsageIds.VERIFIED_TASKS), rows.read { it.usages().map(UsageRow::id) })
    }

    // Spec 22.8.3: an item that the store lets go takes its lines' rows and its own row with it, and no other item's.
    @Test
    fun droppingAnItemDropsItsEntryRowsAndItsItemRowOnly() = runTest {
        rows.write { tables ->
            UseRows.putEntry(tables, "e1", EntryUsage("a", UseRows.lineFingerprint("- x"), Provenance.LEARNED, 2, 0))
            UseRows.putEntry(tables, "e2", EntryUsage("a", UseRows.lineFingerprint("- y"), Provenance.OWNER, 0, 1))
            UseRows.putEntry(tables, "e3", EntryUsage("b", UseRows.lineFingerprint("- x"), Provenance.LEARNED, 2, 0))
            UseRows.putItem(tables, "i1", ItemUsage("a", Provenance.LEARNED, uses = 1))
            UseRows.putItem(tables, "i2", ItemUsage("b", Provenance.OWNER))
        }
        assertEquals("i1", rows.read { UseRows.itemRow(it, "a") }!!.first)

        rows.write { UseRows.dropItem(it, "a") }

        assertEquals(setOf("e3"), rows.read(UseRows::entries).keys)
        assertEquals(setOf("i2"), rows.read(UseRows::items).keys)
        assertEquals(null, rows.read { UseRows.itemRow(it, "a") })
        assertEquals("b", rows.read { UseRows.itemRow(it, "b") }!!.second.of)
    }
}
