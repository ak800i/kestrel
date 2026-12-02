package dev.kestrel.app.customization.folder

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import dev.kestrel.customization.folder.GrantPort
import dev.kestrel.customization.folder.PersistedGrant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Kestrel's persisted grants through the ContentResolver (spec 22.4.2; B76, B82; plan 8D). */
internal class SafGrants(private val resolver: ContentResolver) : GrantPort {
    override suspend fun persisted(): List<PersistedGrant> = withContext(Dispatchers.IO) {
        resolver.persistedUriPermissions.map { PersistedGrant(it.uri.toString(), it.isReadPermission, it.isWritePermission) }
    }

    // Android's guide (B76): only the read and write flags that the picker's result returned.
    override suspend fun take(uri: String, read: Boolean, write: Boolean) = withContext(Dispatchers.IO) {
        val flags = (if (read) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or (if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        resolver.takePersistableUriPermission(Uri.parse(uri), flags)
    }

    override suspend fun release(uri: String) = withContext(Dispatchers.IO) {
        val parsed = Uri.parse(uri)
        val held = resolver.persistedUriPermissions.firstOrNull { it.uri == parsed } ?: return@withContext
        val flags = (if (held.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or (if (held.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        resolver.releasePersistableUriPermission(parsed, flags)
    }

    override fun toString(): String = "SafGrants"
}
