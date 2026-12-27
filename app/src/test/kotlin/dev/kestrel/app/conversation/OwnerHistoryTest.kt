package dev.kestrel.app.conversation

import dev.kestrel.app.agent.MemorySettings
import dev.kestrel.app.customization.RecentContactsStore
import dev.kestrel.privacy.crypto.KeyErasure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/** "Delete history" as the conversations' archive runs it (spec 13.5 and D17; plan 8F), over settings in memory. */
class OwnerHistoryTest {
    private val reported = mutableListOf<String>()
    private var forgotten = 0

    // Behaviour 11 of plan 8F's Task 6: the found contacts go with the history, and only once the history went.
    @Test
    fun deletingTheHistoryTakesTheFoundContactsOnceTheHistoryWent() = runTest {
        val contacts = RecentContactsStore(MemorySettings.store())
        contacts.add(listOf("Ana Petrović"))
        var contactsWhileTheHistoryWent: List<String>? = null
        val history = OwnerHistory(
            deleteStored = {
                contactsWhileTheHistoryWent = contacts.names()
                KeyErasure.ERASED
            },
            foundContacts = contacts,
            forgetOutcome = { forgotten++ },
            report = { what, _ -> reported += what },
        )

        assertEquals(KeyErasure.ERASED, history.delete())

        assertEquals(listOf("Ana Petrović"), contactsWhileTheHistoryWent)
        assertEquals(emptyList<String>(), contacts.names())
        // The outcome's notification names a conversation that is gone.
        assertEquals(1, forgotten)
        assertEquals(emptyList<String>(), reported)
    }

    @Test
    fun aDeletionThatIsCancelledOrFailsLeavesTheFoundContacts() = runTest {
        val contacts = RecentContactsStore(MemorySettings.store())
        contacts.add(listOf("Ana Petrović"))
        fun history(failure: Exception) = OwnerHistory(deleteStored = { throw failure }, foundContacts = contacts, forgetOutcome = { forgotten++ }, report = { what, _ -> reported += what })

        assertThrows(CancellationException::class.java) { runBlocking { history(CancellationException("the deletion was cancelled")).delete() } }
        assertThrows(IOException::class.java) { runBlocking { history(IOException("nothing was deleted")).delete() } }

        assertEquals(listOf("Ana Petrović"), contacts.names())
        assertEquals(0, forgotten)
        assertEquals(emptyList<String>(), reported)
    }

    // Once the history went, a failure of the names' deletion is reported and not thrown; the next deletion takes them.
    @Test
    fun aFailedDeletionOfTheFoundContactsAfterTheHistoryIsReportedAndNotThrown() = runTest {
        var failing = false
        val contacts = RecentContactsStore(MemorySettings.store(beforePut = { if (failing) throw IOException("the settings are not writable") }))
        contacts.add(listOf("Ana Petrović"))
        failing = true
        val history = OwnerHistory(deleteStored = { KeyErasure.KEPT }, foundContacts = contacts, forgetOutcome = { forgotten++ }, report = { what, _ -> reported += what })

        assertEquals(KeyErasure.KEPT, history.delete())

        assertEquals(1, forgotten)
        assertEquals(listOf(OwnerHistory.CLEARING_CONTACTS), reported)
        assertEquals(listOf("Ana Petrović"), contacts.names())
    }
}
