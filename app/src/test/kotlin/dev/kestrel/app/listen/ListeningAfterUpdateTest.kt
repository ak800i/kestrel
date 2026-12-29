package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.Mode
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The notice after an update of Kestrel that listening did not come back (spec 14.6, D57). */
class ListeningAfterUpdateTest {
    @Test
    fun onlyListeningThatAnUpdateEndedAndNothingBroughtBackGetsTheNotice() = runTest {
        suspend fun notices(reason: ExitReason?, stored: Mode, on: Boolean): Int {
            var notices = 0
            ListeningAfterUpdate({ stored }, { on }) { notices++ }.afterStart(reason?.let { ExitRecord(it, 1) })
            return notices
        }

        assertEquals(1, notices(ExitReason.UPDATED, Mode.LISTENING, on = false))
        assertEquals("Kestrel's services get their time first", UnboundServiceCheck.GRACE_MILLIS, currentTime)
        assertEquals(1, notices(ExitReason.UPDATED, Mode.PAUSED, on = false))
        assertEquals(0, notices(ExitReason.UPDATED, Mode.LISTENING, on = true))
        assertEquals(0, notices(ExitReason.UPDATED, Mode.OFF, on = false))
        for (reason in listOf(null, ExitReason.OWNER_STOPPED, ExitReason.CRASH, ExitReason.OTHER)) assertEquals(0, notices(reason, Mode.LISTENING, on = false))
    }
}
