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
 * write of a row first runs [beforePut], and each read [beforeGet], so that a test can hold a write or a read where it
 * wants. [table] gives the rows too, so that a test can damage one, as a moved or tampered row fails its check, and
 * compare its stored bytes.
 */
internal object MemorySettings {
    fun store(beforePut: suspend () -> Unit = {}): SettingsStore = table(beforePut).store

    fun table(beforePut: suspend () -> Unit = {}, beforeGet: suspend () -> Unit = {}): Table = Table(MemoryDao(beforePut, beforeGet))

    /** The settings' rows and the store over them. */
    class Table internal constructor(private val dao: MemoryDao) {
        private val cipher = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().let { key -> AesGcmFieldCipher { key } }
        val store: SettingsStore = SettingsStore(dao, cipher, dispatcher = Dispatchers.Unconfined)

        /** The stored, encrypted bytes of the row [name], or null when there is none. */
        fun payload(name: String): ByteArray? = dao.rows.value[name]?.payload?.copyOf()

        /** Changes the last byte of the row [name], so that it fails its authentication; answers its new bytes. */
        fun damage(name: String): ByteArray {
            val row = requireNotNull(dao.rows.value[name]) { "No row to damage" }
            val damaged = row.payload.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }
            dao.putNow(SettingRow(name, damaged))
            return damaged.copyOf()
        }

        /** Deletes the row [name], as a transaction of the same database does. */
        fun delete(name: String) {
            dao.deleteNow(name)
        }
    }

    class MemoryDao internal constructor(private val beforePut: suspend () -> Unit, private val beforeGet: suspend () -> Unit = {}) : SettingsDao {
        val rows = MutableStateFlow<Map<String, SettingRow>>(emptyMap())

        override suspend fun get(name: String): SettingRow? {
            beforeGet()
            return rows.value[name]
        }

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
