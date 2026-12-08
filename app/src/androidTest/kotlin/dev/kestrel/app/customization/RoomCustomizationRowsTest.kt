package dev.kestrel.app.customization

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.StagedFile
import dev.kestrel.customization.testing.testStore
import dev.kestrel.privacy.PrivacyStore
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.customizations.CustomizationArchiveStore
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.settings.SettingsStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore

/**
 * The store of customizations on the real encrypted tables and the device's Keystore (main spec 22.3.2 and 22.3.8; plan
 * 8C). It uses a database in memory and a test key, never Kestrel's own, and made-up texts only.
 */
@RunWith(AndroidJUnit4::class)
class RoomCustomizationRowsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "kestrel.test.customizations.${System.nanoTime()}"
    private val settingsAlias = "$alias.settings"
    private val database = Room.inMemoryDatabaseBuilder(context, KestrelDatabase::class.java).build()
    private val archive = CustomizationArchiveStore(database.customizationDao(), PrivacyStore.transactionsOf(database), KeystoreErasableKey.of(alias), SettingsStore(database.settingsDao(), AesGcmFieldCipher { KeystoreErasableKey.of(settingsAlias).get() }))
    private val store = testStore(CustomizationContext.Owner, RoomCustomizationRows(archive), System::currentTimeMillis)

    @After
    fun cleanUp() {
        database.close()
        KeystoreErasableKey.of(alias).erase()
        KeystoreErasableKey.of(settingsAlias).erase()
    }

    private fun ByteArray.holds(text: String) = decodeToString(throwOnInvalidSequence = false).contains(text)

    // Spec 22.3.2: the store's rows travel through the encrypted tables, and no table holds a file's text or path in plain.
    @Test
    fun theStoreTravelsThroughTheEncryptedTablesAndNoTableHoldsItsText() = runBlocking {
        val own = store.save(OwnEdit(null, TRAVEL, "---\ndescription: Trips.\n---\nBook with $MARK.\n", base = null)) as ChangeResult.Done
        val staged = store.stage("trips.zip", listOf(StagedFile(OTHER, "---\ndescription: Other $MARK.\n---\nOther.\n".encodeToByteArray())))
        val pending = store.view().pending.single()
        val approved = store.approve(store.review(pending.id)!!.ref) as ChangeResult.Done

        val view = store.view()
        assertEquals(listOf(OTHER, TRAVEL), view.items.map { it.path }.sorted())
        assertEquals(0, view.unreadable)
        assertEquals(listOf(OTHER), staged.staged)
        val pinned = store.pinned(store.pin()).map { (path, revision) -> path to revision.content.decodeToString() }.toMap()
        assertTrue(pinned.getValue(TRAVEL).contains(MARK))
        assertTrue(pinned.getValue(OTHER).contains(MARK))
        assertEquals(setOf(own.revision, approved.revision), store.pin().revisions.toSet())

        val dao = database.customizationDao()
        val payloads = dao.items().map { it.payload } + dao.revisions().map { it.payload }
        assertEquals(4, payloads.size)
        assertFalse(payloads.any { it.holds(MARK) || it.holds("travel.instructions") })
    }

    // Spec 22.3.8: "Delete all customizations" empties the four tables, and then erases the key.
    @Test
    fun deleteAllEmptiesTheTablesAndErasesTheKey() = runBlocking {
        store.save(OwnEdit(null, TRAVEL, "---\ndescription: Trips.\n---\nA\n", base = null))
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertTrue(keys.containsAlias(alias))
        assertFalse(database.customizationDao().isEmpty())

        assertTrue(store.deleteAll())

        assertTrue(database.customizationDao().isEmpty())
        assertFalse(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(alias))
        assertEquals(emptyList<Any>(), store.view().items)
    }

    private companion object {
        const val MARK = "Kestrel-rows-7Q2"
        const val TRAVEL = "instructions/travel.instructions.md"
        const val OTHER = "instructions/other.instructions.md"
    }
}
