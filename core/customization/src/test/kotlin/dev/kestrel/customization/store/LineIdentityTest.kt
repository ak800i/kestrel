package dev.kestrel.customization.store

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The stable identities of the units through revisions and their provenance per line (spec 22.3.1 and 22.8.3; B77; plan
 * 8H, "Changes to the design" 3, 4 and 5): `UseRows.follow` in every commit, the one place that makes an entry's row.
 */
class LineIdentityTest {
    private val rows = MemoryRows()
    private var now = 1_000L
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, rows, { now }, { "id${++ids}" })

    private fun learned(vararg lines: String, proposals: Int = 0, strikes: Int = 0) =
        LineOrigin.ByLine(Provenance.OWNER, lines.associateWith { LineSeed(Provenance.LEARNED, proposals, strikes) })

    // Kestrel's revision of [text] at [path] by [lines]: a new item, or [done]'s next revision.
    private suspend fun kestrel(path: String, text: String, lines: LineOrigin, done: ChangeResult.Done? = null) =
        store.commitKestrel(OwnEdit(done?.item, path, text, done?.revision), Privacy.PRIVATE, lines) as ChangeResult.Done

    private suspend fun owner(done: ChangeResult.Done, path: String, text: String) = store.save(OwnEdit(done.item, path, text, done.revision)) as ChangeResult.Done

    private suspend fun entries(): Map<String, EntryUsage> = store.reading { UseRows.entries(it.tables) }

    private suspend fun rowOf(line: String): Pair<String, EntryUsage>? =
        entries().entries.singleOrNull { it.value.line == UseRows.lineFingerprint(line) }?.toPair()

    // Behaviour 1: lines that the owner adds above an entry move it, and it keeps its row whole.
    @Test
    fun anOwnersEditThatAddsLinesAboveAnEntryKeepsItsRow() = runTest {
        val first = kestrel(MEMORY, "- tea\n", learned("- tea", proposals = 2, strikes = 1))
        val (id, _) = rowOf("- tea")!!

        owner(first, MEMORY, "- coffee\n- milk\n- tea\n")

        val (kept, usage) = rowOf("- tea")!!
        assertEquals(id, kept)
        assertEquals(Triple(Provenance.LEARNED, 2, 1), Triple(usage.provenance, usage.proposals, usage.failedRuns))
        assertEquals(1, entries().size)
    }

    // Behaviour 2: the owner's change of a learned entry keeps its id and counts, and makes it his.
    @Test
    fun anOwnersEditOfALearnedEntryKeepsItsRowAndMakesItHis() = runTest {
        val first = kestrel(MEMORY, "- tea\n", learned("- tea", proposals = 3))
        val (id, _) = rowOf("- tea")!!

        owner(first, MEMORY, "- green tea\n")

        val (kept, usage) = rowOf("- green tea")!!
        assertEquals(id, kept)
        assertEquals(Provenance.OWNER to 3, usage.provenance to usage.proposals)
        assertEquals(1, entries().size)
    }

    // Behaviour 3: a learned commit's change keeps each entry's provenance: a learned one stays learned, the owner's stays his.
    @Test
    fun aLearnedCommitKeepsALearnedEntryLearnedAndTheOwnersEntryHis() = runTest {
        val first = kestrel(MEMORY, "- tea\n- coffee\n", learned("- tea"))
        val (id, _) = rowOf("- tea")!!

        kestrel(MEMORY, "- green tea\n- black coffee\n", learned("- green tea", "- black coffee"), first)

        val (kept, usage) = rowOf("- green tea")!!
        assertEquals(id to Provenance.LEARNED, kept to usage.provenance)
        assertNull(rowOf("- black coffee"))
        assertEquals(1, entries().size)
    }

    // Behaviour 4: a line that moves with its text unchanged is the same line (the first pass).
    @Test
    fun aLineThatMovesKeepsItsRow() = runTest {
        val first = kestrel(MEMORY, "- tea\n- coffee\n- milk\n", learned("- tea"))
        val (id, _) = rowOf("- tea")!!

        owner(first, MEMORY, "- coffee\n- milk\n- tea\n")

        assertEquals(id, rowOf("- tea")!!.first)
    }

    // Behaviour 5: a changed block of two old lines and three new ones pairs the first two by position; the third new line
    // is the commit's: none after the owner's, a new learned row, stamped now, after a learned one.
    @Test
    fun aChangedBlockPairsItsLinesByPositionAndItsExtraLineIsTheCommits() = runTest {
        val own = kestrel(MEMORY, "- a1\n- a2\n", learned("- a1", "- a2"))
        val loop = kestrel(TRAVEL, "- t1\n- t2\n", learned("- t1", "- t2"))
        val before = listOf("- a1", "- a2", "- t1", "- t2").map { rowOf(it)!!.first }
        now = 5_000L

        owner(own, MEMORY, "- b1\n- b2\n- b3\n")
        kestrel(TRAVEL, "- u1\n- u2\n- u3\n", LineOrigin.All(Provenance.LEARNED), loop)

        assertEquals(before, listOf("- b1", "- b2", "- u1", "- u2").map { rowOf(it)!!.first })
        assertNull(rowOf("- b3"))
        val (_, added) = rowOf("- u3")!!
        assertEquals(Provenance.LEARNED, added.provenance)
        assertEquals(5_000L, added.since!!.time)
        assertEquals(5, entries().size)
    }

    // Review I1 of Task 2: a line that moves out of a changed block takes no place in it, so the block's other lines still
    // pair by position.
    @Test
    fun aNeighboursMoveLeavesTheChangedBlocksPairsInPlace() = runTest {
        val first = kestrel(MEMORY, "- coffee\n- tea\n- juice\n- milk\n", learned("- tea", "- juice"))
        val tea = rowOf("- tea")!!.first
        val juice = rowOf("- juice")!!.first

        owner(first, MEMORY, "- green tea\n- orange juice\n- milk\n- coffee\n")

        assertEquals(tea to juice, rowOf("- green tea")?.first to rowOf("- orange juice")?.first)
        assertEquals(2, entries().size)
    }

    // Behaviour 6: a line that the new revision no longer holds loses its row.
    @Test
    fun aRemovedLinesRowIsDeleted() = runTest {
        val first = kestrel(MEMORY, "- tea\n- coffee\n", learned("- tea", "- coffee"))
        val (coffee, _) = rowOf("- coffee")!!
        assertNotNull(rowOf("- tea"))

        owner(first, MEMORY, "- coffee\n")

        assertEquals(setOf(coffee), entries().keys)
    }

    // Behaviour 9: the owner's new revision of a learned SKILL.md makes its item usage his; Kestrel's learned one does not.
    @Test
    fun theOwnersRevisionOfALearnedSkillMakesItsItemUsageHis() = runTest {
        val first = kestrel(PHOTOS, skill("Steps.\n"), LineOrigin.All(Provenance.LEARNED))
        store.writing { UseRows.putItem(it.tables, "u1", ItemUsage(first.item, Provenance.LEARNED, uses = 2)) }

        val second = kestrel(PHOTOS, skill("More steps.\n"), LineOrigin.All(Provenance.LEARNED), first)
        val kept = store.reading { UseRows.itemRow(it.tables, first.item) }!!
        owner(second, PHOTOS, skill("My steps.\n"))

        assertEquals("u1" to Provenance.LEARNED, kept.first to kept.second.provenance)
        val mine = store.reading { UseRows.itemRow(it.tables, first.item) }!!
        assertEquals(Triple("u1", Provenance.OWNER, 2), Triple(mine.first, mine.second.provenance, mine.second.uses))
    }

    // Behaviour 10: an undo is an approval like any other: the line that it brings back pairs with the row, as the owner's.
    @Test
    fun anUndoPairsTheLineThatItBringsBackAsTheOwners() = runTest {
        val first = kestrel(MEMORY, "- tea\n", learned("- tea", proposals = 2))
        val (id, _) = rowOf("- tea")!!
        val second = kestrel(MEMORY, "- green tea\n", learned("- green tea"), first)
        assertEquals(id to Provenance.LEARNED, rowOf("- green tea")!!.let { it.first to it.second.provenance })

        assertTrue(store.undo(second.item, second.revision) is ChangeResult.Done)

        val (kept, usage) = rowOf("- tea")!!
        assertEquals(Triple(id, Provenance.OWNER, 2), Triple(kept, usage.provenance, usage.proposals))
        assertEquals(1, entries().size)
    }

    // Behaviour 11: a deletion drops the rows of both kinds at once, the single item's and the skill folder's, before any
    // command ends.
    @Test
    fun deletingAnItemOrASkillFolderLeavesNoRowOfIt() = runTest {
        val memory = kestrel(MEMORY, "- tea\n", learned("- tea"))
        val photos = kestrel(PHOTOS, skill("Steps.\n"), LineOrigin.OWNER)
        val reference = kestrel(REFERENCE, "A.\n", LineOrigin.OWNER)
        store.writing { write ->
            UseRows.putItem(write.tables, "m", ItemUsage(memory.item, Provenance.LEARNED))
            UseRows.putItem(write.tables, "s", ItemUsage(photos.item, Provenance.LEARNED))
            UseRows.putItem(write.tables, "r", ItemUsage(reference.item, Provenance.LEARNED))
        }
        assertEquals(1, entries().size)

        assertTrue(store.delete(memory.item, memory.revision))
        assertEquals(emptyMap<String, EntryUsage>(), entries())
        assertEquals(setOf("s", "r"), store.reading { UseRows.items(it.tables) }.keys)
        assertTrue(store.skills.deleteSkill("photos", mapOf(photos.item to photos.revision, reference.item to reference.revision), emptyMap()))

        assertEquals(emptyMap<String, ItemUsage>(), store.reading { UseRows.items(it.tables) })
    }

    private fun skill(body: String) = "---\nname: photos\ndescription: Photos.\n---\n$body"

    private companion object {
        const val MEMORY = "memory/owner.md"
        const val TRAVEL = "memory/travel.md"
        const val PHOTOS = "skills/photos/SKILL.md"
        const val REFERENCE = "skills/photos/references/a.md"
    }
}
