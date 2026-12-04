package dev.kestrel.app.agent

import dev.kestrel.app.customization.SettingsTransaction
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.db.SettingRow
import dev.kestrel.privacy.db.SettingsDao
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.SettingsTables
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator

/**
 * Kestrel's encrypted settings over a table in memory, for the JVM tests of what keeps its data in the settings; each
 * write of a row first runs [beforePut], so that a test can hold a write where it wants. [table] gives the rows too, so
 * that a test can damage one, as a moved or tampered row fails its check, and compare its stored bytes, and gives the
 * transactions of the same rows ([Table.transactions]), as `CustomizationArchive.writeWithSettings` holds them.
 */
internal object MemorySettings {
    fun store(beforePut: suspend () -> Unit = {}): SettingsStore = table(beforePut).store

    fun table(beforePut: suspend () -> Unit = {}): Table = Table(MemoryDao(beforePut))

    /** The settings' rows and the store over them. */
    class Table internal constructor(private val dao: MemoryDao) {
        private val cipher = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().let { key -> AesGcmFieldCipher { key } }
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        // One transaction at a time, as the database runs its write transactions.
        private val transaction = Mutex()

        val store: SettingsStore = SettingsStore(dao, cipher, dispatcher = Dispatchers.Unconfined)

        /**
         * The transactions of these rows, one at a time: each first runs [beforeChange] inside it, so that a test can hold
         * one where it wants, and then its block, whose reads are strict and whose rows are encrypted as [store]'s.
         */
        fun transactions(beforeChange: suspend () -> Unit = {}): SettingsTransaction = object : SettingsTransaction {
            override suspend fun <T> write(block: (SettingsTables) -> T): T = transaction.withLock {
                beforeChange()
                block(tables)
            }
        }

        // The rows as SettingsStore's tables read and write them: by the same cipher, JSON and associated data.
        private val tables = object : SettingsTables {
            override fun <T> read(key: SettingKey<T>): StoredSetting<T> {
                val row = dao.getNow(key.name) ?: return StoredSetting.Absent
                return try {
                    StoredSetting.Value(json.decodeFromString(key.serializer, cipher.decrypt(row.payload, associatedData(key.name)).decodeToString()))
                } catch (e: AEADBadTagException) {
                    StoredSetting.Unreadable(StoredSetting.Reason.AUTHENTICATION)
                } catch (e: IllegalArgumentException) {
                    StoredSetting.Unreadable(StoredSetting.Reason.FORMAT)
                }
            }

            override fun <T> set(key: SettingKey<T>, value: T) =
                dao.putNow(SettingRow(key.name, cipher.encrypt(json.encodeToString(key.serializer, value).encodeToByteArray(), associatedData(key.name))))

            override fun delete(key: SettingKey<*>) {
                dao.deleteNow(key.name)
            }
        }

        private fun associatedData(name: String) = "settings/$name".encodeToByteArray()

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

    class MemoryDao internal constructor(private val beforePut: suspend () -> Unit) : SettingsDao {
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
