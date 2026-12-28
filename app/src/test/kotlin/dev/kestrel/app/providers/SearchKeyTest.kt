package dev.kestrel.app.providers

import dev.kestrel.privacy.credentials.CredentialStore
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.providers.credentials.Credential
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import javax.crypto.KeyGenerator

/** The key of the web search service (D55), which everything works without. */
class SearchKeyTest {
    private val dao = MapCredentialsDao()
    private val cipher = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().let { key -> AesGcmFieldCipher { key } }
    private val key = SearchKey(StoredCredentials(CredentialStore(dao, cipher, dispatcher = Dispatchers.Unconfined)))

    @Test
    fun theKeyIsStoredEncryptedReplacedAndRemoved() = runTest {
        assertNull(key.read())
        key.save(Credential.ApiKey("test-key-1"))
        key.save(Credential.ApiKey("test-key-2"))

        assertEquals("test-key-2", key.read())
        assertEquals(listOf(SearchKey.ID), dao.ids())
        assertFalse(dao.rows.getValue(SearchKey.ID).payload.decodeToString().contains("test-key"))
        key.remove()
        assertNull(key.read())
        assertEquals(emptyList<String>(), dao.ids())
    }

    @Test
    fun thePageSeesOnlyWhetherAKeyIsSavedAndEachChangeOfIt() = runTest(UnconfinedTestDispatcher()) {
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { key.saved.toList(seen) }

        key.save(Credential.ApiKey("test-key-1"))
        key.remove()

        assertEquals(listOf(false, true, false), seen)
        assertFalse(key.saved.first())
    }
}
