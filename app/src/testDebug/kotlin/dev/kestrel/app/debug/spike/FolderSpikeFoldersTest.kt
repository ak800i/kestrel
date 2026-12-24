package dev.kestrel.app.debug.spike

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spike S11 works only in an evaluation session's folder `Documents/KestrelEval/<32 hex>` (plan 9C, Task 21), on
 * kestrel-api37 and on the A71, by the one rule of a session folder's shape.
 */
class FolderSpikeFoldersTest {
    private val session = "Documents/KestrelEval/0123456789abcdef0123456789abcdef"

    @Test
    fun theSpikeTakesOnlyAnEvaluationSessionsFolderAndThePathsBelowIt() {
        assertTrue(FolderSpike.isSpikePath(session))
        assertTrue(FolderSpike.isSpikePath("$session/seed/README.md"))
        for (path in listOf("Documents/KestrelS11-0a1b2c3d", "Documents/KestrelEval", "Documents/KestrelEval/0123", "Documents/Owner", "$session-moved", "Documents/KestrelEval/$session")) {
            assertFalse(path, FolderSpike.isSpikePath(path))
        }
    }

    @Test
    fun theShellDeletesOnlyTheSessionsFolderAndItsMovedName() {
        assertTrue(FolderSpike.isSpikeFolder(session))
        assertTrue(FolderSpike.isSpikeFolder("$session-moved"))
        for (path in listOf("$session/inner", "Documents/KestrelS11-0a1b2c3d", "Documents/KestrelEval")) assertFalse(path, FolderSpike.isSpikeFolder(path))
        assertEquals(session, dev.kestrel.app.debug.SessionFolder.start(session.substringAfterLast('/')))
    }
}
