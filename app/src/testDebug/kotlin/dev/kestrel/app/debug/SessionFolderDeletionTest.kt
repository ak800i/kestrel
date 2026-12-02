package dev.kestrel.app.debug

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.FileNotFoundException

/** What the provider's answer to the deletion of a session's folder means to its cleanup (plan 8D, the fix round after Task 11, M2). */
class SessionFolderDeletionTest {
    private fun deleted(answer: () -> Boolean): Boolean = runBlocking { SessionFolder.deleted { answer() } }

    // The provider's own answer, and a folder that it no longer finds, which is gone.
    @Test
    fun theProvidersAnswerAndAMissingFolderAreTheDeletionsAnswer() {
        assertEquals(true, deleted { true })
        assertEquals(false, deleted { false })
        assertEquals(true, deleted { throw FileNotFoundException("gone") })
    }

    // Any other failure of the provider is a deletion that did not happen: the step waits, and the close is partial,
    // instead of an error that would stop the hook's close and every later session's close at the next start.
    @Test
    fun theProvidersOtherFailuresAreADeletionThatDidNotHappen() {
        val failures = listOf(SecurityException("no grant"), UnsupportedOperationException("no delete"), IllegalArgumentException("not a child"), IllegalStateException("provider"))
        for (failure in failures) assertEquals(failure.javaClass.simpleName, false, deleted { throw failure })
    }

    // A cancellation is never taken for an answer.
    @Test
    fun aCancellationIsThrown() {
        assertThrows(CancellationException::class.java) { deleted { throw CancellationException("cancelled") } }
    }
}
