package dev.kestrel.app.conversation

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.customization.RecentContactsStore
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.ConversationSnapshot
import dev.kestrel.conversation.store.ArchivedConversationStore
import dev.kestrel.privacy.conversations.ConversationArchiveStore
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore

/**
 * "Delete history" as the app's archive runs it (spec 13.5 and D17; plan 8F, Task 6, behaviour 11; fix 92), through
 * [OwnerHistory.archive], which AppGraph's archive is too, on the real encrypted tables and the device's Keystore, but on a
 * database in memory and test keys of its own: on the owner's graph it would delete his past conversations, his logs and
 * his found contacts. Made-up names only.
 */
@RunWith(AndroidJUnit4::class)
class OwnerHistoryDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "kestrel.test.history.${System.nanoTime()}"
    private val settingsAlias = "$alias.settings"
    private val database = KestrelDatabase.build(Room.inMemoryDatabaseBuilder(context, KestrelDatabase::class.java))
    private val table = ConversationArchiveStore(database.conversationDao(), KeystoreErasableKey.of(alias))
    private val settings = SettingsStore(database.settingsDao(), AesGcmFieldCipher { KeystoreErasableKey.of(settingsAlias).get() })
    private val foundContacts = RecentContactsStore(settings)
    private val reported = mutableListOf<String>()

    @After
    fun cleanUp() {
        database.close()
        KeystoreErasableKey.of(alias).erase()
        KeystoreErasableKey.of(settingsAlias).erase()
    }

    @Test
    fun deleteHistoryDeletesTheConversationsTheirKeyAndThenTheFoundContacts() = runBlocking {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val archive = OwnerHistory.archive(table, { table.deleteAll() }, foundContacts, forgetOutcome = {}) { what, _ -> reported += what }
        val store = ArchivedConversationStore(archive, this) {}
        val past = ConversationSnapshot(ConversationId.random(), openedAtWall = 10, lastWall = 20, open = true, testMode = true)
        val current = ConversationSnapshot(ConversationId.random(), openedAtWall = 30, lastWall = 40, open = true, testMode = true)
        store.save(past)
        store.save(current)
        foundContacts.add(listOf("Kestrel History Test A", "Kestrel History Test B"))
        assertEquals(listOf(past.id), store.list().map { it.id })
        assertTrue(keyStore.containsAlias(alias))

        store.deleteAll()

        assertNull(store.open())
        assertTrue(store.list().isEmpty())
        assertTrue(table.closedIds().isEmpty())
        assertNull(table.open())
        assertFalse(keyStore.containsAlias(alias))
        assertEquals(StoredSetting.Value(emptyList<String>()), settings.read(SettingKeys.FOUND_CONTACTS))
        assertEquals(emptyList<String>(), reported)
    }
}
