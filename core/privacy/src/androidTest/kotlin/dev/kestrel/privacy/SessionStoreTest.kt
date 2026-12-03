package dev.kestrel.privacy

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.privacy.crypto.KeyErasure
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.crypto.KeystoreKeys
import dev.kestrel.privacy.customizations.PlainItem
import dev.kestrel.privacy.customizations.PlainUsage
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.settings.SettingKey
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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

    // Every session that a test opened, which the clean-up closes before it deletes the files, also when an assertion
    // failed before the test's own close.
    private val opened = mutableListOf<SessionStore>()

    // The owner's side of the comparison: Kestrel's schema in a file of this test's own, built only by the test that
    // compares, and closed and deleted after it, because other test classes close and delete the process's database
    // (PrivacyStoreTest).
    private var ownerDatabase: KestrelDatabase? = null

    private fun open(session: String): SessionStore = SessionStore.open(context, session).also { opened += it }

    private fun ownerStore(): PrivacyStore {
        val database = KestrelDatabase.build(Room.databaseBuilder(context, KestrelDatabase::class.java, OWNER_FILE)).also { ownerDatabase = it }
        return PrivacyStore(context, database)
    }

    @After
    fun cleanUp() = runBlocking {
        opened.forEach { it.close() }
        ownerDatabase?.let {
            it.close()
            context.deleteDatabase(OWNER_FILE)
        }
        for (session in listOf(first, second)) {
            context.deleteDatabase(SessionStore.fileName(session))
            KeystoreErasableKey.of(KeystoreKeys.evaluationSettingsKey(session)).erase()
            KeystoreErasableKey.of(KeystoreKeys.evaluationStoreKey(session)).erase()
        }
    }

    @Test
    fun aSessionsStorageIsItsOwnAndItsCloseDeletesItsFileAndErasesItsKey() = runBlocking {
        val setting = SettingKey("test.session", Int.serializer(), 0)
        val owner = ownerStore()
        owner.settings.set(setting, 1)
        val one = open(first)
        val two = open(second)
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
    }

    // The whole-plan review of plan 8D, M6: a release lets an instance go as a process's end does: its next use is refused,
    // and its close does nothing, while the session's file, its data and its keys stay for the next instance.
    @Test
    fun aReleasedInstanceIsRefusedAndTheNextInstanceReadsTheSameSession() = runBlocking {
        val setting = SettingKey("test.session", Int.serializer(), 0)
        val before = open(first)
        before.settings.set(setting, 7)

        before.release()
        val refused = assertThrows(IllegalStateException::class.java) { runBlocking { before.settings.get(setting) } }
        before.close()

        assertEquals("This evaluation session's storage is closed", refused.message)
        assertTrue(first in SessionStore.sessions(context))
        assertEquals(7, open(first).settings.get(setting))
    }

    // Main spec 22.9.1: a close that stopped after the file went and before its key was erased is finished at the next start.
    @Test
    fun aKeyWhoseSessionsFileIsGoneIsErasedAtTheNextStartAndALiveSessionsKeyStays() = runBlocking {
        val live = open(second)
        live.customizations.write { it.putItem(PlainItem("i1", "instructions", "active", 1, byteArrayOf(1))) }
        KeystoreKeys.getOrCreate(KeystoreKeys.evaluationSettingsKey(first))
        KeystoreKeys.getOrCreate(KeystoreKeys.evaluationStoreKey(first))

        assertEquals(2, SessionStore.eraseOrphanKeys(context))

        assertNull(KeystoreKeys.find(KeystoreKeys.evaluationSettingsKey(first)))
        assertNull(KeystoreKeys.find(KeystoreKeys.evaluationStoreKey(first)))
        assertTrue(KeystoreKeys.find(KeystoreKeys.evaluationStoreKey(second)) != null)
        assertArrayEquals(byteArrayOf(1), live.customizations.read { it.item("i1") }!!.payload)
    }

    // Review C1: the session's settings have a key of their own, which neither the store's first write in a process nor
    // the session's "Delete all customizations" erases; the store's key is the erasable one, as the owner's is.
    @Test
    fun aSessionsSettingsSurviveItsStoresFirstWriteAndItsDeleteAll() = runBlocking {
        val setting = SettingKey("test.session", Int.serializer(), 0)
        val session = open(first)
        session.settings.set(setting, 7)

        session.customizations.write { it.putItem(PlainItem("i1", "instructions", "active", 1, byteArrayOf(1))) }
        assertEquals(7, session.settings.get(setting))
        assertEquals(KeyErasure.ERASED, session.customizations.deleteAll {})

        assertEquals(7, session.settings.get(setting))
        assertNull(KeystoreKeys.find(KeystoreKeys.evaluationStoreKey(first)))
        assertTrue(KeystoreKeys.find(KeystoreKeys.evaluationSettingsKey(first)) != null)
    }

    // Review M2 of plan 8C's Task 5: a second close does nothing, and a use after the close fails clearly, so that nothing
    // opens the file or makes the keys again.
    @Test
    fun aSecondCloseDoesNothingAndAUseAfterTheCloseFails() = runBlocking {
        val session = open(first)
        session.customizations.write { it.putItem(PlainItem("i1", "instructions", "active", 1, byteArrayOf(1))) }
        assertTrue(first in SessionStore.sessions(context))

        session.close()
        session.close()

        assertFalse(SessionStore.fileName(first) in context.databaseList())
        assertNull(KeystoreKeys.find(KeystoreKeys.evaluationSettingsKey(first)))
        assertNull(KeystoreKeys.find(KeystoreKeys.evaluationStoreKey(first)))
        assertThrows(IllegalStateException::class.java) { session.settings }
        assertThrows(IllegalStateException::class.java) { session.customizations }
        assertThrows(IllegalStateException::class.java) { runBlocking { session.closing() } }
        assertFalse(SessionStore.fileName(first) in context.databaseList())
    }

    // Review I1 of plan 8C's Task 12: a round keeps the session's stores, and its uses after the close fail before they
    // touch the file or a key, so that neither comes back.
    @Test
    fun aStoreKeptPastTheCloseFailsAndMakesNeitherTheFileNorAKeyAgain() = runBlocking {
        val setting = SettingKey("test.session", Int.serializer(), 0)
        val session = open(first)
        val settings = session.settings
        val customizations = session.customizations
        settings.set(setting, 7)
        customizations.write { it.putItem(PlainItem("i1", "instructions", "active", 1, byteArrayOf(1))) }

        session.close()

        assertThrows(IllegalStateException::class.java) { runBlocking { settings.set(setting, 8) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { settings.get(setting) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { customizations.write { it.putItem(PlainItem("i2", "instructions", "active", 1, byteArrayOf(2))) } } }
        assertThrows(IllegalStateException::class.java) { runBlocking { customizations.read { it.items() } } }
        assertFalse(SessionStore.fileName(first) in context.databaseList())
        assertNull(KeystoreKeys.find(KeystoreKeys.evaluationSettingsKey(first)))
        assertNull(KeystoreKeys.find(KeystoreKeys.evaluationStoreKey(first)))
    }

    // Plan 8E: the conversion's write commits the store's rows and the settings together, in the session's own file.
    @Test
    fun aWriteWithTheSettingsCommitsBoth() = runBlocking {
        val session = open(first)

        session.customizations.writeWithSettings { tables, settings ->
            tables.putUsage(PlainUsage("u1", "x".encodeToByteArray()))
            settings.set(MARKER, true)
        }

        assertTrue(session.settings.get(MARKER))
        session.customizations.read { tables -> assertTrue(tables.usage("u1")?.payload != null) }
    }

    // Spec 22.5.6: a conversion that ends inside its transaction leaves neither the store's rows nor the settings' changes.
    @Test
    fun aWriteWithTheSettingsThatFailsLeavesNeither() = runBlocking {
        val session = open(first)
        session.settings.set(OLD, true)

        val failed = runCatching {
            session.customizations.writeWithSettings { tables, settings ->
                tables.putUsage(PlainUsage("u1", "x".encodeToByteArray()))
                settings.delete(OLD)
                settings.set(MARKER, true)
                error("the process ended")
            }
        }

        assertTrue(failed.isFailure)
        assertTrue(session.settings.get(OLD))
        assertFalse(session.settings.get(MARKER))
        session.customizations.read { tables -> assertNull(tables.usage("u1")) }
    }

    private companion object {
        const val OWNER_FILE = "session-store-test-owner.db"
        val MARKER = SettingKey("customization-converted-test", Boolean.serializer(), false)
        val OLD = SettingKey("memory-facts-test", Boolean.serializer(), false)
    }
}
