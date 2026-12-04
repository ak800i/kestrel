package dev.kestrel.app.customization

import dev.kestrel.app.agent.MemorySettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
