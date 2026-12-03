package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.customization.format.NotUsedReason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Memory files' entries and the `facts` item (spec 22.3.5 and 22.5.6; plan 8E). */
class MemoryFormatTest {
    private fun read(text: String, path: String = "memory/owner.md") = MemoryFormat.read(path, text.encodeToByteArray()) as MemoryRead.Used

    @Test
    fun anEntryIsAnAliasAFactOrANoteByItsSeparatorBetweenSpaces() {
        assertEquals(EntryParse.Entry(MemoryEntry.Alias("mom", "contact Mama")), EntryText.parse("mom → contact Mama"))
        assertEquals(EntryParse.Entry(MemoryEntry.Alias("mom", "contact Mama")), EntryText.parse("mom -> contact Mama"))
        assertEquals(EntryParse.Entry(MemoryEntry.Fact("gate colour", "blue")), EntryText.parse("gate colour = blue"))
        assertEquals(EntryParse.Entry(MemoryEntry.Note("I prefer Waze to Google Maps.")), EntryText.parse("I prefer Waze to Google Maps."))
        // A separator without spaces is no separator: an address with a query stays a note.
        assertEquals(EntryParse.Entry(MemoryEntry.Note("see https://a.example/?x=1")), EntryText.parse("see https://a.example/?x=1"))
        // The first separator counts, so a value may hold another.
        assertEquals(EntryParse.Entry(MemoryEntry.Fact("sum", "1 → 2")), EntryText.parse("sum = 1 → 2"))
    }

    // Spec 22.3.5: Kestrel's writer writes a key or a value that needs it as a JSON string, and reads both forms back.
    @Test
    fun aKeyOrAValueThatNeedsItIsWrittenAsAJsonStringAndReadBack() {
        val hard = MemoryEntry.Fact("a = b", "first line\nsecond \"quoted\" → line ")
        val written = EntryText.written(hard)

        assertEquals("\"a = b\" = \"first line\\nsecond \\\"quoted\\\" → line \"", written)
        assertEquals(EntryParse.Entry(hard), EntryText.parse(written))
        assertEquals("- gate colour = blue", EntryText.line(MemoryEntry.Fact("gate colour", "blue")))
        assertEquals(EntryParse.Entry(MemoryEntry.Alias("mom", "contact Mama")), EntryText.parse("\"mom\" → \"contact Mama\""))
        assertEquals("a = b = first line\nsecond \"quoted\" → line ", hard.decoded)
        for (part in listOf("a=b", "a→b", "a->b", "a\"b", "a\nb", " lead", "trail ", "")) assertTrue(part, EntryText.needsQuoting(part))
        assertFalse(EntryText.needsQuoting("contact Mama"))
    }

    // Fail closed: a keyed entry whose JSON string does not decode is unreadable, never a note.
    @Test
    fun aKeyedEntryWhoseJsonStringDoesNotDecodeIsUnreadable() {
        assertEquals(EntryParse.Unreadable, EntryText.parse("\"a\\q\" = b"))
        assertEquals(EntryParse.Unreadable, EntryText.parse("key = \"open"))
        assertEquals(EntryParse.Unreadable, EntryText.parse("key = \"closed\" and more"))
        // A note may start with a quote: without a separator after it, it is a note as written.
        assertEquals(EntryParse.Entry(MemoryEntry.Note("\"Kestrel\" is my phone's helper")), EntryText.parse("\"Kestrel\" is my phone's helper"))
    }

    // Spec 22.3.5: only top-level list items of one line are entries; headings and other text are the owner's own notes.
    @Test
    fun onlyTopLevelListItemsAreEntries() {
        val used = read("# People\n- mom → contact Mama\n  - nested is not read\nSome text.\n* a star is not read\n- gate colour = blue\n")

        assertEquals(listOf(MemoryEntry.Alias("mom", "contact Mama"), MemoryEntry.Fact("gate colour", "blue")), used.entries)
        assertEquals(listOf(1, 5), MemoryFormat.entryLines("# People\n- mom → contact Mama\n  - nested is not read\nSome text.\n* a star is not read\n- gate colour = blue\n").map { it.index })
    }

    // Spec 22.3.5 and 22.3.6: an entry of more than 1,000 characters is not read, and counted; a broken JSON form is counted.
    @Test
    fun aTooLongEntryAndAnUnreadableOneAreCountedAndNotRead() {
        val used = read("- ${"x".repeat(EntryText.LIMIT + 1)}\n- ${"y".repeat(EntryText.LIMIT)}\n- k = \"broken\n")

        assertEquals(listOf(MemoryEntry.Note("y".repeat(EntryText.LIMIT))), used.entries)
        assertEquals(1, used.tooLong)
        assertEquals(1, used.unreadable)
    }

    // Spec 22.3.5: optional front matter with name, description and applyTo; without applyTo the file is always on.
    @Test
    fun theFrontMatterGivesNameDescriptionAndScopes() {
        val text = "---\nname: Telegram people\ndescription: Who is who in Telegram\napplyTo: 'app:org.telegram.*'\ncolour: red\ntags:\n- secret = x\n---\n- Ana → contact Ana Petrović\n"
        val scoped = read(text, "memory/telegram.md")
        val plain = read("- I prefer Waze.\n", "memory/travel.md")

        assertEquals("Telegram people", scoped.name)
        assertEquals("Who is who in Telegram", scoped.description)
        assertEquals(Applies.Scoped(listOf(GuidanceScope.App("org.telegram.*"))), scoped.applies)
        assertEquals(listOf("colour", "tags"), scoped.unknownKeys)
        // The front matter's own top-level list is no entry: entries start after its closing line.
        assertEquals(listOf<MemoryEntry>(MemoryEntry.Alias("Ana", "contact Ana Petrović")), scoped.entries)
        assertEquals(listOf(8), MemoryFormat.entryLines(text).map { it.index })
        assertEquals("travel", plain.name)
        assertEquals(Applies.Always, plain.applies)
    }

