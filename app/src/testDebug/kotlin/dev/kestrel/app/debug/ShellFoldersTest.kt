package dev.kestrel.app.debug

import dev.kestrel.customization.folder.Disjointness
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.folder.Relation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which folder the shell of a device test or a series may delete (plan 8D, Global Constraints). */
class ShellFoldersTest {
    // The external storage provider's ancestry, by whole segments of its document ids: a sibling that shares a prefix is
    // apart; another provider is unknown.
    @Test
    fun theExternalStoragesAncestryIsByWholeSegments() = runTest {
        val outer = ShellFolders.tree("Documents/KestrelTest-0123abcd")
        val inner = ShellFolders.tree("Documents/KestrelTest-0123abcd/owner")
        val sibling = ShellFolders.tree("Documents/KestrelTest-0123abcd-moved")

        assertEquals(Relation.OVERLAP, Disjointness.of(outer, inner, ShellFolders.ancestry))
        assertEquals(Relation.OVERLAP, Disjointness.of(ShellFolders.tree("Documents"), outer, ShellFolders.ancestry))
        assertEquals(Relation.DISJOINT, Disjointness.of(outer, sibling, ShellFolders.ancestry))
        assertEquals(Relation.UNKNOWN, Disjointness.of(outer, inner.copy(authority = "a sync app's provider"), ShellFolders.ancestry))
    }

    // The shell deletes only a test's or a session's folder, and only while it is disjoint from the owner's folder as
    // recorded; an owner's folder that cannot be compared refuses it.
    @Test
    fun theShellDeletesOnlyATestsFolderApartFromTheOwners() = runTest {
        val session = "Documents/KestrelEval/0123456789abcdef0123456789abcdef"

        assertTrue(ShellFolders.deletable(session, null))
        assertTrue(ShellFolders.deletable(session, ShellFolders.tree("Documents/Kestrel")))
        assertFalse(ShellFolders.deletable(session, ShellFolders.tree("Documents/KestrelEval")))
        assertFalse(ShellFolders.deletable(session, ShellFolders.tree(session)))
        assertFalse(ShellFolders.deletable(session, ShellFolders.tree("$session/instructions")))
        assertFalse(ShellFolders.deletable(session, FolderTree("content://other", "a sync app's provider", "root")))
        assertFalse(ShellFolders.deletable("Documents/Kestrel", null))
        assertFalse(ShellFolders.deletable("Documents/KestrelEval", null))
        assertTrue(ShellFolders.deletable("Documents/KestrelTest-0123abcd-moved", null))
    }

    // A dot segment anywhere in a shell path would name another folder than the path's shape says, up to the shared
    // storage itself, so no such path is a shell path, apart or deletable, whether the owner has a folder or not, and the
    // shell gets no deletion command for it (fix round after Task 9, A).
    @Test
    fun aPathWithADotSegmentIsNeverAShellPathNorDeletable() = runTest {
        val dotted = listOf(
            "Documents/KestrelTest-0123abcd/..",
            "Documents/KestrelTest-0123abcd/../..",
            "Documents/KestrelTest-0123abcd/.",
            "Documents/KestrelTest-0123abcd/../Kestrel",
            "Documents/KestrelTest-0123abcd/./y",
            "Documents/KestrelEval/0123456789abcdef0123456789abcdef/../..",
        )
        val owners = listOf(null, ShellFolders.tree("Documents/Kestrel"))

        assertTrue(ShellFolders.isShellPath("Documents/KestrelTest-0123abcd/y"))
        assertTrue(ShellFolders.deletion("Documents/KestrelTest-0123abcd/y", null) != null)
        for (path in dotted) {
            assertFalse(path, ShellFolders.isShellPath(path))
            for (owner in owners) {
                assertFalse(path, ShellFolders.apart(path, owner))
                assertFalse(path, ShellFolders.deletable(path, owner))
                assertEquals(path, null, ShellFolders.deletion(path, owner))
            }
        }
    }

    // The shell's deletion command quotes its path and stops the options at `--`, and is given only for a deletable path.
    @Test
    fun theDeletionCommandQuotesItsPath() = runTest {
        val session = "Documents/KestrelEval/0123456789abcdef0123456789abcdef"

        assertEquals("rm -rf -- '/sdcard/$session'", ShellFolders.deletion(session, null))
        assertEquals(null, ShellFolders.deletion(session, ShellFolders.tree(session)))
        assertEquals(null, ShellFolders.deletion("Documents/Kestrel", null))
    }

    // A grant is a lease's only by the external storage provider and its folder's root document id, never another
    // provider's or another folder's, also one whose path starts the same (review round 3, C1).
    @Test
    fun aTreeIsTheLeasesOnlyByItsProviderAndItsRoot() {
        val lease = listOf("Documents/KestrelTest-0123abcd")

        assertTrue(ShellFolders.owns(lease, ShellFolders.tree("Documents/KestrelTest-0123abcd")))
        assertFalse(ShellFolders.owns(lease, ShellFolders.tree("Documents/KestrelTest-0123abcd/inner")))
        assertFalse(ShellFolders.owns(lease, ShellFolders.tree("Documents/KestrelTest-0123abcde")))
        assertFalse(ShellFolders.owns(lease, FolderTree("content://x", "a sync app's provider", "primary:Documents/KestrelTest-0123abcd")))
    }
}
