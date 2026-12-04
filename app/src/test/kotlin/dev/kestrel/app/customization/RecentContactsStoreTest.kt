package dev.kestrel.app.customization

import dev.kestrel.app.agent.MemorySettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The contacts that recent tasks found (plan 8F, "Changes to the design" 11 and 12), over settings in memory. */
class RecentContactsStoreTest {
    private val contacts = RecentContactsStore(MemorySettings.store())

    // D32 item 44 of sub-project 5: the 20 newest names, newest first, one per name by Normalizer.
    @Test
    fun theTwentyNewestNamesStayNewestFirstAndOncePerName() = runTest {
        contacts.add((1..15).map { "Contact $it" })
        contacts.add(listOf("Ana Petrović", "contact 3"))
        contacts.add((16..21).map { "Contact $it" } + "ana petrovic")

        val names = contacts.names()

        assertEquals(20, names.size)
        assertEquals(listOf("ana petrovic", "Contact 21", "Contact 20"), names.take(3))
        assertEquals(1, names.count { it.lowercase().startsWith("ana") })
        assertEquals(1, names.count { it.equals("contact 3", ignoreCase = true) })
        assertTrue("Contact 1" !in names && "Contact 2" !in names)
    }

    // Spec 13.5 and D17 (plan 8F): "Delete history" takes the found contacts with the history, and only once the history
    // went: a deletion that is cancelled or fails leaves them.
    @Test
    fun deleteHistoryTakesTheFoundContactsWithTheHistoryAndLeavesThemWhenItIsCancelled() = runTest {
        val reported = mutableListOf<String>()
        contacts.add(listOf("Ana Petrović"))

        assertThrows(CancellationException::class.java) {
            kotlinx.coroutines.runBlocking { contacts.deletingHistory({ what, _ -> reported += what }) { throw CancellationException("the deletion was cancelled") } }
        }
        assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking { contacts.deletingHistory({ what, _ -> reported += what }) { throw IOException("nothing was deleted") } }
        }
        assertEquals(listOf("Ana Petrović"), contacts.names())

        var deleted = false
        val answer = contacts.deletingHistory({ what, _ -> reported += what }) {
            assertEquals(listOf("Ana Petrović"), contacts.names())
            deleted = true
            "erased"
        }

        assertEquals("erased", answer)
        assertTrue(deleted)
        assertEquals(emptyList<String>(), contacts.names())
        assertEquals(emptyList<String>(), reported)
    }
}
