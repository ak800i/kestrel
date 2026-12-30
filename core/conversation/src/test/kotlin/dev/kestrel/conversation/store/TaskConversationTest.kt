package dev.kestrel.conversation.store

import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.ConversationSnapshot
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.testing.MemoryArchive
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TaskConversationTest {
    private val minute = 60_000L

    private fun conversation(name: Char, vararg commands: Long, open: Boolean = false) = ConversationSnapshot(
        ConversationId(name.toString().repeat(32)), commands.first(), commands.last() + 5 * minute, open, testMode = false,
        records = commands.mapIndexed { index, at -> CommandRecord(index + 1, at, InputChannel.TEXT, "command") },
    )

    private suspend fun TestScope.store(vararg conversations: ConversationSnapshot) =
        ArchivedConversationStore(MemoryArchive(), backgroundScope) {}.also { store -> conversations.forEach { store.save(it) } }

    @Test
    fun aTaskBelongsToTheConversationWhoseCommandCameRightBeforeIt() = runTest {
        // The first conversation was continued after the second, so its time holds the second's too.
        val continued = conversation('a', 10 * minute, 100 * minute)
        val between = conversation('b', 50 * minute)
        val open = conversation('c', 200 * minute, open = true)
        val store = store(continued, between, open)

        assertEquals(continued.id, store.startedBy(10 * minute + 2_000, sinceWall = 0))
        assertEquals(between.id, store.startedBy(50 * minute + 2_000, sinceWall = 0))
        assertEquals(continued.id, store.startedBy(100 * minute + 2_000, sinceWall = 0))
        assertEquals(open.id, store.startedBy(200 * minute + 2_000, sinceWall = 0))
    }

    @Test
    fun aTaskWhoseConversationIsGoneBelongsToNone() = runTest {
        val around = conversation('a', 10 * minute, 100 * minute)
        val deleted = conversation('b', 50 * minute)
        val store = store(around, deleted)
        store.delete(deleted.id)

        assertNull(store.startedBy(50 * minute + 2_000, sinceWall = 0))
        assertNull(store.startedBy(10 * minute + 2_000, sinceWall = 300 * minute))
    }
}
