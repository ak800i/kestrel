package dev.kestrel.privacy.customizations

import dev.kestrel.privacy.conversations.MemoryKey
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeyErasure
import dev.kestrel.privacy.db.CustomizationCandidateRow
import dev.kestrel.privacy.db.CustomizationDao
import dev.kestrel.privacy.db.CustomizationItemHead
import dev.kestrel.privacy.db.CustomizationItemRow
import dev.kestrel.privacy.db.CustomizationRevisionHead
import dev.kestrel.privacy.db.CustomizationRevisionRow
import dev.kestrel.privacy.db.CustomizationUsageRow
import dev.kestrel.privacy.settings.FakeSettingsDao
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The store of customizations' encrypted tables (main spec 22.3.2 and 22.3.8; plan 8C), on a fake of the DAO. */
class CustomizationArchiveStoreTest {
    private val dao = FakeCustomizationDao()
    private val key = MemoryKey()
    private val settingsKey = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val settings = SettingsStore(FakeSettingsDao(), AesGcmFieldCipher { settingsKey }, dispatcher = Dispatchers.Unconfined)
    private val store = CustomizationArchiveStore(dao, DirectTransactions, key, settings, Dispatchers.Unconfined)

    @Test
    fun eachPayloadIsBoundToItsTableAndRowSoThatNoneCanBeMoved() = runTest {
        store.write { tables ->
            tables.putItem(PlainItem("i1", "instructions", "active", 5, "Ambar at 8".encodeToByteArray()))
            tables.putItem(PlainItem("i2", "instructions", "active", 5, "second".encodeToByteArray()))
            tables.insertRevision(PlainRevision("r1", "i1", 6, "revision".encodeToByteArray()))
            tables.putItem(PlainItem("i3", "instructions", "deleted", 5, "gone".encodeToByteArray()))
            tables.insertRevision(PlainRevision("r2", "i2", 6, "of i2".encodeToByteArray()))
        }
        assertFalse(dao.items.getValue("i1").payload.decodeToString(throwOnInvalidSequence = false).contains("Ambar"))

        // i2's payload in i1's row, and i1's item payload in a revision's row.
        dao.items["i1"] = CustomizationItemRow("i1", "instructions", "active", 5, dao.items.getValue("i2").payload)
        dao.revisions["r1"] = CustomizationRevisionRow("r1", "i1", 6, dao.items.getValue("i2").payload)
        // The plain columns are bound too: a deleted item made active again, and a revision moved to another item.
        dao.items["i3"] = CustomizationItemRow("i3", "instructions", "active", 5, dao.items.getValue("i3").payload)
        dao.revisions["r2"] = CustomizationRevisionRow("r2", "i1", 6, dao.revisions.getValue("r2").payload)

        store.read { tables ->
            assertNull(tables.item("i1")!!.payload)
            assertNull(tables.revision("r1")!!.payload)
            assertNull(tables.item("i3")!!.payload)
            assertNull(tables.revision("r2")!!.payload)
            assertArrayEquals("second".encodeToByteArray(), tables.item("i2")!!.payload)
        }
    }

    // Spec 22.3.8: a key that "Delete all customizations" could not erase is erased before the store's next write, and a
    // read never makes a key.
    @Test
    fun aKeyThatAnEmptyStoreKeptIsErasedBeforeTheNextWriteAndAReadNeverMakesOne() = runTest {
        store.read { tables -> assertTrue(tables.items().isEmpty()) }
        assertEquals(0, key.made)
        store.write { tables -> tables.putUsage(PlainUsage("u1", "x".encodeToByteArray())) }
        key.failingErasures = 1

        assertEquals(KeyErasure.KEPT, store.deleteAll {})
        assertTrue(key.exists)
        val next = CustomizationArchiveStore(dao, DirectTransactions, key.inTheNextProcess(), settings, Dispatchers.Unconfined)
        next.write { tables -> tables.putUsage(PlainUsage("u2", "y".encodeToByteArray())) }

        assertEquals(1, key.erased)
        assertEquals(2, key.made)
    }

    // Task 13's review of plan 8E: the settings' part of "Delete all customizations" (the old memory's keys) runs in the
    // same transaction as the deletion of the four tables.
    @Test
    fun deleteAllEmptiesTheFourTablesWithItsSettingsPartInOneTransactionAndErasesTheKey() = runTest {
        store.write { tables ->
            tables.putItem(PlainItem("i1", "instructions", "active", 5, byteArrayOf(1)))
            tables.insertRevision(PlainRevision("r1", "i1", 6, byteArrayOf(2)))
            tables.insertCandidate(PlainCandidate("c1", null, "import-1", 7, byteArrayOf(3)))
            tables.putUsage(PlainUsage("u1", byteArrayOf(4)))
        }
        val old = SettingKey("memory-facts-test", Boolean.serializer(), false)
        settings.set(old, true)
        var inTransaction = false
        val watching = object : TransactionRunner {
            override fun <T> run(block: () -> T): T {
                inTransaction = true
                return block().also { inTransaction = false }
            }
        }
        var deletedInTransaction = false

        val erasure = CustomizationArchiveStore(dao, watching, key, settings, Dispatchers.Unconfined).deleteAll { settings ->
            deletedInTransaction = inTransaction && dao.isEmpty()
            settings.delete(old)
        }

        assertEquals(KeyErasure.ERASED, erasure)
        assertTrue(deletedInTransaction)
        assertFalse(settings.get(old))
        assertTrue(dao.isEmpty())
        assertEquals(0, dao.revisions.size)
        assertFalse(key.exists)
    }

