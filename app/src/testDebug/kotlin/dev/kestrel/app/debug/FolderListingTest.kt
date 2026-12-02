package dev.kestrel.app.debug

import dev.kestrel.customization.testing.MemoryFolder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The canaries' listing of a session's folder (main spec 22.9.3; plan 8D, the fix round after Task 11, M4). */
class FolderListingTest {
    // A file that the listing could not read whole, too large or refused, is counted as unread, never as a file that it
    // read and found empty, so that no absence of a canary rests on it.
    @Test
    fun aFileThatIsNotReadWholeIsUnreadAndNotAFile() = runTest {
        val folder = MemoryFolder()
        folder.put("instructions/small.instructions.md", "Small.\n")
        folder.put("instructions/large.instructions.md", ByteArray(FolderListing.LIMIT + 1) { 'a'.code.toByte() })
        folder.put("instructions/refused.instructions.md", "Refused.\n")
        folder.unreadable += "instructions/refused.instructions.md"

        val listing = FolderListing.of(folder)

        assertEquals(listOf("instructions/small.instructions.md"), listing.files.map { it.first })
        assertEquals("Small.\n", listing.files.single().second.decodeToString())
        assertEquals(2, listing.unread)
    }
}
