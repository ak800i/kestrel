package dev.kestrel.privacy

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.privacy.crypto.KeyErasure
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.crypto.KeystoreKeys
import dev.kestrel.privacy.customizations.PlainItem
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.settings.SettingKey
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An evaluation session's own storage (main spec 22.9.1; plan 8C): its own file and key, isolated from Kestrel's database
 * and from another session's, and gone with its key after its close. It runs in this library's test app.
 */
@RunWith(AndroidJUnit4::class)
class SessionStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val first = "a1b2c3d4e5f60718"
    private val second = "0123456789abcdef"

    // The owner's side of the comparison: Kestrel's schema in a file of this test's own, which it closes and deletes,
    // because other test classes close and delete the process's database (PrivacyStoreTest).
    private val ownerDatabase = KestrelDatabase.build(Room.databaseBuilder(context, KestrelDatabase::class.java, OWNER_FILE))

    @After
    fun cleanUp() = runBlocking {
        ownerDatabase.close()
        context.deleteDatabase(OWNER_FILE)
        for (session in listOf(first, second)) {
            context.deleteDatabase(SessionStore.fileName(session))
            KeystoreErasableKey.of(KeystoreKeys.evaluationSettingsKey(session)).erase()
            KeystoreErasableKey.of(KeystoreKeys.evaluationStoreKey(session)).erase()
        }
    }

    @Test
    fun aSessionsStorageIsItsOwnAndItsCloseDeletesItsFileAndErasesItsKey() = runBlocking {
        val setting = SettingKey("test.session", Int.serializer(), 0)
        val owner = PrivacyStore(context, ownerDatabase)
        owner.settings.set(setting, 1)
        val one = SessionStore.open(context, first)
        val two = SessionStore.open(context, second)
        one.settings.set(setting, 7)
        one.customizations.write { it.putItem(PlainItem("i1", "instructions", "active", 1, byteArrayOf(1))) }

        assertEquals(7, one.settings.get(setting))
        assertEquals(0, two.settings.get(setting))
        assertEquals(1, owner.settings.get(setting))
        assertNull(two.customizations.read { it.item("i1") })
        assertNull(owner.customizations.read { it.item("i1") })
        assertTrue(first in SessionStore.sessions(context))

        one.close()

        assertFalse(SessionStore.fileName(first) in context.databaseList())
        assertNull(KeystoreKeys.find(KeystoreKeys.evaluationSettingsKey(first)))
        assertNull(KeystoreKeys.find(KeystoreKeys.evaluationStoreKey(first)))
        assertEquals(1, owner.settings.get(setting))
        assertTrue(first !in SessionStore.sessions(context))
        two.close()
    }

    // Main spec 22.9.1: a close that stopped after the file went and before its key was erased is finished at the next start.
    @Test
    fun aKeyWhoseSessionsFileIsGoneIsErasedAtTheNextStartAndALiveSessionsKeyStays() = runBlocking {
        val live = SessionStore.open(context, second)
        live.customizations.write { it.putItem(PlainItem("i1", "instructions", "active", 1, byteArrayOf(1))) }
        KeystoreKeys.getOrCreate(KeystoreKeys.evaluationSettingsKey(first))
        KeystoreKeys.getOrCreate(KeystoreKeys.evaluationStoreKey(first))

        assertEquals(2, SessionStore.eraseOrphanKeys(context))

        assertNull(KeystoreKeys.find(KeystoreKeys.evaluationSettingsKey(first)))
        assertNull(KeystoreKeys.find(KeystoreKeys.evaluationStoreKey(first)))
        assertTrue(KeystoreKeys.find(KeystoreKeys.evaluationStoreKey(second)) != null)
        assertArrayEquals(byteArrayOf(1), live.customizations.read { it.item("i1") }!!.payload)
        live.close()
    }

    // Review C1: the session's settings have a key of their own, which neither the store's first write in a process nor
    // the session's "Delete all customizations" erases; the store's key is the erasable one, as the owner's is.
    @Test
    fun aSessionsSettingsSurviveItsStoresFirstWriteAndItsDeleteAll() = runBlocking {
        val setting = SettingKey("test.session", Int.serializer(), 0)
        val session = SessionStore.open(context, first)
        session.settings.set(setting, 7)

        session.customizations.write { it.putItem(PlainItem("i1", "instructions", "active", 1, byteArrayOf(1))) }
        assertEquals(7, session.settings.get(setting))
        assertEquals(KeyErasure.ERASED, session.customizations.deleteAll())

        assertEquals(7, session.settings.get(setting))
        assertNull(KeystoreKeys.find(KeystoreKeys.evaluationStoreKey(first)))
        assertTrue(KeystoreKeys.find(KeystoreKeys.evaluationSettingsKey(first)) != null)
        session.close()
    }

    private companion object {
        const val OWNER_FILE = "session-store-test-owner.db"
    }
}
