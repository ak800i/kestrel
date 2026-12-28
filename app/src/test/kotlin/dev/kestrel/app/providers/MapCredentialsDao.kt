package dev.kestrel.app.providers

import dev.kestrel.privacy.db.CredentialRow
import dev.kestrel.privacy.db.CredentialsDao

/** The credentials' table in memory, for the JVM tests. */
internal class MapCredentialsDao : CredentialsDao {
    val rows = sortedMapOf<String, CredentialRow>()

    override suspend fun get(id: String): CredentialRow? = rows[id]

    override suspend fun put(row: CredentialRow) {
        rows[row.id] = row
    }

    override suspend fun delete(id: String): Int = if (rows.remove(id) != null) 1 else 0

    override suspend fun ids(): List<String> = rows.keys.toList()
}
