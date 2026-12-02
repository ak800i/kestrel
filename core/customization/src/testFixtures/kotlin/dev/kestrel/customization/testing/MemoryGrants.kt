package dev.kestrel.customization.testing

import dev.kestrel.customization.folder.GrantPort
import dev.kestrel.customization.folder.PersistedGrant

/** Kestrel's persisted grants in memory, for the JVM tests (plan 8D); [refuse] makes a take fail as a provider may. */
class MemoryGrants(vararg held: PersistedGrant) : GrantPort {
    private val grants = linkedMapOf<String, PersistedGrant>().apply { held.forEach { put(it.uri, it) } }

    var refuse = false

    /** Every take and release, in order, as `take <uri>` and `release <uri>`. */
    val calls = mutableListOf<String>()

    override suspend fun persisted(): List<PersistedGrant> = grants.values.toList()

    override suspend fun take(uri: String, read: Boolean, write: Boolean) {
        calls += "take $uri"
        if (refuse) throw SecurityException("The provider refused the grant")
        grants[uri] = PersistedGrant(uri, read, write)
    }

    override suspend fun release(uri: String) {
        calls += "release $uri"
        grants.remove(uri)
    }

    /** As the owner's "Remove access" or an uninstall of the provider does: the grant is gone without Kestrel. */
    fun revoke(uri: String) {
        grants.remove(uri)
    }
}
