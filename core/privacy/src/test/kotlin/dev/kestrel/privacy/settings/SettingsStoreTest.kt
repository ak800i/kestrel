package dev.kestrel.privacy.settings

import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.db.SettingRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.crypto.KeyGenerator

class SettingsStoreTest {
    @Serializable
    data class Volume(val level: Int)

    private val dao = FakeSettingsDao()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val unreadable = mutableListOf<String>()
    private val store = SettingsStore(
        dao,
        AesGcmFieldCipher { key },
        onUnreadable = { unreadable += it },
        dispatcher = Dispatchers.Unconfined,
    )
    private val volume = SettingKey("volume", Volume.serializer(), Volume(level = 5))
    private val otherVolume = SettingKey("other-volume", Volume.serializer(), Volume(level = 1))

    @Test
    fun returnsTheDefaultUntilSet() = runTest {
        assertEquals(Volume(5), store.get(volume))
        assertEquals(Volume(5), store.observe(volume).first())
    }

    @Test
    fun returnsTheStoredValue() = runTest {
        store.set(volume, Volume(level = 9))

        assertEquals(Volume(9), store.get(volume))
        assertEquals(Volume(9), store.observe(volume).first())
    }

    @Test
    fun storesValuesEncrypted() = runTest {
        store.set(volume, Volume(level = 9))

        val stored = dao.rows.value.getValue("volume").payload.decodeToString(throwOnInvalidSequence = false)

        assertFalse(stored.contains("level"))
    }

    @Test
    fun runsTheCipherOnTheStoreDispatcher() = runTest {
        val threads = CopyOnWriteArrayList<Thread>()
        val cipher = AesGcmFieldCipher { key.also { threads += Thread.currentThread() } }
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            val store = SettingsStore(dao, cipher, dispatcher = dispatcher)
            store.set(volume, Volume(level = 9))
            store.get(volume)
            store.observe(volume).first()

            assertEquals(setOf(withContext(dispatcher) { Thread.currentThread() }), threads.toSet())
        }
    }

    @Test
    fun deletesAValueCopiedFromAnotherSettingAndUsesTheDefault() = runTest {
        store.set(otherVolume, Volume(level = 2))
        dao.rows.value += "volume" to SettingRow("volume", dao.rows.value.getValue("other-volume").payload)

        assertEquals(Volume(5), store.get(volume))
        assertFalse(dao.rows.value.containsKey("volume"))
        assertEquals(listOf("volume"), unreadable)
    }

    @Test
    fun keepsAValueInAnUnknownFormatAndUsesTheDefault() = runTest {
        val newerFormat = AesGcmFieldCipher { key }.encrypt("""{"level":"loud"}""".encodeToByteArray(), "settings/volume".encodeToByteArray())
        dao.rows.value += "volume" to SettingRow("volume", newerFormat)

        assertEquals(Volume(5), store.get(volume))
        assertEquals(Volume(5), store.observe(volume).first())
        assertTrue(dao.rows.value.containsKey("volume"))
        assertEquals(listOf("volume"), unreadable)
    }

    // Plan 8D (review round 6): the strict read answers what is stored and repairs nothing: a row that fails
    // authentication stays byte for byte and is reported to nobody, until get, the owner's own read, deletes it.
    @Test
    fun theStrictReadLeavesAnUnreadableRowAsItIs() = runTest {
        assertEquals(StoredSetting.Absent, store.read(volume))
        store.set(volume, Volume(level = 9))
        assertEquals(StoredSetting.Value(Volume(9)), store.read(volume))
        val damaged = dao.rows.value.getValue("volume").payload.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        dao.rows.value += "volume" to SettingRow("volume", damaged)

        assertEquals(StoredSetting.Unreadable(StoredSetting.Reason.AUTHENTICATION), store.read(volume))
        assertArrayEquals(damaged, dao.rows.value.getValue("volume").payload)
        assertTrue(unreadable.isEmpty())
    }

    // Plan 8E: the settings inside a transaction read, write and delete at once, through the same cipher and form.
    @Test
    fun theTablesOfATransactionReadWriteAndDeleteAsTheStoreDoes() = runTest {
        store.set(volume, Volume(level = 9))
        val tables = store.tables()

        assertEquals(StoredSetting.Value(Volume(9)), tables.read(volume))
        assertEquals(StoredSetting.Absent, tables.read(otherVolume))
        tables.set(otherVolume, Volume(level = 3))
        tables.delete(volume)

        assertEquals(Volume(5), store.get(volume))
        assertEquals(Volume(3), store.get(otherVolume))
    }

    // Plan 8E (review): the transaction's read is as strict as the store's: a value that fails its check is Unreadable
    // and stays, unlike get's.
    @Test
    fun aStrictReadOfAnUnreadableValueKeepsIt() = runTest {
        store.set(volume, Volume(level = 9))
        val stored = dao.rows.value.getValue("volume").payload
        // The last byte of the tag changed, as a moved or damaged row has it.
        val damaged = stored.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }
        dao.rows.value = dao.rows.value + ("volume" to SettingRow("volume", damaged))

        val unreadableRow = StoredSetting.Unreadable(StoredSetting.Reason.AUTHENTICATION)
        assertEquals(unreadableRow, store.tables().read(volume))
        assertEquals(unreadableRow, store.read(volume))
        assertTrue(dao.rows.value.getValue("volume").payload.contentEquals(damaged))
        assertEquals(emptyList<String>(), unreadable)
    }
}
