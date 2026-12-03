package dev.kestrel.app.debug

import dev.kestrel.app.SettingKeys
import dev.kestrel.customization.folder.FolderHealth
import dev.kestrel.customization.folder.FolderRecord
import dev.kestrel.customization.folder.FolderSetting
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.db.SettingRow
import dev.kestrel.privacy.db.SettingsDao
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import javax.crypto.KeyGenerator

/** What the evaluation compares of an owner's folder (main spec 22.9.1; plan 8D, review I6 and round 3, I5), with its negative controls. */
class OwnerFolderEvidenceTest {
    private val tree = FolderTree("content://tree/owner", "external", "primary:Documents/Kestrel")
    private val setting = FolderSetting(FolderRecord("r1", tree), FolderState.READY)
    private val grants = mapOf(tree.uri to (true to true))

    // Review round 6: what the owner-check's folder= reads, over a damaged folder setting: incomplete evidence, which the
    // hook answers as folder=incomplete and the series never takes for an unchanged folder; the device is not read, and
    // the row is left byte for byte.
    @Test
    fun aDamagedFolderSettingIsIncompleteEvidenceAndIsLeftByteForByte() = runTest {
        val rows = MutableStateFlow<Map<String, SettingRow>>(emptyMap())
        val dao = object : SettingsDao {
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
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val settings = SettingsStore(dao, AesGcmFieldCipher { key }, dispatcher = Dispatchers.Unconfined)
        val name = SettingKeys.CUSTOMIZATION_FOLDER.name
        settings.set(SettingKeys.CUSTOMIZATION_FOLDER, setting)
        val damaged = rows.value.getValue(name).payload.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        rows.value += name to SettingRow(name, damaged)
        var deviceRead = false

        val evidence = OwnerFolderEvidence.read(settings) { deviceRead = true; OwnerFolderEvidence.of(it, grants, null) }

        assertEquals(OwnerFolderEvidence.UNREADABLE, evidence)
        assertNull(evidence.lines())
        assertFalse(deviceRead)
        assertArrayEquals(damaged, rows.value.getValue(name).payload)
    }

    // A folder in memory: paths to bytes; a path in [failing] fails its read.
    private class Fake(val files: Map<String, ByteArray>, val failing: Set<String> = emptySet()) : FolderInventory.Port {
        override suspend fun children(folderId: String): List<FolderInventory.Port.Entry> {
            val prefix = if (folderId == ROOT) "" else "$folderId/"
            return files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix).substringBefore('/') }.distinct().map { name ->
                val path = prefix + name
                FolderInventory.Port.Entry(path, name, directory = path !in files)
            }
        }

        override suspend fun open(id: String): InputStream = if (id in failing) throw IOException("refused") else ByteArrayInputStream(files.getValue(id))
    }

    private suspend fun evidence(files: Map<String, ByteArray>, failing: Set<String> = emptySet(), with: FolderSetting = setting, grant: Map<String, Pair<Boolean, Boolean>> = grants) =
        OwnerFolderEvidence.of(with, grant, FolderInventory.of(Fake(files, failing), ROOT))

    private val base = mapOf("instructions/a.instructions.md" to "One.\n".encodeToByteArray())

    // The same folder is the same evidence, also after a sync changed its state and backoff and a session took a grant;
    // another record id, another root document, other grant flags, a same-length content change and a changed setting
    // are not; toString names no path or address.
    @Test
    fun theIdentityTheContentAndTheSettingAreSeenButNotTheTime() = runTest {
        val before = evidence(base)

        assertEquals(before, evidence(base, with = setting.copy(state = FolderState.UNAVAILABLE, health = FolderHealth(1, 1, 60_000)), grant = grants + ("content://tree/session" to (true to true))))
        assertNotEquals(before, evidence(base, with = setting.copy(record = FolderRecord("r2", tree))))
        assertNotEquals(before, evidence(base, with = setting.copy(record = FolderRecord("r1", tree.copy(root = "primary:Documents")))))
        assertNotEquals(before, evidence(base, grant = mapOf(tree.uri to (true to false))))
        assertNotEquals(before, evidence(mapOf("instructions/a.instructions.md" to "Two.\n".encodeToByteArray())))
        assertNotEquals(before, evidence(base, with = setting.copy(releasing = listOf("content://tree/old"))))
        assertNotEquals(before, evidence(base, with = setting.copy(taking = "content://tree/new")))
        assertFalse("Documents" in before.toString() || "content:" in before.toString() || "instructions" in before.toString())
    }

    // Review round 3, I5: a change in a hidden folder or far below the layout's depth, and a change of a file far larger
    // than any read limit, are seen, with the file's real size.
    @Test
    fun hiddenDeepAndOversizedFilesAreInTheEvidence() = runTest {
        val big = ByteArray(3 * 1024 * 1024) { 1 }
        val files = base + mapOf(".stfolder/x" to "a".encodeToByteArray(), "a/b/c/d/e/f.md" to "b".encodeToByteArray(), "huge.bin" to big)
        val before = evidence(files)

        assertNotEquals(before, evidence(files + (".stfolder/x" to "c".encodeToByteArray())))
        assertNotEquals(before, evidence(files + ("a/b/c/d/e/f.md" to "d".encodeToByteArray())))
        assertNotEquals(before, evidence(files + ("huge.bin" to big.copyOf().also { it[it.size - 1] = 2 })))
        assertEquals(true, before.files.any { it.startsWith("huge.bin ${big.size} ") })
    }

    // Review round 3, I5: a file that the provider refuses makes the evidence incomplete, which proves nothing.
    @Test
    fun aFailedReadMakesTheEvidenceIncomplete() = runTest {
        val failed = evidence(base, failing = setOf("instructions/a.instructions.md"))

        assertFalse(failed.complete)
        assertNull(failed.lines())
        assertEquals(true, evidence(base).complete)
    }

    private companion object {
        const val ROOT = "root"
    }
}
