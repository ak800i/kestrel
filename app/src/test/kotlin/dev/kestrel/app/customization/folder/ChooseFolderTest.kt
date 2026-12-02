package dev.kestrel.app.customization.folder

import android.content.Intent
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.folder.PickResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The picker's result as the grant's checks read it (main spec 22.4.2; plan 8D). */
class ChooseFolderTest {
    @Test
    fun aTreeAndItsFlagsMakeAPickResult() {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION

        val tree = PickResults.of("content://t", tree = true, authority = "external", root = "primary:Documents/Kestrel", flags = flags)
        val readOnly = PickResults.of("content://t", tree = true, authority = "external", root = "primary:Documents/Kestrel", flags = Intent.FLAG_GRANT_READ_URI_PERMISSION)

        assertEquals(PickResult("content://t", FolderTree("content://t", "external", "primary:Documents/Kestrel"), read = true, write = true, persistable = true), tree)
        assertEquals(PickResult("content://t", FolderTree("content://t", "external", "primary:Documents/Kestrel"), read = true, write = false, persistable = false), readOnly)
    }

    // Spec 22.4.2, check 1: an address that is no tree address has no tree; a cancelled pick has no result at all.
    @Test
    fun aDocumentAddressHasNoTreeAndACancelledPickNoResult() {
        assertNull(requireNotNull(PickResults.of("content://d", tree = false, authority = "external", root = null, flags = 0)).tree)
        assertNull(PickResults.of(null, tree = false, authority = null, root = null, flags = 0))
    }
}