    // Plan cln-99: the heads are the plain columns, read with no decryption, and the items of one state are the only ones
    // that a read of that state decrypts.
    @Test
    fun theHeadsDecryptNothingAndTheItemsOfOneStateDecryptOnlyThemselves() = runTest {
        store.write { tables ->
            tables.putItem(PlainItem("i1", "instructions", "active", 5, "one".encodeToByteArray()))
            tables.putItem(PlainItem("i2", "memory", "deleted", 6, "two".encodeToByteArray()))
            tables.insertRevision(PlainRevision("r1", "i1", 7, "first".encodeToByteArray()))
            tables.insertRevision(PlainRevision("r2", "i2", 8, "second".encodeToByteArray()))
        }
        val before = key.decryptions

        store.read { tables ->
            assertEquals(
                listOf(listOf("i1", "instructions", "active", "5"), listOf("i2", "memory", "deleted", "6")),
                tables.itemHeads().map { listOf(it.id, it.kind, it.state, it.changedMillis.toString()) },
            )
            assertEquals(listOf(listOf("r1", "i1", "7"), listOf("r2", "i2", "8")), tables.revisionHeads().map { listOf(it.id, it.itemId, it.createdMillis.toString()) })
            assertEquals(before, key.decryptions)
            assertEquals(listOf("i2" to "two"), tables.items("deleted").map { it.id to it.payload!!.decodeToString() })
        }

        assertEquals(before + 1, key.decryptions)
    }

    // Plan 8E: the store lists its usage rows, each decrypted with its id.
    @Test
    fun theUsageRowsAreListedDecrypted() = runTest {
        store.write { tables ->
            tables.putUsage(PlainUsage("u1", "one".encodeToByteArray()))
            tables.putUsage(PlainUsage("u2", "two".encodeToByteArray()))
        }

        store.read { tables ->
            assertEquals(listOf("u1" to "one", "u2" to "two"), tables.usages().map { it.id to it.payload!!.decodeToString() })
        }
    }

    // Plan 8E: the conversion's write holds the store's rows and the settings in one transaction of their one database.
    @Test
    fun aWriteWithTheSettingsIsOneTransaction() = runTest {
        var runs = 0
        val counting = object : TransactionRunner {
            override fun <T> run(block: () -> T): T {
                runs++
                return block()
            }
        }
        val marker = SettingKey("customization-converted-test", Boolean.serializer(), false)

        CustomizationArchiveStore(dao, counting, key, settings, Dispatchers.Unconfined).writeWithSettings { tables, settings ->
            tables.putUsage(PlainUsage("u1", "x".encodeToByteArray()))
            settings.set(marker, true)
        }

        assertEquals(1, runs)
        assertTrue(settings.get(marker))
        store.read { tables -> assertTrue(tables.usage("u1") != null) }
    }

    // Runs each transaction's block at once: the fake DAO has no transactions of its own.
    private object DirectTransactions : TransactionRunner {
        override fun <T> run(block: () -> T): T = block()
    }

    private class FakeCustomizationDao : CustomizationDao() {
        val items = linkedMapOf<String, CustomizationItemRow>()
        val revisions = linkedMapOf<String, CustomizationRevisionRow>()
        val candidates = linkedMapOf<String, CustomizationCandidateRow>()
        val usage = linkedMapOf<String, CustomizationUsageRow>()

        override fun items(): List<CustomizationItemRow> = items.values.toList()
        override fun items(state: String): List<CustomizationItemRow> = items.values.filter { it.state == state }
        override fun itemHeads(): List<CustomizationItemHead> = items.values.map { CustomizationItemHead(it.id, it.kind, it.state, it.changedMillis) }
        override fun item(id: String): CustomizationItemRow? = items[id]
        override fun putItem(row: CustomizationItemRow) { items[row.id] = row }
        override fun deleteItem(id: String): Int {
            revisions.values.removeAll { it.itemId == id }
            candidates.values.removeAll { it.itemId == id }
            return if (items.remove(id) != null) 1 else 0
        }
        override fun revisions(): List<CustomizationRevisionRow> = revisions.values.toList()
        override fun revisionHeads(): List<CustomizationRevisionHead> = revisions.values.map { CustomizationRevisionHead(it.id, it.itemId, it.createdMillis) }
        override fun revision(id: String): CustomizationRevisionRow? = revisions[id]
        override fun insertRevision(row: CustomizationRevisionRow) { revisions[row.id] = row }
        override fun deleteRevision(id: String): Int = if (revisions.remove(id) != null) 1 else 0
        override fun candidates(): List<CustomizationCandidateRow> = candidates.values.toList()
        override fun candidate(id: String): CustomizationCandidateRow? = candidates[id]
        override fun insertCandidate(row: CustomizationCandidateRow) { candidates[row.id] = row }
        override fun deleteCandidate(id: String): Int = if (candidates.remove(id) != null) 1 else 0
        override fun usage(id: String): CustomizationUsageRow? = usage[id]
        override fun usages(): List<CustomizationUsageRow> = usage.values.toList()
        override fun putUsage(row: CustomizationUsageRow) { usage[row.id] = row }
        override fun deleteUsage(id: String): Int = if (usage.remove(id) != null) 1 else 0
        override fun isEmpty(): Boolean = items.isEmpty() && candidates.isEmpty() && usage.isEmpty()
        override fun deleteAllCandidates(): Int = candidates.size.also { candidates.clear() }
        override fun deleteAllRevisions(): Int = revisions.size.also { revisions.clear() }
        override fun deleteAllItems(): Int = items.size.also { items.clear() }
        override fun deleteAllUsage(): Int = usage.size.also { usage.clear() }
    }
}
