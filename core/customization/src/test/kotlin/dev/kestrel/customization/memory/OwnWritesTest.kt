package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemorySource
import dev.kestrel.agent.guidance.MemoryWrite
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a command reads of the memory after its own writes (spec 22.5.2): its pin with its own changes on top, and nobody else's. */
class OwnWritesTest {
    private val rows = MemoryRows()
    private var ids = 0
    private fun store() = testStore(CustomizationContext.Owner, rows, { 1_000L }, { "id${++ids}" })
    private val store = store()

    private suspend fun save(path: String, text: String) = store.save(OwnEdit(null, path, text, null)) as ChangeResult.Done

    // One round of the command of [pin]; another call is a later round of it, also after Kestrel's process ended.
    private fun round(pin: GuidancePin) = StoreGuidance(store(), pin, LearningScope.FULL)

    private suspend fun write(guidance: StoreGuidance, change: MemoryChange) {
        val ready = guidance.writes.check(change) as MemoryCheck.Ready
        assertTrue(guidance.writes.apply(ready, MemoryAuthor.KESTREL) is MemoryWrite.Done)
    }

    private fun add(entry: String, file: String = MemoryChange.OWNER_FILE) = MemoryChange.Add(entry, file, MemorySource.OWNER_ASKED)

    private suspend fun entries(guidance: StoreGuidance) = guidance.memory().flatMap { it.entries }.map { it.decoded }

    @Test
    fun aCommandReadsItsOwnChangesAtOnceAndInItsLaterRounds() = runTest {
        save("memory/owner.md", "- gate = blue\n- lamp = left key\n")
        val pin = store.pin()
        val command = round(pin)

        write(command, add("coach → contact Vera Testova"))
        assertEquals(listOf("gate = blue", "lamp = left key", "coach → contact Vera Testova"), entries(command))
        write(command, MemoryChange.Change("lamp", "lamp = right key", MemorySource.OWNER_ASKED))
        assertEquals(listOf("gate = blue", "lamp = right key", "coach → contact Vera Testova"), entries(command))
        write(command, MemoryChange.Remove("gate"))
        assertEquals(listOf("lamp = right key", "coach → contact Vera Testova"), entries(command))

        assertEquals(entries(command), entries(round(pin)))
    }

    @Test
    fun aNewMemoryFileOfTheCommandIsReadToo() = runTest {
        val pin = store.pin()
        val command = round(pin)

        write(command, add("The lamp has a blue mode.", file = "lamps"))
        write(command, add("The lamp has a red mode.", file = "lamps"))

        assertEquals(listOf("memory/lamps.md"), round(pin).memory().map { it.path })
        assertEquals(listOf("The lamp has a blue mode.", "The lamp has a red mode."), entries(round(pin)))
    }

    // What the pin keeps out stays out, also when the command's own write is made on top of it.
    @Test
    fun aChangeFromElsewhereStaysOutsideThePin() = runTest {
        val first = save("memory/owner.md", "- gate = blue\n- lamp = left key\n")
        val pin = store.pin()
        val command = round(pin)
        store.save(OwnEdit(first.item, "memory/owner.md", "- gate = red\n- lamp = left key\n- tea = green\n", first.revision))
        save("memory/travel.md", "- seat = window\n")

        write(command, add("coach → contact Vera Testova"))
        write(command, MemoryChange.Change("lamp", "lamp = right key", MemorySource.OWNER_ASKED))
        assertEquals(listOf("gate = blue", "lamp = right key", "coach → contact Vera Testova"), entries(command))

        // The command changes what it never saw: its own words count from then on, and the rest of that file stays out.
        write(command, MemoryChange.Change("tea", "tea = black", MemorySource.OWNER_ASKED))
        write(command, MemoryChange.Remove("seat"))
        assertEquals(listOf("gate = blue", "lamp = right key", "coach → contact Vera Testova", "tea = black"), entries(round(pin)))

        // The next command pins everything.
        assertEquals(store.memory().flatMap { it.entries }.map { it.decoded }, entries(round(store.pin())))
    }

    // The owner's changes on the Memory tab after the command's own write are somebody else's to the command. After two of
    // them only the command holds the revision that it made, so another command's end must not drop it.
    @Test
    fun aChangeAfterTheCommandsWriteStaysOutToo() = runTest {
        val pin = store.pin()
        val command = round(pin)
        write(command, add("lamp = left key"))
        val item = store.view().items.single()

        val first = store.save(OwnEdit(item.id, "memory/owner.md", "- lamp = right key\n", item.approved)) as ChangeResult.Done
        store.save(OwnEdit(item.id, "memory/owner.md", "- lamp = no key\n", first.revision))
        store.commandEnded(store.pin())

        assertEquals(listOf("lamp = left key"), entries(round(pin)))
    }

    // The learning loop counts what stood in the pin, by its place there, and never what this command wrote.
    @Test
    fun eachEntryKeepsItsPlaceInThePinAndAnOwnEntryHasNone() = runTest {
        val first = save("memory/owner.md", "- gate = blue\n- lamp = left key\n- tea = green\n")
        val pin = store.pin()
        val command = round(pin)

        write(command, MemoryChange.Remove("gate"))
        write(command, MemoryChange.Change("tea", "tea = black", MemorySource.OWNER_ASKED))
        write(command, add("coach → contact Vera Testova"))

        val file = command.memory().single()
        assertEquals(first.revision, file.revision)
        assertEquals(listOf("lamp = left key" to 1, "tea = black" to null, "coach → contact Vera Testova" to null), file.entries.mapIndexed { index, entry -> entry.decoded to file.pinnedIndex(index) })
    }

    // A command's own writes end with it: the next command with the same pin, as after an undo, reads none of them.
    @Test
    fun theOwnChangesEndWithTheCommand() = runTest {
        save("memory/owner.md", "- gate = blue\n")
        val pin = store.pin()
        write(round(pin), add("lamp = left key"))
        store.commandEnded(pin)
        val item = store.view().items.single()
        store.undo(item.id, item.approved!!)

        val next = store.pin()

        assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("gate", "blue")), round(next).memory().single().entries)
    }
}
