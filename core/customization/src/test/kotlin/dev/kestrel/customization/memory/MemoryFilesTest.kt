package dev.kestrel.customization.memory

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The memory as a command reads it (spec 22.3.5, 22.5.2 and 22.5.5; plan 8E). */
class MemoryFilesTest {
    private val rows = MemoryRows()
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, rows, { 1_000L }, { "id${++ids}" })

    private suspend fun save(path: String, text: String) = store.save(OwnEdit(null, path, text, null)) as ChangeResult.Done

    private suspend fun facts(vararg facts: StoredFact) =
        store.writing { it.commit(null, "memory/converted.facts", FactsFormat.write(facts.toList()), dev.kestrel.customization.store.Origin.Conversion("facts"), dev.kestrel.customization.store.Privacy.PRIVATE, LineOrigin.OWNER) }

    // Spec 22.3.5: the structured facts items first, then the memory files by path: the store's one order, also in a pin.
    @Test
    fun theStoresMemoryIsTheFactsItemsFirstThenTheFilesByPath() = runTest {
        save("memory/zeta.md", "- z = 1\n")
        save("memory/alpha.md", "- a = 1\n")
        facts(StoredFact("f", "1", FactWord.FACT, 5))

        val memory = store.memory()

        assertEquals(listOf("memory/converted.facts", "memory/alpha.md", "memory/zeta.md"), memory.map { it.path })
        assertEquals(memory.map { it.path }.sortedWith(CustomizationStore.ORDER), memory.map { it.path })
        assertEquals(memory.map { it.path }, store.pinnedMemory(store.pin()).map { it.path })
        assertEquals(listOf(true, false, false), memory.map { it.structured })
        assertTrue(memory.first().private)
        assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("f", "1")), memory.first().entries)
    }

    // Spec 22.3.5: a key defined twice counts where it comes first; the other is shadowed, by the folded key.
    @Test
    fun aKeyDefinedTwiceCountsWhereItComesFirst() = runTest {
        facts(StoredFact("Home", "Main Street 1", FactWord.ALIAS, 5))
        save("memory/alpha.md", "- home → Fixture Street 2\n- gate colour = blue\n")

        val memory = store.memory()

        assertEquals(setOf("memory/alpha.md" to 0), MemoryKeys.shadowed(memory))
    }

    // Spec 22.5.2: a command reads the memory that it pinned, also when the owner approves a change meanwhile.
    @Test
    fun aCommandsMemoryIsItsPinsNotTheNewestApproval() = runTest {
        val first = save("memory/owner.md", "- gate colour = blue\n")
        val pin = store.pin()
        store.save(OwnEdit(first.item, "memory/owner.md", "- gate colour = red\n", first.revision))

        val pinned = StoreGuidance(store, pin, LearningScope.FULL).memory()

        assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("gate colour", "blue")), pinned.single().entries)
        assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("gate colour", "red")), store.memory().single().entries)
    }

    // A memory file that Kestrel cannot use is left out; a scoped file keeps its scopes; instructions are no memory.
    @Test
    fun onlyMemoryFilesThatKestrelCanUseAreMemory() = runTest {
        save("memory/broken.md", "---\napplyTo: 'planet:mars'\n---\n- a = b\n")
        save("memory/telegram.md", "---\napplyTo: 'app:org.telegram.*'\n---\n- Ana → contact Ana Petrović\n")
        save("instructions/kestrel-instructions.md", "Answer in English.\n")

        val memory = store.memory()

        assertEquals(listOf("memory/telegram.md"), memory.map { it.path })
        assertTrue(memory.single().applies is Applies.Scoped)
        assertFalse(memory.single().private)
    }
}
