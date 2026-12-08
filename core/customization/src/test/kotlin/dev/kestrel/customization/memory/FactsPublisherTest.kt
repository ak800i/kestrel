package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Write to the folder…" for a `facts` item (main spec 22.5.6; plan 8F, "Changes to the design" 15), on the store in memory. */
class FactsPublisherTest {
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, MemoryRows(), { 1_000L }, { "id${++ids}" })
    private val publisher = FactsPublisher(store)

    // A private facts item at [path], as the conversion makes one, with [entries] as facts in their order.
    private suspend fun facts(vararg entries: Pair<String, String>, path: String = Layout.CONVERTED_FACTS): ChangeResult.Done = store.writing { write ->
        val stored = entries.mapIndexed { index, (key, value) -> StoredFact(key, value, FactWord.FACT, index.toLong()) }
        write.commit(null, path, FactsFormat.write(stored), Origin.Conversion("facts"), Privacy.PRIVATE, LineOrigin.OWNER)
    }

    private suspend fun file(path: String, text: String) = store.save(OwnEdit(null, path, text, null)) as ChangeResult.Done

    private suspend fun plan(done: ChangeResult.Done) = publisher.plan(done.item, done.revision)!!

    // The write of [done]'s plan as the dialog would show it now.
    private suspend fun write(done: ChangeResult.Done) = publisher.write(done.item, done.revision, plan(done))

    private suspend fun winners() = MemoryKeys.byKey(store.memory())

    private suspend fun detail(path: String) = store.view().items.first { it.path == path }.let { store.itemDetail(it.id)!! }

    private fun line(key: String, value: String) = EntryText.line(MemoryEntry.Fact(key, value)) + "\n"

    // Spec 22.5.6: one line each as Kestrel's writer writes it, files of at most 64 KB at the first free paths (the owner's
    // memory/owner.md is taken), and an entry that is too long, one that the gate refuses, and one whose line holds a secret
    // only beside another line, stay with their reasons.
    @Test
    fun aPlanLaysTheLinesOutAsTheWriterWritesThemSplitsThemAt64KbAndKeepsWhatCannotGo() = runTest {
        file(Layout.OWNER_MEMORY, "- mine = yes\n")
        val filler = (1..80).map { "k%02d".format(it) to "lorem ipsum ".repeat(80).trim() }
        val done = facts(
            "plain" to "b", "x = y" to "two\nlines", "long" to "z".repeat(1_000), "card" to "4111 1111 1111 1111",
            "door code" to "on the gate", "gate" to "483920", *filler.toTypedArray(),
        )

        val plan = plan(done)

        assertEquals(listOf(StayingEntry(2, StayReason.TOO_LONG), StayingEntry(3, StayReason.GATE), StayingEntry(5, StayReason.GATE)), plan.staying)
        val lines = listOf(line("plain", "b"), line("x = y", "two\nlines"), line("door code", "on the gate")) + filler.map { (key, value) -> line(key, value) }
        val first = lines.runningFold(0) { size, it -> size + it.encodeToByteArray().size }.indexOfLast { it <= Limits.FILE }
        assertEquals(
            listOf(
                PlannedFile("memory/owner-2.md", first, lines.take(first).sumOf { it.encodeToByteArray().size }),
                PlannedFile("memory/owner-3.md", lines.size - first, lines.drop(first).sumOf { it.encodeToByteArray().size }),
            ),
            plan.files,
        )
        assertEquals(listOf("memory/owner-2.md", "memory/owner-3.md"), (publisher.write(done.item, done.revision, plan) as FactsWrite.Done).paths)
        assertEquals(lines.take(first).joinToString(""), detail("memory/owner-2.md").text)
        assertTrue(detail("memory/owner-2.md").text!!.startsWith("- plain = b\n- \"x = y\" = \"two\\nlines\"\n- door code = on the gate\n"))
    }

    // Spec 22.5.6: the entries of one key move together and the first still names the key; when the first cannot move,
    // its whole group stays.
    @Test
    fun theEntriesOfOneKeyMoveTogetherOrStayTogether() = runTest {
        val tea = facts("tea" to "green", "Tea" to "black", "milk" to "oat")
        val coffee = facts("coffee" to "4111 1111 1111 1111", "Coffee" to "black", path = "memory/other.facts")

        assertEquals(FactsPlan(listOf(PlannedFile(Layout.OWNER_MEMORY, 3, 41)), emptyList()), plan(tea))
        assertEquals(FactsPlan(emptyList(), listOf(StayingEntry(0, StayReason.GATE), StayingEntry(1, StayReason.WINNER))), plan(coffee))
        write(tea)
        assertEquals(MemoryEntry.Fact("tea", "green"), winners()["tea"])
        assertEquals(listOf(MemoryEntry.Fact("tea", "green"), MemoryEntry.Fact("Tea", "black"), MemoryEntry.Fact("milk", "oat")), store.memory().single { it.path == Layout.OWNER_MEMORY }.entries)
    }

    // Spec 22.5.6: a key that the owner's memory/a.md also defines would be named by his file once it left the facts item,
    // which comes first, so its group stays; another key moves, and every key names the same entry after the write.
    @Test
    fun aKeyThatAMemoryFileAlsoDefinesStaysWhileAnotherKeyMoves() = runTest {
        file("memory/a.md", "- tea = black\n")
        val done = facts("tea" to "green", "milk" to "oat")
        val before = winners()

        val plan = plan(done)
        publisher.write(done.item, done.revision, plan)

        assertEquals(FactsPlan(listOf(PlannedFile(Layout.OWNER_MEMORY, 1, 13)), listOf(StayingEntry(0, StayReason.WINNER))), plan)
        assertEquals(before, winners())
        assertEquals(MemoryEntry.Fact("tea", "green"), winners()["tea"])
    }

    // Spec 22.5.6: of two facts items that define one key, the first one's entry names it; moving it behind the second item
    // would change that, so it stays, while the second item's entry, which never named the key, may move.
    @Test
    fun ofTwoFactsItemsOnlyTheGroupThatNeverNamedTheKeyMoves() = runTest {
        val first = facts("tea" to "green", path = "memory/a.facts")
        val second = facts("tea" to "black", "milk" to "oat", path = "memory/b.facts")
        val before = winners()

        assertEquals(FactsPlan(emptyList(), listOf(StayingEntry(0, StayReason.WINNER))), plan(first))
        assertEquals(FactsPlan(listOf(PlannedFile(Layout.OWNER_MEMORY, 2, 27)), emptyList()), plan(second))
        write(second)

        assertEquals(before, winners())
        assertEquals(MemoryEntry.Fact("tea", "green"), winners()["tea"])
    }

    // Spec 22.5.6: files are ordered by path as strings, so memory/owner-10.md comes before memory/owner-2.md and after
    // memory/a.md: a key of the owner's owner-2.md stays named by the moved entry, while a key of his a.md would not.
    @Test
    fun theNewFilesTakeTheirPlaceByPathAsStrings() = runTest {
        file(Layout.OWNER_MEMORY, "- mine = yes\n")
        file("memory/owner-2.md", "- tea = black\n")
        (3..9).forEach { file("memory/owner-$it.md", "- note $it\n") }
        file("memory/a.md", "- milk = soy\n")
        val done = facts("tea" to "green", "milk" to "oat")
        val before = winners()

        val plan = plan(done)
        publisher.write(done.item, done.revision, plan)

        assertEquals(FactsPlan(listOf(PlannedFile("memory/owner-10.md", 1, 14)), listOf(StayingEntry(1, StayReason.WINNER))), plan)
        assertEquals(before, winners())
        assertEquals(MemoryEntry.Fact("tea", "green"), winners()["tea"])
    }

    // Spec 22.5.6: the write makes the planned files Kestrel's own public items and takes their entries out of the facts
    // item in one transaction, deletes a facts item that it empties, and a write at a revision that is no longer the
    // item's changes nothing.
    @Test
    fun theWriteMakesPublicFilesTakesTheirEntriesOutAndDeletesAnEmptiedItem() = runTest {
        val kept = facts("tea" to "green", "card" to "4111 1111 1111 1111", "milk" to "oat")
        val emptied = facts("coffee" to "black", path = "memory/other.facts")

        val shown = plan(kept)
        val written = publisher.write(kept.item, kept.revision, shown)
        val again = publisher.write(kept.item, kept.revision, shown)
        val second = write(emptied)

        assertEquals(FactsWrite.Done(listOf(Layout.OWNER_MEMORY)), written)
        assertEquals(FactsWrite.Changed, again)
        assertEquals(FactsWrite.Done(listOf("memory/owner-2.md")), second)
        val owner = detail(Layout.OWNER_MEMORY)
        assertEquals("- tea = green\n- milk = oat\n", owner.text)
        assertFalse(owner.approved!!.private)
        assertEquals(Origin.Kestrel, owner.approved!!.origin)
        val facts = detail(Layout.CONVERTED_FACTS)
        assertTrue(facts.approved!!.private)
        assertEquals(listOf(StoredFact("card", "4111 1111 1111 1111", FactWord.FACT, 1)), (FactsFormat.read(facts.approved!!.content) as FactsRead.Used).facts)
        assertNull(store.view().items.firstOrNull { it.path == "memory/other.facts" })
        assertEquals("- coffee = black\n", detail("memory/owner-2.md").text)
    }

    private suspend fun approvedRevisions() = store.view().items.map { it.path to it.approved }

    // Plan 8F, Task 8's review I1: the write commits only the plan that the dialog showed. Another memory file that comes
    // to define a key between the plan and the write would keep that key's group in the item, so the write is Changed
    // and writes nothing.
    @Test
    fun aKeyThatAnotherFileDefinesAfterThePlanMakesTheWriteChanged() = runTest {
        val done = facts("tea" to "green", "milk" to "oat")
        val shown = plan(done)
        file("memory/a.md", "- tea = black\n")
        val before = approvedRevisions()

        assertEquals(FactsWrite.Changed, publisher.write(done.item, done.revision, shown))
        assertEquals(before, approvedRevisions())
    }

    // Plan 8F, Task 8's review I1: a memory file that stops defining a key between the plan and the write would let the
    // group that the plan kept move, so the write is Changed and writes nothing.
    @Test
    fun aKeyThatAnotherFileStopsDefiningAfterThePlanMakesTheWriteChanged() = runTest {
        val other = file("memory/a.md", "- tea = black\n")
        val done = facts("tea" to "green", "milk" to "oat")
        val shown = plan(done)
        store.save(OwnEdit(other.item, "memory/a.md", "- coffee = black\n", other.revision)) as ChangeResult.Done
        val before = approvedRevisions()

        assertEquals(FactsWrite.Changed, publisher.write(done.item, done.revision, shown))
        assertEquals(before, approvedRevisions())
    }

    // Plan 8F, Task 8's review I1: a path that the plan named and that the owner took before the write makes the write
    // Changed; nothing is written at the next free path instead.
    @Test
    fun aPathTakenAfterThePlanMakesTheWriteChanged() = runTest {
        val done = facts("tea" to "green")
        val shown = plan(done)
        file(Layout.OWNER_MEMORY, "- mine = yes\n")
        val before = approvedRevisions()

        assertEquals(FactsWrite.Changed, publisher.write(done.item, done.revision, shown))
        assertEquals(before, approvedRevisions())
    }

    // Plan 8F, Task 8's review I1: when nothing changed, the write commits exactly the shown plan: its files at its
    // paths, with its sizes and numbers of entries, and the facts item keeps exactly the entries that it showed staying.
    @Test
    fun anUnchangedPlanIsWrittenExactlyAsShown() = runTest {
        file("memory/a.md", "- tea = black\n")
        val done = facts("tea" to "green", "card" to "4111 1111 1111 1111", "milk" to "oat")
        val shown = plan(done)

        val written = publisher.write(done.item, done.revision, shown)

        assertEquals(FactsWrite.Done(shown.files.map { it.path }), written)
        assertEquals(
            shown.files,
            shown.files.map { planned -> detail(planned.path).text!!.let { PlannedFile(planned.path, it.lines().count(String::isNotEmpty), it.encodeToByteArray().size) } },
        )
        val kept = (FactsFormat.read(detail(Layout.CONVERTED_FACTS).approved!!.content) as FactsRead.Used).facts
        assertEquals(shown.staying.map { it.index.toLong() }, kept.map { it.created })
    }
}
