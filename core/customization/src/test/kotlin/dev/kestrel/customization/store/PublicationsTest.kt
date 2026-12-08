package dev.kestrel.customization.store

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemorySource
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyRouteNote
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.gate.GateResult
import dev.kestrel.customization.memory.FactsPlan
import dev.kestrel.customization.memory.MemoryWriter
import dev.kestrel.customization.memory.PlannedFile
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What "Write to the folder…" lists (main spec 22.5.6 and 22.6.4; plan 8F, "Changes to the design" 13 and 14), on the store in memory. */
class PublicationsTest {
    private val rows = MemoryRows()
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, rows, { 1_000L }, { "id${++ids}" })

    private fun routine(name: String, text: String = "Late.") =
        Routine(name, listOf("run the $name"), emptyList(), listOf(RoutineStep("type_text", text = text)), created = 3)

    // Spec 22.5.6 and 22.6.4: every private item is listed, in the store's order, with what keeps it or a part of it in the
    // store: the converted facts item, a converted app file, a converted routine, a saved routine, a memory file that
    // Kestrel made, one that the gate refuses and one over its limit; a public item is not.
    @Test
    fun everyPrivateItemIsListedWithWhatKeepsItInTheStore() = runTest {
        val telegram = "org.telegram.messenger"
        rows.legacyFacts = listOf(LegacyFact("gate colour", "blue"))
        rows.legacyNotes = mapOf(telegram to listOf(LegacyRouteNote(telegram, "tap \"Chats\"", "13.3.1", "en-US", 3, 0, 1)))
        rows.legacyRoutines = listOf(routine("small"), routine("big", "lorem ipsum ".repeat(25_000)))
        MemoryConversion(rows, { 1_000L }, { "c${++ids}" }).run()
        store.skills.saveRoutine(routine("saved"))
        val writer = MemoryWriter(store)
        writer.apply(writer.check(MemoryChange.Add("tea = green", "notes", MemorySource.OWNER_ASKED)) as MemoryCheck.Ready, MemoryAuthor.KESTREL)
        store.save(OwnEdit(null, "instructions/a.instructions.md", "---\ndescription: a\n---\nOne.\n", null))
        store.kestrelWrites { it.commit(OwnEdit(null, "instructions/b.instructions.md", "---\ndescription: b\n---\nThe code is 483920.\n", null), Privacy.PRIVATE, LineOrigin.OWNER) }

        val listed = store.publishable()

        val app = RouteLines.path(telegram)
        assertEquals(
            listOf(
                Layout.CONVERTED_FACTS to ItemKind.FACTS, app to ItemKind.INSTRUCTIONS, "instructions/b.instructions.md" to ItemKind.INSTRUCTIONS,
                "memory/notes.md" to ItemKind.MEMORY, "skills/big/routine.json" to ItemKind.ROUTINE, "skills/saved/routine.json" to ItemKind.ROUTINE,
                "skills/small/routine.json" to ItemKind.ROUTINE,
            ),
            listed.map { it.path to it.kind },
        )
        val stays = listed.associate { it.path to it.stays }
        assertEquals(Stays.Facts(FactsPlan(listOf(PlannedFile(Layout.OWNER_MEMORY, 1, 21)), emptyList())), stays[Layout.CONVERTED_FACTS])
        assertTrue((stays["instructions/b.instructions.md"] as Stays.Gate).result is GateResult.Secret)
        assertEquals(Stays.TooLarge, stays["skills/big/routine.json"])
        assertEquals(listOf(app, "memory/notes.md", "skills/saved/routine.json", "skills/small/routine.json"), listed.filter { it.stays == null }.map { it.path })
        val view = store.view().items.associateBy { it.path }
        assertEquals(listed.map { view.getValue(it.path).id to view.getValue(it.path).approved }, listed.map { it.item to it.approved })
    }
}
