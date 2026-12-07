package dev.kestrel.eval.run

import dev.kestrel.eval.hook.HookAnswer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "The run sent no request" (plan 8I, change 14; M5): the one rule over `requests-check`'s answer and the run's ledger. */
class RequestLedgerTest {
    private val none = "conversations=1 requests=0 withoutRuns=0 owner=0 unreadable=0"

    // Behaviour 12 of plan 8I, Task 5.
    @Test
    fun aRunSentNoRequestOnlyWhenItsBegunLedgerHoldsConversationsThatSentNone() {
        assertTrue(RequestLedger.sentNone(HookAnswer(none), begun = true))
        assertTrue(RequestLedger.sentNone(HookAnswer("conversations=2 requests=0 withoutRuns=0 owner=0 unreadable=0"), begun = true))

        for (count in listOf("requests", "withoutRuns", "owner", "unreadable")) {
            assertFalse(count, RequestLedger.sentNone(HookAnswer(none.replace("$count=0", "$count=1")), begun = true))
        }
        assertFalse(RequestLedger.sentNone(HookAnswer(none.replace("conversations=1", "conversations=0")), begun = true))
        assertFalse(RequestLedger.sentNone(HookAnswer(none), begun = false))
        assertFalse(RequestLedger.sentNone(null, begun = true))
        // An answer of the form before the ledger, one that is not a count, and a ledger that Kestrel did not begin.
        assertFalse(RequestLedger.sentNone(HookAnswer("conversations=1 requests=0 withoutRuns=0"), begun = true))
        assertFalse(RequestLedger.sentNone(HookAnswer(none.replace("owner=0", "owner=x")), begun = true))
        assertFalse(RequestLedger.sentNone(HookAnswer("ledger=none"), begun = true))
    }
}
