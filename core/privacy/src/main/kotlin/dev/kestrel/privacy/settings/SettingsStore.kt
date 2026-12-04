package dev.kestrel.privacy.settings

import dev.kestrel.privacy.crypto.FieldCipher
import dev.kestrel.privacy.db.SettingRow
import dev.kestrel.privacy.db.SettingsDao
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException

/** Names a setting, its JSON serializer and the value to use until the owner changes it. */
class SettingKey<T>(val name: String, val serializer: KSerializer<T>, val default: T)

/** What a strict read of a setting found ([SettingsStore.read]): nothing stored, a value, or a row that cannot be read. */
sealed interface StoredSetting<out T> {
    data object Absent : StoredSetting<Nothing>

    data class Value<T>(val value: T) : StoredSetting<T>

    /** A stored row that fails authentication ([Reason.AUTHENTICATION]) or that this version cannot decode ([Reason.FORMAT]). */
    data class Unreadable(val reason: Reason) : StoredSetting<Nothing>

    enum class Reason { AUTHENTICATION, FORMAT }
}

/**
 * Settings stored as encrypted JSON in Room (design spec, section 13.4).
 * Its functions are safe to call from the main thread, because they encrypt, decrypt and query on [dispatcher].
 */
class SettingsStore(
    private val dao: SettingsDao,
    private val cipher: FieldCipher,
    /** Called once per setting and process when a stored value cannot be read and its default is used instead. */
    private val onUnreadable: suspend (name: String) -> Unit = {},
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val reported = ConcurrentHashMap.newKeySet<String>()

    suspend fun <T> get(key: SettingKey<T>): T = withContext(dispatcher) { valueOf(key, dao.get(key.name)) }

    /**
     * Reads [key] as it is stored, and changes nothing (plan 8D, review round 6): a row that fails authentication or
     * cannot be decoded is answered as [StoredSetting.Unreadable] and left byte for byte, and nothing is reported; for
     * diagnostics and preconditions, which must never repair or erase what they check.
     */
    suspend fun <T> read(key: SettingKey<T>): StoredSetting<T> = withContext(dispatcher) {
        decode(key, dao.get(key.name))
    }

    fun <T> observe(key: SettingKey<T>): Flow<T> =
        dao.observe(key.name).map { row -> valueOf(key, row) }.flowOn(dispatcher).distinctUntilChanged()

    suspend fun <T> set(key: SettingKey<T>, value: T) {
        withContext(dispatcher) { dao.put(row(key, value)) }
    }

    /**
     * The settings as one transaction of their database reads and writes them (plan 8E): by the same cipher, form and
     * decoding as [set] and [read], and as strictly as [read]; `CustomizationArchive.writeWithSettings` gives them.
     */
    internal fun tables(): SettingsTables = object : SettingsTables {
        override fun <T> read(key: SettingKey<T>): StoredSetting<T> = decode(key, dao.getNow(key.name))

        override fun <T> set(key: SettingKey<T>, value: T) = dao.putNow(row(key, value))

        override fun delete(key: SettingKey<*>) {
            dao.deleteNow(key.name)
        }
    }

    // The one encoding of a value into its stored row, which [set] and [tables] write.
    private fun <T> row(key: SettingKey<T>, value: T): SettingRow {
        val plaintext = json.encodeToString(key.serializer, value).encodeToByteArray()
        return SettingRow(key.name, cipher.encrypt(plaintext, associatedData(key.name)))
    }

    /**
     * Returns the stored value, or the default when nothing is stored or the stored value cannot be read.
     * A value that fails authentication can never be read again, so it is deleted. A value in a format
     * that this version cannot decode is kept, because a later version of Kestrel may read it.
     */
    private suspend fun <T> valueOf(key: SettingKey<T>, row: SettingRow?): T = when (val stored = decode(key, row)) {
        StoredSetting.Absent -> key.default
        is StoredSetting.Value -> stored.value
        is StoredSetting.Unreadable -> {
            if (stored.reason == StoredSetting.Reason.AUTHENTICATION) dao.delete(key.name)
            report(key.name)
            key.default
        }
    }

    // The one decoding of a stored row, which changes nothing: what [read] and [tables] answer and what [valueOf] repairs.
    private fun <T> decode(key: SettingKey<T>, row: SettingRow?): StoredSetting<T> {
        if (row == null) return StoredSetting.Absent
        return try {
            StoredSetting.Value(json.decodeFromString(key.serializer, cipher.decrypt(row.payload, associatedData(key.name)).decodeToString()))
        } catch (e: AEADBadTagException) {
            StoredSetting.Unreadable(StoredSetting.Reason.AUTHENTICATION)
        } catch (e: IllegalArgumentException) {
            // Also covers kotlinx.serialization's SerializationException, which extends IllegalArgumentException.
            StoredSetting.Unreadable(StoredSetting.Reason.FORMAT)
        }
    }

    private suspend fun report(name: String) {
        if (reported.add(name)) onUnreadable(name)
    }

    private fun associatedData(name: String) = "settings/$name".encodeToByteArray()
}
