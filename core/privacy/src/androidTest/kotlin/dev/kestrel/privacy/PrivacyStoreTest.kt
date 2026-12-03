package dev.kestrel.privacy

import android.content.pm.PackageManager
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.privacy.crypto.KeystoreKeys
import dev.kestrel.privacy.conversations.ConversationChange
import dev.kestrel.privacy.conversations.ConversationHeader
import dev.kestrel.privacy.conversations.IndexUpdate
import dev.kestrel.privacy.conversations.PlainConversation
import dev.kestrel.privacy.conversations.PlainTurnEvent
import dev.kestrel.privacy.conversations.StoredConversation
import dev.kestrel.privacy.conversations.StoredShard
import dev.kestrel.privacy.conversations.StoredTurnDetails
import dev.kestrel.privacy.customizations.PlainItem
import dev.kestrel.privacy.customizations.PlainUsage
import dev.kestrel.privacy.crypto.KeyErasure
import dev.kestrel.privacy.db.ConversationRow
import dev.kestrel.privacy.db.IndexRowUpdate
import dev.kestrel.privacy.db.CredentialRow
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind
import dev.kestrel.privacy.settings.SettingKey
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.serializer
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

@RunWith(AndroidJUnit4::class)
class PrivacyStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = PrivacyStore(context)

    @Test
    fun aSettingChangedThroughAnotherStoreReachesTheObserver() = runBlocking {
        // A test-only name, so that the real safety settings keep test mode on during all testing (D25).
        val key = SettingKey("test.shared.${System.nanoTime()}", Int.serializer(), 0)
        val other = PrivacyStore(context)
        val values = Channel<Int>(Channel.UNLIMITED)
        val observer = launch { store.settings.observe(key).collect { values.send(it) } }
        try {
            withTimeout(5_000) {
                assertEquals(0, values.receive())
                other.settings.set(key, 7)
                assertEquals(7, values.receive())
            }
        } finally {
            observer.cancel()
        }
    }

    // Main spec 22.3.2 and 22.3.8; plan 8C: the store of customizations is under its own key, "delete history" leaves it,
    // and "Delete all customizations" takes its rows and erases its key. This library's test app has its own database.
    @Test
    fun theCustomizationsHaveTheirOwnKeyWhichDeleteAllErasesAndDeleteHistoryLeaves() = runBlocking {
        store.customizations.write { tables ->
            tables.putItem(PlainItem("test-item", "instructions", "active", 1, "Ambar at 8".encodeToByteArray()))
            tables.putUsage(PlainUsage("test-usage", byteArrayOf(4)))
        }
        assertTrue(KeystoreKeys.find(KeystoreKeys.CUSTOMIZATIONS_KEY) != null)
        val database = KestrelDatabase.get(context)
        assertFalse(database.customizationDao().item("test-item")!!.payload.decodeToString(throwOnInvalidSequence = false).contains("Ambar"))

        store.deleteHistory()

        assertArrayEquals("Ambar at 8".encodeToByteArray(), store.customizations.read { it.item("test-item") }!!.payload)

        assertEquals(KeyErasure.ERASED, store.customizations.deleteAll {})

        assertNull(KeystoreKeys.find(KeystoreKeys.CUSTOMIZATIONS_KEY))
        assertTrue(database.customizationDao().isEmpty())
        assertNull(store.customizations.read { it.item("test-item") })
    }

    @Test
    fun anUnreadableSettingIsRecordedInTheActivityLog() = runBlocking {
        val name = "test.unreadable.${System.nanoTime()}"
        store.logs.deleteHistory()
        store.settings.set(SettingKey(name, Int.serializer(), 0), 7)

        // The stored JSON is the number 7, which cannot be read as text.
        assertEquals("fallback", store.settings.get(SettingKey(name, String.serializer(), "fallback")))

        val entry = store.logs.activity().single()
        assertEquals(ActivityKind.ERROR, entry.event.kind)
        assertEquals("The setting '$name' could not be read, so Kestrel uses its default", entry.event.text)
    }

    @Test
    fun credentialsUseTheirOwnKeyAndAnUnreadableOneStaysOutOfTheActivityLog() = runBlocking {
        // Test IDs, in this library's own test app, whose Keystore and database are not Kestrel's (design D15).
        val id = "test-credential-${System.nanoTime()}"
        val copy = "$id-copy"
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        // So that the key below is the one that this store made; only this test app's own test credentials used it.
        keyStore.deleteEntry(KeystoreKeys.CREDENTIALS_KEY)
        val before = store.logs.activity().size
        try {
            store.credentials.put(id, "key".encodeToByteArray())

            val key = keyStore.getKey(KeystoreKeys.CREDENTIALS_KEY, null) as SecretKey
            val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java) as KeyInfo
            if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)) {
                assertEquals(KeyProperties.SECURITY_LEVEL_STRONGBOX, info.securityLevel)
            } else {
                assertNotEquals(KeyProperties.SECURITY_LEVEL_STRONGBOX, info.securityLevel)
            }

            val dao = KestrelDatabase.get(context).credentialsDao()
            dao.put(CredentialRow(copy, dao.get(id)!!.payload))
            assertNull(store.credentials.get(copy))
            assertEquals(before, store.logs.activity().size)
        } finally {
            store.credentials.delete(id)
            store.credentials.delete(copy)
        }
    }

    // Design 9.1 and 9.7 of sub-project 7, in this library's own test app, whose Keystore and database are not
    // Kestrel's: "delete history" deletes both logs, the conversations and the index, and then erases the
    // conversations' own key.
    @Test
    fun deleteHistoryDeletesTheLogsTheConversationsAndTheIndexAndThenErasesTheirKey() = runBlocking {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val header = ConversationHeader("test-conversation-${System.nanoTime()}", 1, 2, open = false, commands = 1)
        try {
            store.logs.append(ActivityEvent(ActivityKind.NOTE, "a test note"))
            store.conversations.write(ConversationChange(listOf(PlainConversation(header, "first".encodeToByteArray())), emptyList(), IndexUpdate.Update(mapOf("0" to byteArrayOf(1)), emptySet())))
            assertTrue(keyStore.containsAlias(KeystoreKeys.CONVERSATIONS_KEY))

            assertEquals(KeyErasure.ERASED, store.deleteHistory())

            assertTrue(store.logs.activity().isEmpty())
            assertTrue(store.conversations.read(listOf(header.id)).isEmpty())
            assertTrue(store.conversations.shards().isEmpty())
            assertFalse(keyStore.containsAlias(KeystoreKeys.CONVERSATIONS_KEY))
            store.conversations.write(ConversationChange(listOf(PlainConversation(header, "second".encodeToByteArray())), emptyList(), IndexUpdate.Keep))
            val read = store.conversations.read(listOf(header.id)).single() as StoredConversation.Readable
            assertEquals("second", read.payload.decodeToString())
        } finally {
            store.deleteHistory()
        }
    }

    // Plan 8A, in this library's own test app, whose Keystore and database are not Kestrel's: the transcript's events travel
    // encrypted under the conversations' key, and "delete history" takes them in its transaction, before it erases the key.
    @Test
    fun theTranscriptTravelsEncryptedUnderTheConversationsKeyAndDeleteHistoryTakesIt() = runBlocking {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val header = ConversationHeader("test-conversation-${System.nanoTime()}", 1, 2, open = false, commands = 1)
        val event = PlainTurnEvent(
            "test-event-${System.nanoTime()}", header.id, command = 1, runId = null, kind = "owner-line", atMillis = 3,
            summary = "Ambar at 8".encodeToByteArray(), details = "Ambar at 8, the whole step".encodeToByteArray(),
        )
        try {
            store.conversations.write(ConversationChange(listOf(PlainConversation(header, "{}".encodeToByteArray())), emptyList(), IndexUpdate.Keep))
            assertEquals(listOf(1L), store.transcript.append(header.id, listOf(event), detailsLimit = 1_000_000))

            assertEquals("Ambar at 8", store.transcript.page(header.id, afterSeq = 0, limit = 10).single().summary!!.decodeToString())
            assertEquals("Ambar at 8, the whole step", (store.transcript.details(header.id, 1) as StoredTurnDetails.Readable).details.decodeToString())
            val raw = KestrelDatabase.get(context).turnEventDao().page(header.id, 0, 10).single()
            assertFalse(raw.summary.decodeToString(throwOnInvalidSequence = false).contains("Ambar"))

            assertEquals(KeyErasure.ERASED, store.deleteHistory())

            assertTrue(store.transcript.page(header.id, afterSeq = 0, limit = 10).isEmpty())
            assertFalse(keyStore.containsAlias(KeystoreKeys.CONVERSATIONS_KEY))
        } finally {
            store.deleteHistory()
        }
    }

    // A conversation or a shard larger than Android's cursor window (2 MB) is read in pieces and decrypts whole.
    @Test
    fun aConversationAndAShardLargerThanTheCursorWindowReadBack() = runBlocking {
        val header = ConversationHeader("test-conversation-${System.nanoTime()}", 1, 2, open = true, commands = 1)
        val payload = ByteArray(5 * 1024 * 1024) { ('a'.code + it % 26).toByte() }
        val shard = ByteArray(3 * 1024 * 1024) { (it % 251).toByte() }
        try {
            store.conversations.write(ConversationChange(listOf(PlainConversation(header, payload)), emptyList(), IndexUpdate.Update(mapOf("0" to shard), emptySet())))

            assertArrayEquals(payload, (store.conversations.open() as StoredConversation.Readable).payload)
            assertArrayEquals(payload, (store.conversations.read(listOf(header.id)).single() as StoredConversation.Readable).payload)
            assertArrayEquals(shard, (store.conversations.shards().single() as StoredShard.Readable).payload)
        } finally {
            store.deleteHistory()
        }
    }

    // Design 9.2 of sub-project 7: the activity log names the kind, never the conversation's id or words.
    @Test
    fun aConversationInAnUnknownFormatIsKeptAndRecordedInTheActivityLogByItsKindOnly() = runBlocking {
        val id = "test-conversation-${System.nanoTime()}"
        store.logs.deleteHistory()
        val dao = KestrelDatabase.get(context).conversationDao()
        try {
            // A later version's ciphertext: its first byte names a format that this version does not know.
            dao.write(listOf(ConversationRow(id, 1, 2, open = false, commands = 1, payload = byteArrayOf(2) + ByteArray(40))), emptyList(), IndexRowUpdate.Keep)

            assertTrue(store.conversations.read(listOf(id)).single() is StoredConversation.UnknownFormat)

            assertEquals(listOf(id), dao.rows(listOf(id)).map { it.id })
            val entry = store.logs.activity().single()
            assertEquals(ActivityKind.ERROR, entry.event.kind)
            assertEquals("A past conversation is in a format that this version of Kestrel cannot read, so Kestrel keeps it", entry.event.text)
        } finally {
            store.conversations.write(ConversationChange(emptyList(), listOf(id), IndexUpdate.Keep))
        }
    }

    companion object {
        /**
         * The tests open this test app's own database file, as PrivacyStore does, and it is deleted after them, so that a
         * later run of these tests from a build whose database has an older version does not find a newer one. The
         * process's database is closed first, because SQLite cannot write to a file that was deleted while it was open.
         */
        @JvmStatic
        @AfterClass
        fun deleteTheTestAppsDatabase() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            KestrelDatabase.get(context).close()
            context.deleteDatabase(KestrelDatabase.FILE_NAME)
        }
    }
}
