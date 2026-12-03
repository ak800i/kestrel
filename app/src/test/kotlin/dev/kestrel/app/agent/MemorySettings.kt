package dev.kestrel.app.agent

import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.db.SettingRow
import dev.kestrel.privacy.db.SettingsDao
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import javax.crypto.KeyGenerator

/**
 * Kestrel's encrypted settings over a table in memory, for the JVM tests of what keeps its data in the settings; each
 * write of a row first runs [beforePut], so that a test can hold a write where it wants.
 */
internal object MemorySettings {
    fun store(beforePut: suspend () -> Unit = {}): SettingsStore {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return SettingsStore(MemoryDao(beforePut), AesGcmFieldCipher { key }, dispatcher = Dispatchers.Unconfined)
    }

    private class MemoryDao(private val beforePut: suspend () -> Unit) : SettingsDao {
        val rows = MutableStateFlow<Map<String, SettingRow>>(emptyMap())

        override suspend fun get(name: String): SettingRow? = rows.value[name]

        override fun observe(name: String): Flow<SettingRow?> = rows.map { it[name] }

        override suspend fun put(row: SettingRow) {
            beforePut()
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
