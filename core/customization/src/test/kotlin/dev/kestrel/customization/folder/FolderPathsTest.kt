package dev.kestrel.customization.folder

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.PathRefusal
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.ItemKinds
import dev.kestrel.customization.testing.MemoryFolder
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import dev.kestrel.customization.transfer.ImportChecks
import dev.kestrel.customization.transfer.ImportEntry
import dev.kestrel.customization.transfer.LeftOutReason
import kotlinx.coroutines.test.runTest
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

    // Plan 8E: a folder outside the layout's domains is not used, as an import says; a memory file is memory/<name>.md.
    @Test
    fun otherFilesAreNotUsedWithTheImportsReasons() {
        assertEquals(NotUsedKind.NOT_MEMORY, (FolderPaths.of("memory/notes/owner.md") as FolderPath.NotUsed).kind)
        assertEquals(NotUsedKind.OTHER_DOMAIN, (FolderPaths.of("agents/telegram-photos/SKILL.md") as FolderPath.NotUsed).kind)
        assertEquals(NotUsedKind.NOT_INSTRUCTIONS, (FolderPaths.of("instructions/notes.txt") as FolderPath.NotUsed).kind)
        assertEquals(NotUsedKind.TOO_DEEP, (FolderPaths.of("instructions/a/b/c/d/x.instructions.md") as FolderPath.NotUsed).kind)
    }

    // Plan 8E: a memory file is an item of the folder, its published copy a copy, and the store's facts item never comes from a folder.
    @Test
    fun memoryFilesAreItemsAndAFactsFileIsNotUsed() {
        assertEquals(FolderPath.Item("memory/owner.md", PathCheck.Memory("owner")), FolderPaths.of("memory/owner.md"))
        assertEquals(FolderPath.Copy("memory/owner.kestrel.md", "memory/owner.md"), FolderPaths.of("memory/owner.kestrel.md"))
        assertEquals(NotUsedKind.STORE_ONLY, (FolderPaths.of("memory/converted.facts") as FolderPath.NotUsed).kind)
    }

    // Spec 22.3.6 and 22.4.4: a scan lists a folder while a file in it is at most one level too deep, and never a hidden one,
    // and names the reason of each folder that it does not list.
    @Test
    fun theScanWalksIntoAFolderOnlyWhileItsFilesCanBeNamed() {
        assertNull(FolderPaths.unwalked("instructions"))
        assertNull(FolderPaths.unwalked("instructions/a/b/c"))
        assertNull(FolderPaths.unwalked("instructions/a/b/c/d"))
        assertEquals(NotUsedKind.TOO_DEEP, FolderPaths.unwalked("instructions/a/b/c/d/e"))
        assertEquals(NotUsedKind.HIDDEN, FolderPaths.unwalked(".stversions"))
        assertEquals(NotUsedKind.HIDDEN, FolderPaths.unwalked("instructions/.trash"))
        assertEquals(NotUsedKind.HIDDEN, FolderPaths.unwalked("instructions/a/b/c/d/.e"))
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
        assertEquals(listOf(LeftOutReason.PUBLISHED_COPY), read.leftOut.map { it.reason })
        assertTrue(Layout.check("instructions/telegram.instructions.md") is PathCheck.Item)
    }

    // Plan 8D, Task 2's review: a published copy is part of the one layout rule, so that the import, the store, the
    // editor and the scan all refuse it, whatever the item's kind; a kind that a later plan adds must name its paths here.
    @Test
    fun layoutRefusesThePublishedCopyOfEveryItemPathOfEveryKind() {
        val itemPaths = mapOf(
            ItemKind.INSTRUCTIONS to listOf(
                Layout.ALWAYS_ON,
                "instructions/telegram.instructions.md",
                "instructions/apps/org.telegram.messenger.instructions.md",
                "instructions/a/b/c/x.instructions.md",
            ),
            ItemKind.MEMORY to listOf("memory/owner.md", "memory/telegram-people.md"),
            // Plan 8E: the store's own facts item has no item path of the layout, so it has no published copy either.
            ItemKind.FACTS to emptyList(),
            // Plan 8F: every file of a skill folder.
            ItemKind.SKILL to listOf("skills/telegram-photos/SKILL.md"),
            ItemKind.ROUTINE to listOf("skills/viber-late/routine.json"),
            ItemKind.SKILL_FILE to listOf("skills/a/references/x.md", "skills/a/scripts/run.sh"),
        )
        for (kind in ItemKind.entries) {
            for (path in itemPaths.getValue(kind)) {
                assertEquals(path, kind, ItemKinds.of(Layout.check(path) as PathCheck.Item))
                val copy = Layout.copyPath(path)
                val renamed = copy.substringBeforeLast('.') + " (2)." + copy.substringAfterLast('.')
                for (name in listOf(copy, renamed)) {
                    assertEquals(name, PathCheck.Refused(PathRefusal.PUBLISHED_COPY), Layout.check(name))
                    assertEquals(name, FolderPath.Copy(name, path), FolderPaths.of(name))
                }
            }
        }
    }

    // Plan 8D, Task 2's review: the one rule of a hidden name, which Layout.check, the scan's walk and the import share.
    @Test
    fun aHiddenNameIsOneThatStartsWithADot() {
        assertTrue(Layout.hidden(".stfolder"))
        assertTrue(Layout.hidden("._a.instructions.md"))
        assertFalse(Layout.hidden("a.instructions.md"))
        assertEquals(PathCheck.Refused(PathRefusal.HIDDEN), Layout.check("instructions/.a/x.instructions.md"))
    }

    // Spec 22.4.4 (plan 8F): a scan stages a skill folder's files and lists a file directly in skills/ and a folder whose
    // name is no skill's as not used, each with its kind.
    @Test
    fun aScanListsAFileOutsideEverySkillFolderAndABadFolderNameAsNotUsed() = runTest {
        val store = testStore(CustomizationContext.Owner, MemoryRows(), { 1_000L })
        val folder = MemoryFolder()
        folder.put("skills/Bad Name/SKILL.md", "---\nname: Bad Name\ndescription: x\n---\n")
        folder.put("skills/x.md", "Steps.\n")
        folder.put("skills/telegram-photos/SKILL.md", "---\nname: telegram-photos\ndescription: Photos.\n---\n")
        val record = FolderRecord("folder-1", FolderTree("tree", "provider", "root"))

        val result = FolderScan(folder).scan(record, ScanCursor(), store.folder.snapshot(record.id), emptyList(), null)
        store.folder.apply(record.id, result.findings, result.documents, result.outside)

        assertEquals(
            mapOf("skills/Bad Name/SKILL.md" to NotUsedKind.SKILL_NAME, "skills/x.md" to NotUsedKind.NOT_SKILL),
            result.cursor.notUsed.associate { it.path to it.kind },
        )
        assertEquals(listOf("skills/telegram-photos/SKILL.md"), store.view().pending.map { it.path })
    }
}
