package dev.kestrel.app.providers

import dev.kestrel.providers.credentials.Credential
import dev.kestrel.providers.credentials.CredentialVault
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * The owner's key for Brave's Search API (D55), a credential like the providers': encrypted in the [vault], never shown
 * again, logged or exported. The settings page saves and removes it, and only the web search reads it.
 */
internal class SearchKey(private val vault: CredentialVault) {
    private val changes = MutableStateFlow(0)

    /** Whether a key is stored, without reading it. */
    val saved: Flow<Boolean> = changes.map { vault.contains(ID) }.distinctUntilChanged()

    suspend fun save(key: Credential.ApiKey) {
        vault.write(ID, key)
        changes.update { it + 1 }
    }

    suspend fun remove() {
        vault.delete(ID)
        changes.update { it + 1 }
    }

    /** The key, or null when the owner has saved none or it cannot be read. */
    suspend fun read(): String? = (vault.read(ID) as? Credential.ApiKey)?.key

    companion object {
        const val ID = "web-search-brave"
    }
}
