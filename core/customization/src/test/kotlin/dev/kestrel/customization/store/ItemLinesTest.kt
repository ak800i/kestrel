package dev.kestrel.customization.store

import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.customization.memory.EntryText
import dev.kestrel.customization.memory.FactWord
import dev.kestrel.customization.memory.FactsFormat
import dev.kestrel.customization.memory.MemoryFiles
import dev.kestrel.customization.memory.StoredFact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one reading of an item's units (spec 22.8.2 and 22.8.3; plan 8H, decisions 2 and 24). */
class ItemLinesTest {
    // The entries of [bytes] at [path] as a run's MemoryFile holds them.
    private fun memoryEntries(path: String, bytes: ByteArray): List<MemoryEntry> =
        MemoryFiles.of(listOf(path to Revision("r1", "i1", 0, bytes, "f", Origin.OwnerEditor, false, null, path))).single().entries

    // Decision 24: a memory file's entries in MemoryFile.entries' order, each as its canonical line.
    @Test
    fun aMemoryFilesEntriesAreItsEntriesCanonicalLinesInOrder() {
        val bytes = "---\nname: Home\n---\n- Ana -> contact Ana Petrović\n- \"wifi\" = guest\n- Likes tea\n".encodeToByteArray()

        val lines = ItemLines.of("memory/home.md", bytes)

        assertEquals(listOf("- Ana → contact Ana Petrović", "- wifi = guest", "- Likes tea"), lines.entries)
        assertEquals(memoryEntries("memory/home.md", bytes).map(EntryText::line), lines.entries)
        assertEquals(emptyList<String>(), lines.routes)
        assertFalse(lines.own)
    }

    // Decision 24: a `facts` item's facts and aliases as the canonical lines of the entries that a run reads.
    @Test
    fun aFactsItemsEntriesAreItsFactsAndAliasesCanonicalLinesInOrder() {
        val bytes = FactsFormat.write(
            listOf(StoredFact("home", "Main St 1", FactWord.FACT, 1), StoredFact("mum", "contact Mara", FactWord.ALIAS, 2), StoredFact("a = b", "c", FactWord.FACT, 3)),
        )

        val lines = ItemLines.of("memory/converted.facts", bytes)

        assertEquals(listOf("- home = Main St 1", "- mum → contact Mara", "- \"a = b\" = c"), lines.entries)
        assertEquals(memoryEntries("memory/converted.facts", bytes).map(EntryText::line), lines.entries)
        assertEquals(emptyList<String>(), lines.routes)
        assertFalse(lines.own)
    }

    // Decision 2: an app file's route lines, and whether the file has text of its own outside its front matter, its
    // headings and "Routes".
    @Test
    fun anAppFilesRoutesAreItsRouteLinesAndItsOwnTextIsOutsideRoutes() {
        val path = "instructions/apps/org.telegram.messenger.instructions.md"
        val routesOnly = "---\napplyTo: 'app:org.telegram.messenger'\n---\n# Telegram\n\n## Routes\n- tap \"Chats\" (version 1)\n- tap \"Saved\"\n"
        val withSentence = "---\napplyTo: 'app:org.telegram.messenger'\n---\n# Telegram\nUse Saved Messages for notes.\n## Routes\n- tap \"Chats\" (version 1)\n"

        val bare = ItemLines.of(path, routesOnly.encodeToByteArray())
        val own = ItemLines.of(path, withSentence.encodeToByteArray())

        assertEquals(listOf("- tap \"Chats\" (version 1)", "- tap \"Saved\""), bare.routes)
        assertFalse(bare.own)
        assertEquals(listOf("- tap \"Chats\" (version 1)"), own.routes)
        assertTrue(own.own)
        assertEquals(emptyList<String>(), own.entries)
    }

    // Task 1's review, M1: an app file's route lines and its own text come from one source, its body without front matter,
    // so that a YAML comment "## Routes" in its front matter hides no route line under its real heading.
    @Test
    fun anAppFilesRouteLinesAndOwnTextAreReadFromItsBodyAlone() {
        val path = "instructions/apps/org.telegram.messenger.instructions.md"
        val text = "---\n## Routes\napplyTo: 'app:org.telegram.messenger'\n---\nUse Saved Messages.\n## Routes\n- tap \"Chats\"\n"

        val lines = ItemLines.of(path, text.encodeToByteArray())

        assertEquals(listOf("- tap \"Chats\""), lines.routes)
        assertTrue(lines.own)
    }

    // Decision 24: a heading and a paragraph between entries change no entry's position among MemoryFile.entries.
    @Test
    fun anEntrysPositionIsItsPlaceAmongTheEntriesNotAmongTheLines() {
        val bytes = "- first\n\n## Work\nSome words of my own.\n- second -> contact B\n- third\n".encodeToByteArray()

        val lines = ItemLines.of("memory/owner.md", bytes)

        assertEquals("- second → contact B", lines.entries[1])
        assertEquals(EntryText.line(memoryEntries("memory/owner.md", bytes)[1]), lines.entries[1])
        assertEquals(3, lines.entries.size)
    }
}
