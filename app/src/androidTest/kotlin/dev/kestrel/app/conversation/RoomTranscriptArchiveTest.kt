package dev.kestrel.app.conversation

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.store.ArchiveChange
import dev.kestrel.conversation.store.ArchiveHeader
import dev.kestrel.conversation.store.ArchiveRow
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.OwnerLineKind
import dev.kestrel.conversation.transcript.PendingEvent
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.conversation.transcript.TranscriptStore
import dev.kestrel.privacy.conversations.ConversationArchiveStore
import dev.kestrel.privacy.conversations.TurnEventArchiveStore
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.db.KestrelDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The transcript's port on the real encrypted table and the device's Keystore (spec 22.2.3; plan 8A), beside the
 * conversations' archive on the same database. It uses a database in memory and a test key, never Kestrel's own, and
 * made-up texts only.
 */
@RunWith(AndroidJUnit4::class)
class RoomTranscriptArchiveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "kestrel.test.conversations.${System.nanoTime()}"
    private val database = Room.inMemoryDatabaseBuilder(context, KestrelDatabase::class.java).build()
    private val conversations = ConversationArchiveStore(database.conversationDao(), KeystoreErasableKey.of(alias))
    private val archive = RoomRecordArchive(conversations) { conversations.deleteAll() }
    private val transcript = TranscriptStore(
        RoomTranscriptArchive(TurnEventArchiveStore(database.turnEventDao(), KeystoreErasableKey.of(alias), database.conversationDao()::isEmpty)),
    )
    private val id = ConversationId("0123456789abcdef0123456789abcdef")

    @After
    fun cleanUp() {
        database.close()
        KeystoreErasableKey.of(alias).erase()
    }

    @Test
    fun anEventTravelsEncryptedThroughTheTableAndGoesWithItsConversation() = runBlocking {
        archive.write(ArchiveChange(rows = listOf(ArchiveRow(ArchiveHeader(id.value, 10, 20, open = false, commands = 1), "{}".encodeToByteArray()))))
        val line = TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, "Пошаљи Мили поруку 🙂", InputChannel.VOICE)

        assertEquals(listOf(1L), transcript.append(id, listOf(PendingEvent(id, 1, line, atWall = 30))))

        val summary = transcript.page(id).single()
        assertEquals(EventKind.OWNER_LINE, summary.kind)
        assertEquals("Пошаљи Мили поруку 🙂", summary.summary!!.text)
        assertEquals(line, (transcript.details(id, 1) as EventDetails.Readable).event)
        assertFalse(database.turnEventDao().page(id.value, 0, 10).single().summary.decodeToString(throwOnInvalidSequence = false).contains("Мили"))

        archive.write(ArchiveChange(deleted = setOf(id.value)))

        assertTrue(transcript.page(id).isEmpty())
        assertEquals(EventDetails.Gone, transcript.details(id, 1))
        assertNull(transcript.append(id, listOf(PendingEvent(id, 1, line, atWall = 40))))
        assertTrue(transcript.page(id).isEmpty())
    }
}
