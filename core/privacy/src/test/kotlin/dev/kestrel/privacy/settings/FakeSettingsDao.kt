package dev.kestrel.privacy.settings

import dev.kestrel.privacy.db.SettingRow
import dev.kestrel.privacy.db.SettingsDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** Mimics the SQL in [SettingsDao]; KestrelDatabaseTest checks the real queries on a device. */
internal class FakeSettingsDao : SettingsDao {
    val rows = MutableStateFlow<Map<String, SettingRow>>(emptyMap())

    override suspend fun get(name: String): SettingRow? = getNow(name)

    override fun observe(name: String): Flow<SettingRow?> = rows.map { it[name] }

    override suspend fun put(row: SettingRow) = putNow(row)

    override suspend fun delete(name: String): Int = deleteNow(name)

    override fun getNow(name: String): SettingRow? = rows.value[name]

    override fun putNow(row: SettingRow) {
        rows.value = rows.value + (row.name to row)
    }

    override fun deleteNow(name: String): Int {
        val existed = name in rows.value
        rows.value = rows.value - name
        return if (existed) 1 else 0
    }
}