    @Test
    fun anUnreadableScopeMakesTheFileNotUsed() {
        val read = MemoryFormat.read("memory/x.md", "---\napplyTo: 'planet:mars'\n---\n- a = b\n".encodeToByteArray())

        assertEquals(MemoryRead.NotUsed(NotUsedReason.Scope("planet:mars")), read)
    }

    // The writer changes one entry's line and keeps the owner's own text, and the file's line ends.
    @Test
    fun editsKeepTheOwnersOtherTextAndHisLineEnds() {
        val text = "# Mine\r\n- a = b\r\nmy own note\r\n- c → d\r\n"

        assertEquals("- x = y\n", MemoryFormat.added(null, "- x = y"))
        assertEquals("$text- x = y\r\n", MemoryFormat.added(text, "- x = y"))
        assertEquals("# Mine\r\n- a = z\r\nmy own note\r\n- c → d\r\n", MemoryFormat.replaced(text, 1, "- a = z"))
        assertEquals("# Mine\r\nmy own note\r\n- c → d\r\n", MemoryFormat.removed(text, 1))
        assertEquals("a\n- x = y\n", MemoryFormat.added("a", "- x = y"))
    }

    // Review of Task 2: a file of mixed line ends keeps each line's own end; an added line takes the last line's.
    @Test
    fun editsOfAMixedFileKeepEachLinesOwnEnd() {
        val text = "# Mine\r\n- a = b\nmy own note\r\n- c → d\n"

        assertEquals("# Mine\r\n- a = z\nmy own note\r\n- c → d\n", MemoryFormat.replaced(text, 1, "- a = z"))
        assertEquals("# Mine\r\nmy own note\r\n- c → d\n", MemoryFormat.removed(text, 1))
        assertEquals("$text- x = y\n", MemoryFormat.added(text, "- x = y"))
        assertEquals("a\n- b\r\n- x = y\r\n", MemoryFormat.added("a\n- b\r\n", "- x = y"))
        assertEquals("a\n- b\r\n- c\r\n- x = y\r\n", MemoryFormat.added("a\n- b\r\n- c", "- x = y"))
    }

    // Spec 22.5.6: the facts item keeps 1.1.0's facts as they were, with no limit on their number or length.
    @Test
    fun theFactsItemKeepsEveryFactAsItWas() {
        val long = StoredFact("a \"key\" = with → arrows", "x".repeat(1_500) + "\nline two", FactWord.FACT, 1_764_000_000_000)
        val many = (1..5_000).map { StoredFact("key $it", "value $it", if (it % 2 == 0) FactWord.ALIAS else FactWord.FACT, it.toLong()) }
        val bytes = FactsFormat.write(listOf(long) + many)

        val read = FactsFormat.read(bytes) as FactsRead.Used
        assertEquals(listOf(long) + many, read.facts)
        assertArrayEquals(bytes, FactsFormat.write(read.facts))
        assertEquals(MemoryEntry.Fact(long.key, long.value), FactsFormat.entries(read.facts).first())
        assertEquals(MemoryEntry.Alias("key 2", "value 2"), FactsFormat.entries(read.facts)[2])
        assertTrue(bytes.decodeToString().startsWith("{\"format\":1,\"facts\":[{\"key\":"))
        assertEquals(FactsRead.Unreadable, FactsFormat.read("{\"format\":2,\"facts\":[]}".encodeToByteArray()))
    }

    // Spec 22.3.3: the gate's decoded reading of a memory file: every entry's key and value, or its note, after decoding.
    @Test
    fun aMemoryFilesValuesAreItsEntriesDecoded() {
        val values = MemoryFormat.values("---\nname: n\n---\n- \"\\u0034\\u0031\" = b\n- a note\n")

        assertTrue(values is dev.kestrel.customization.format.ValuesRead.Values)
        val lines = (values as dev.kestrel.customization.format.ValuesRead.Values).lines
        assertTrue(listOf("41", "b") in lines)
        assertTrue(listOf("a note") in lines)
        // Review of Task 2: the escapes are the front matter's alone; an entry's JSON string is decoded and read, not counted.
        assertEquals(0, values.escapes)
        val hidden = "---\nname: \"a\\u200Bb\"\n---\n- \"\\u0034\\u200B\" = b\n"
        assertEquals(1, (dev.kestrel.customization.format.FrontMatterValues.of(hidden) as dev.kestrel.customization.format.ValuesRead.Values).escapes)
        assertEquals(1, (MemoryFormat.values(hidden) as dev.kestrel.customization.format.ValuesRead.Values).escapes)
        assertEquals(dev.kestrel.customization.format.ValuesRead.Unreadable, MemoryFormat.values("- k = \"open\n"))
        // Review: the gate's reading decodes an entry that a prompt leaves out as too long, too.
        val long = "- note = \"" + "\\u0041".repeat(300) + "\"\n"
        assertEquals(0, read(long).entries.size)
        assertTrue(listOf("note", "A".repeat(300)) in (MemoryFormat.values(long) as dev.kestrel.customization.format.ValuesRead.Values).lines)
    }
}
