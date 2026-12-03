package dev.kestrel.app.debug

import dev.kestrel.app.SettingKeys
import dev.kestrel.customization.folder.DeleteManifest
import dev.kestrel.customization.folder.FolderRecord
import dev.kestrel.customization.folder.FolderSetting
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.folder.ReadmeWrite
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.db.SettingRow
import dev.kestrel.privacy.db.SettingsDao
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

/** The precondition of plan 8D's device runs (review rounds 5 and 6): the owner's folder unchosen, nothing of it under way. */
class OwnerFolderPreconditionTest {
    private val record = FolderRecord("r1", FolderTree("content://owner", "external", "primary:Documents/Kestrel"))

    @Test
    fun aRecordOrAnyChangeOfTheOwnersFolderUnderWayRefusesAndOnlyNoneIsAccepted() {
        val held = listOf(
            FolderSetting(record = record),
            FolderSetting(taking = "content://taking"),
            FolderSetting(releasing = listOf("content://old")),
            FolderSetting(deleting = DeleteManifest()),
            FolderSetting(readme = ReadmeWrite()),
        )

        assertNull(OwnerFolderPrecondition.refusal(StoredSetting.Absent))
        assertNull(OwnerFolderPrecondition.refusal(StoredSetting.Value(FolderSetting())))
        assertEquals("none", OwnerFolderPrecondition.word(StoredSetting.Absent))
        for (setting in held) {
            assertTrue("$setting", OwnerFolderPrecondition.refusal(StoredSetting.Value(setting)).orEmpty().contains("unchosen on kestrel-api37"))
            assertEquals("present", OwnerFolderPrecondition.word(StoredSetting.Value(setting)))
        }
    }

    // Review round 6: what the owner-check's ownerFolder= reads, over a damaged folder setting: unreadable, which refuses
    // and fails every read of the owner's record closed, and the row is left byte for byte.
    @Test
    fun aDamagedFolderSettingIsUnreadableRefusesAndIsLeftByteForByte() = runTest {
        val dao = RowsDao()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val settings = SettingsStore(dao, AesGcmFieldCipher { key }, dispatcher = Dispatchers.Unconfined)
        val name = SettingKeys.CUSTOMIZATION_FOLDER.name
        settings.set(SettingKeys.CUSTOMIZATION_FOLDER, FolderSetting(record = record))
        val damaged = dao.rows.value.getValue(name).payload.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        dao.rows.value += name to SettingRow(name, damaged)

        val stored = OwnerFolderPrecondition.read(settings)

        assertEquals("unreadable", OwnerFolderPrecondition.word(stored))
        assertTrue(OwnerFolderPrecondition.refusal(stored).orEmpty().contains("cannot be read"))
        assertTrue(runCatching { OwnerFolderPrecondition.ownerRecord(settings) }.exceptionOrNull() is IllegalStateException)
        assertArrayEquals(damaged, dao.rows.value.getValue(name).payload)
    }

    private class RowsDao : SettingsDao {
        val rows = MutableStateFlow<Map<String, SettingRow>>(emptyMap())

        override suspend fun get(name: String): SettingRow? = rows.value[name]

        override fun observe(name: String): Flow<SettingRow?> = rows.map { it[name] }

        override suspend fun put(row: SettingRow) {
            rows.value = rows.value + (row.name to row)
        }

        override suspend fun delete(name: String): Int = deleteNow(name)

        override fun getNow(name: String): SettingRow? = rows.value[name]

        override fun putNow(row: SettingRow) {
            rows.value = rows.value + (row.name to row)
        }

        override fun deleteNow(name: String): Int = if (rows.value.containsKey(name)) 1.also { rows.value = rows.value - name } else 0
    }
}
