package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionKind
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.MemoryDraft
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.routes.SuggestionDesk
import dev.kestrel.customization.routes.SuggestionEdit
import dev.kestrel.customization.routes.SuggestionEditing
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.testing.MemoryRows
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A memory entry's suggestion in the owner's store (spec 22.8.1 and 22.5.5; plan 8H, Task 7, "Changes to the design" 13 and 22). */
class MemorySuggestionsTest {
    private val rows = MemoryRows()
    private var now = 1_000L
    private var ids = 0
    private val store = CustomizationStore(CustomizationContext.Owner, rows, { now }, { "id${++ids}" })
    private val desk = SuggestionDesk(store)

    private suspend fun propose(vararg lines: String) = desk.proposeMemory(lines.map(::MemoryDraft))

    private suspend fun owner() = store.view().items.firstOrNull { it.path == OWNER }

    private suspend fun ownerText(): String? = owner()?.let { store.itemDetail(it.id)!!.text }

    // The owner's own memory/owner.md with [text], plain, as his editor saves it.
    private suspend fun owners(text: String) = store.save(OwnEdit(owner()?.id, OWNER, text, owner()?.approved)) as ChangeResult.Done

    // 7. A proposal is a suggestion at once, of the kind memory, with the line in the form that Accept writes.
    @Test
    fun aProposalIsAMemorySuggestionAtOnceWithItsWrittenLine() = runTest {
        val made = propose("- Ana -> contact Ana Petrović")

        val ref = made.single() as SuggestionRef.Memory
        assertEquals(SuggestionKind.MEMORY, ref.kind)
        assertEquals("Ana → contact Ana Petrović", ref.line)
        assertEquals("owner", ref.file)
        assertEquals(listOf(ref), desk.pending())
        assertNull(owner())
    }

    // 8. No suggestion when the memory defines the key, holds the same note, the line waits, the owner rejected it, or the
    // writer refuses it as an `add` to memory/owner.md.
    @Test
    fun noSuggestionWhenTheMemoryTheLedgerOrTheWriterRefusesIt() = runTest {
        owners("- gym = Tuesday\n- Buy milk on Fridays.\n")
        assertTrue(propose("Gym = Monday").isEmpty())
        assertTrue(propose("Buy milk on Fridays.").isEmpty())

        assertEquals(1, propose("park = Kalemegdan").size)
        assertTrue(propose("park = Kalemegdan").isEmpty())

        val rejected = propose("bakery = Hleb i kifle").single()
        assertEquals(SuggestionOutcome.Rejected, desk.answer(rejected.id, SuggestionAnswer.REJECT))
        assertTrue(propose("bakery = Hleb i kifle").isEmpty())

        assertTrue(propose("code = [OTP_1]").isEmpty())
        assertTrue(propose("card = 4111 1111 1111 1111").isEmpty())
        assertTrue(propose("x".repeat(1_001)).isEmpty())
        assertEquals(listOf("park = Kalemegdan"), desk.pending().map { it.line })
    }

    // 9. Accept adds the line to memory/owner.md, a new file private, its row learned and stamped; Accept after the key was
    // defined meanwhile is gone and writes nothing.
    @Test
    fun acceptAddsALearnedPrivateLineAndAKeyDefinedMeanwhileMakesItGone() = runTest {
        val ana = propose("Ana → contact Ana Petrović").single()
        val mila = propose("Mila = park").single()
        now = 5_000L

        assertEquals(SuggestionOutcome.Accepted(OWNER), desk.answer(ana.id, SuggestionAnswer.ACCEPT))

        assertEquals("- Ana → contact Ana Petrović\n", ownerText())
        val revision = store.itemDetail(owner()!!.id)!!.approved!!
        assertTrue(revision.private)
        assertEquals(Origin.Kestrel, revision.origin)
        val usage = store.reading { read -> UseRows.entries(read.tables) }.values.single()
        assertEquals(UseRows.lineFingerprint("- Ana → contact Ana Petrović"), usage.line)
        assertEquals(Provenance.LEARNED, usage.provenance)
        assertEquals(5_000L, usage.since!!.time)

        val before = owners("- Ana → contact Ana Petrović\n- mila = home\n")
        assertEquals(SuggestionOutcome.Gone, desk.answer(mila.id, SuggestionAnswer.ACCEPT))
        assertEquals(before.revision, owner()!!.approved)
        assertEquals(SuggestionOutcome.Gone, desk.answer(ana.id, SuggestionAnswer.ACCEPT))
    }

    // 10. Reject stores the line's fingerprint, and the same line, in any form of it, is never suggested again.
    @Test
    fun aRejectedLineIsNeverSuggestedAgain() = runTest {
        val ref = propose("Ana → contact Ana Petrović").single()

        assertEquals(SuggestionOutcome.Rejected, desk.answer(ref.id, SuggestionAnswer.REJECT))

        val stored = store.reading { read -> RowCodec.rejected(read.tables.usage(UsageIds.REJECTED)!!.payload!!)!!.rejected }
        assertEquals(listOf(WaitingSuggestions.fingerprint("memory\nAna → contact Ana Petrović")), stored)
        repeat(2) { assertTrue(propose("Ana → contact Ana Petrović", "- Ana -> contact Ana Petrović").isEmpty()) }
        assertTrue(desk.pending().isEmpty())
        assertNull(owner())
    }

    // 11. Edit gives the file, the line and the privacy that Accept would give, and the suggestion goes; an editor that
    // cannot take it gives Waits, and the suggestion stays.
    @Test
    fun editGivesTheFileTheLineAndThePrivacyOrWaits() = runTest {
        val first = propose("Ana → contact Ana Petrović").single()

        val edit = (desk.edit(first.id) as SuggestionEditing.Taken).edit as SuggestionEdit.Memory

        assertEquals(OWNER, edit.path)
        assertNull(edit.item)
        assertEquals(Privacy.PRIVATE, edit.privacy)
        assertEquals("Ana → contact Ana Petrović", edit.line)
        assertEquals("- Ana → contact Ana Petrović\n", edit.text)
        assertTrue(desk.pending().isEmpty())
        assertEquals(SuggestionEditing.Gone, desk.edit(first.id))

        val own = owners("- gym = Tuesday\n")
        val second = propose("Mila = park").single()
        val waits = desk.edit(second.id) { false } as SuggestionEditing.Waits
        val existing = waits.edit as SuggestionEdit.Memory
        assertEquals(own.item, existing.item)
        assertEquals(own.revision, existing.base)
        assertEquals(Privacy.INHERIT, existing.privacy)
        assertEquals("- gym = Tuesday\n- Mila = park\n", existing.text)
        assertEquals(listOf(second.id), desk.pending().map { it.id })
        assertFalse(store.itemDetail(own.item)!!.approved!!.private)
    }

    private companion object {
        val OWNER = Layout.OWNER_MEMORY
    }
}
