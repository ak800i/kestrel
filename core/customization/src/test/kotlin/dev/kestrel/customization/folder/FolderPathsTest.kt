package dev.kestrel.customization.folder

import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.transfer.ImportChecks
import dev.kestrel.customization.transfer.ImportEntry
import dev.kestrel.customization.transfer.LeftOutReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a file of Kestrel's folder belongs (main spec 22.4.4 and 22.4.5; plan 8D). */
class FolderPathsTest {
    @Test
    fun instructionsFilesAreItemsAndTheReadmeIsKestrelsOwn() {
        assertTrue(FolderPaths.of("instructions/kestrel-instructions.md") is FolderPath.Item)
        assertTrue(FolderPaths.of("instructions/apps/org.telegram.messenger.instructions.md") is FolderPath.Item)
        assertEquals(FolderPath.Readme("README.md"), FolderPaths.of("README.md"))
        assertTrue(FolderPaths.of("instructions/README.md") is FolderPath.NotUsed)
    }

    // Spec 22.4.5: a copy's name is the item's with .kestrel before its extension, also as a provider renames a taken name.
    @Test
    fun aPublishedCopyIsNamedAfterItsItemAndFoundAgainAlsoWhenTheProviderRenamedIt() {
        assertEquals("instructions/telegram.instructions.kestrel.md", Layout.copyPath("instructions/telegram.instructions.md"))
        assertEquals("instructions/kestrel-instructions.kestrel.md", Layout.copyPath(Layout.ALWAYS_ON))
        assertEquals("instructions/telegram.instructions.md", Layout.copyOf("instructions/telegram.instructions.kestrel.md"))
        assertEquals("instructions/telegram.instructions.md", Layout.copyOf("instructions/telegram.instructions.kestrel (1).md"))
        assertEquals(FolderPath.Copy("instructions/apps/x.instructions.kestrel.md", "instructions/apps/x.instructions.md"), FolderPaths.of("instructions/apps/x.instructions.kestrel.md"))
        assertNull(Layout.copyOf("instructions/notes.kestrel.txt"))
        assertNull(Layout.copyOf("instructions/x.kestrel.instructions.md"))
    }

    // Spec 22.4.4: hidden files, such as a sync app's .stfolder or Kestrel's own probe, and conflict copies are never staged.
    @Test
    fun hiddenFilesAndConflictCopiesAreNotUsed() {
        assertEquals(FolderPath.NotUsed(".stfolder", NotUsedKind.HIDDEN), FolderPaths.of(".stfolder"))
        assertEquals(NotUsedKind.HIDDEN, (FolderPaths.of(".kestrel-probe-0123.tmp") as FolderPath.NotUsed).kind)
        assertEquals(NotUsedKind.HIDDEN, (FolderPaths.of("instructions/.trash/x.instructions.md") as FolderPath.NotUsed).kind)
        assertEquals(
            NotUsedKind.CONFLICT_COPY,
            (FolderPaths.of("instructions/telegram.sync-conflict-20261202-101010-ABCDEFG.instructions.md") as FolderPath.NotUsed).kind,
        )
        assertEquals(NotUsedKind.CONFLICT_COPY, (FolderPaths.of("instructions/telegram (conflicted copy).instructions.md") as FolderPath.NotUsed).kind)
    }

    // Plan 8D: the memory and skill folders arrive with plans 8E and 8F, so their files are not used yet, as an import says.
    @Test
    fun otherFilesAreNotUsedWithTheImportsReasons() {
        assertEquals(NotUsedKind.OTHER_DOMAIN, (FolderPaths.of("memory/owner.md") as FolderPath.NotUsed).kind)
        assertEquals(NotUsedKind.OTHER_DOMAIN, (FolderPaths.of("skills/telegram-photos/SKILL.md") as FolderPath.NotUsed).kind)
        assertEquals(NotUsedKind.NOT_INSTRUCTIONS, (FolderPaths.of("instructions/notes.txt") as FolderPath.NotUsed).kind)
        assertEquals(NotUsedKind.TOO_DEEP, (FolderPaths.of("instructions/a/b/c/d/x.instructions.md") as FolderPath.NotUsed).kind)
    }

    // Spec 22.3.6 and 22.4.4: a scan lists a folder while a file in it is at most one level too deep, and never a hidden one.
    @Test
    fun theScanWalksIntoAFolderOnlyWhileItsFilesCanBeNamed() {
        assertTrue(FolderPaths.walks("instructions"))
        assertTrue(FolderPaths.walks("instructions/a/b/c"))
        assertTrue(FolderPaths.walks("instructions/a/b/c/d"))
        assertFalse(FolderPaths.walks("instructions/a/b/c/d/e"))
        assertFalse(FolderPaths.walks(".stversions"))
        assertFalse(FolderPaths.walks("instructions/.trash"))
    }

    // One rule for an import and a scan: a published copy is no instructions file, so an import never stages one.
    @Test
    fun anImportLeavesOutAPublishedCopyAndEveryItemPathIsAnItem() {
        val read = ImportChecks.read(
            listOf(
                ImportEntry("instructions/telegram.instructions.kestrel.md") { "Copy.\n".byteInputStream() },
                ImportEntry("instructions/telegram.instructions.md") { "File.\n".byteInputStream() },
            ),
        )

        assertEquals(listOf("instructions/telegram.instructions.md"), read.files.map { it.path })
        assertEquals(listOf(LeftOutReason.NOT_INSTRUCTIONS), read.leftOut.map { it.reason })
        assertTrue(Layout.check("instructions/telegram.instructions.md") is PathCheck.Item)
    }
}
