package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.DraftStaging
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineMatcher
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.SkillDraft
import dev.kestrel.agent.memory.Slot
import dev.kestrel.agent.memory.SlotType
import dev.kestrel.agent.tools.Tools
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.PathCheck
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.SkillFormat
import dev.kestrel.customization.format.SkillRead
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.store.CandidateRef
import dev.kestrel.customization.store.CandidateSummary
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.LineOrigin
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.PublishTarget
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.StagedFile
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A skill offered in fixed words, drafted after the owner's yes and approved as candidates (spec 22.8.1; plan 8H, Task 8). */
class SkillOffersTest {
    private val rows = MemoryRows()
    private var now = 1_000L
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, rows, { now }, { "id${++ids}" })
    private val desk = SuggestionDesk(store)

    private val steps = listOf(
        RoutineStep(Tools.TAP, key = "row", label = "\"Ana Petrović\"", title = "Ana Petrović"),
        RoutineStep(Tools.TYPE_TEXT, key = "compose", label = "\"Message\"", text = "I'm late"),
    )
    private val recording = Recording("Send Ana a fixtures message that I'm late", steps, SIGNATURE)

    private fun routine(name: String = "Late to Ana", phrasings: List<String> = PHRASINGS) = Routine(
        name, phrasings, listOf(Slot("contact", SlotType.CONTACT), Slot("text", SlotType.TEXT)),
        listOf(steps[0].copy(labelSlot = "contact", titleSlot = "contact"), steps[1].copy(text = "{text}")), 900,
    )

    private fun draft(name: String = "Late to Ana", signature: String = SIGNATURE) =
        SkillDraft(name, "Tells a contact in fixtures that I'm late: \"now\", with a colon.", "Open the chat, type the message and send it.", routine(name), signature)

    private suspend fun offered(signature: String = SIGNATURE): SuggestionRef? = desk.offerSkill(signature, recording.copy(signature = signature), "c-1")

    private suspend fun drafted(): Pair<String, DraftStaging.Staged> {
        val offer = offered()!!
        return offer.id to desk.stageDraft(offer.id, draft()) as DraftStaging.Staged
    }

    private suspend fun group(id: String): List<CandidateSummary> = store.view().pending.filter { it.importId == id }

    private suspend fun ref(candidate: CandidateSummary): CandidateRef = store.review(candidate.id)!!.ref

    private suspend fun offers(): RowCodec.SkillOffers? = rows.read { tables -> tables.usage(UsageIds.SKILL_OFFERS)?.payload?.let(RowCodec::skillOffers) }

    @Test
    fun aSavedRoutineCoversTheRecordedWordsEvenWithoutAMadeSignature() = runTest {
        store.skills.saveRoutine(routine())

        assertNull(offered())
        val other = recording.copy(request = "Open fixtures")
        assertNotNull(desk.offerSkill(SIGNATURE, other, null))
    }

    @Test
    fun savingARoutineAfterTheOfferPreventsTheDraftRequest() = runTest {
        val offer = offered()!!
        store.skills.saveRoutine(routine())

        assertEquals(SuggestionOutcome.Gone, desk.answer(offer.id, SuggestionAnswer.ACCEPT))
        assertTrue(desk.pending().isEmpty())
    }

    // 5. An offer in the full scope is stored with its task and asks the fixed question, which holds no model text.
    @Test
    fun anOfferIsStoredWithItsTaskAndAsksTheFixedQuestion() = runTest {
        val offer = offered()

        assertEquals(SuggestionRef.SkillOffer(offer!!.id), offer)
        assertEquals("Should I save this as a skill?", offer.line)
        assertEquals(listOf(offer), desk.pending())
        val stored = offers()!!.offers.single()
        assertEquals(listOf(SIGNATURE, "c-1", recording.request, "1000"), listOf(stored.signature, stored.conversation, stored.request, "${stored.created}"))
        assertEquals(steps, stored.steps)
        assertTrue(desk.edit(offer.id) is SuggestionEditing.Gone)
        assertEquals(listOf(offer.id), desk.pending().map { it.id })
    }

    // 6. No offer for a signature whose offer waits, whose draft waits for review, that the owner rejected, or that
    // became a skill.
    @Test
    fun noOfferForASignatureThatWaitsIsDraftedWasRejectedOrBecameASkill() = runTest {
        assertNotNull(offered("waits"))
        assertNull(offered("waits"))

        val (_, staged) = drafted()
        assertNull(offered())

        val rejected = offered("rejected")!!
        assertEquals(SuggestionOutcome.Rejected, desk.answer(rejected.id, SuggestionAnswer.REJECT))
        assertNull(offered("rejected"))

        val results = store.approveAll(staged.group, group(staged.group).map { ref(it) })
        assertTrue(results.all { it is ChangeResult.Done })
        assertTrue(group(staged.group).isEmpty())
        assertNull(offered())
        assertEquals(listOf(SkillOffers.fingerprint(SIGNATURE)), offers()!!.made)
    }

    // 7. A signature that counted past 2 while its context could not offer (the switch off) is offered at its next
    // verified run, because the offer reads no count.
    @Test
    fun aSignatureCountedPastTwoWithoutAnOfferIsOfferedAtItsNextRun() = runTest {
        val counting = StoreGuidance(store, store.pin(), LearningScope.COUNTS)
        repeat(3) { counting.routineWrites.countSignature(SIGNATURE) }
        assertNull(counting.learning.offerSkill(SIGNATURE, recording, null))

        val learning = StoreGuidance(store, store.pin(), LearningScope.FULL)
        assertEquals(4, learning.routineWrites.countSignature(SIGNATURE))
        assertNotNull(learning.learning.offerSkill(SIGNATURE, recording, null))
    }

    // 8. A draft is two pending candidates of one group at the first free folder name; the offer leaves the ledger and
    // nothing is approved.
    @Test
    fun aDraftIsStagedAtTheFirstFreeFolderAsTwoPendingCandidates() = runTest {
        // An active skill takes `late-to-ana`, a pending candidate `-2`, a document of a folder's record `-3`, and an
        // ignored version of a new path `-4`.
        val own = store.save(OwnEdit(null, Layout.skillPath("late-to-ana"), "---\nname: late-to-ana\ndescription: Mine.\n---\n", null)) as ChangeResult.Done
        assertTrue(store.folder.startWrite("folder", own.item, own.revision, "f", PublishTarget.COPY))
        store.folder.created("folder", own.item, "doc", "skills/late-to-ana-3/SKILL.md")
        val import = store.stage("skills.zip", listOf(StagedFile("skills/late-to-ana-2/notes.md", byteArrayOf(1)), StagedFile("skills/late-to-ana-4/notes.md", byteArrayOf(2))))
        assertTrue(store.ignore(ref(group(import.importId).single { it.path.startsWith("skills/late-to-ana-4/") })))
        val before = store.view().items.size

        val (offer, staged) = drafted()

        val candidates = group(staged.group)
        assertEquals(DraftStaging.Staged(SkillOffers.fingerprint(SIGNATURE), 2, "Late to Ana"), staged)
        assertEquals(listOf(Layout.skillPath("late-to-ana-5"), Layout.routinePath("late-to-ana-5")), candidates.map { it.path })
        assertTrue(candidates.all { it.origin == Origin.Drafted("Late to Ana") && it.item == null })
        val skill = SkillFormat.read(Layout.check(candidates[0].path) as PathCheck.Skill, store.review(candidates[0].id)!!.text!!.encodeToByteArray()) as SkillRead.Used
        assertEquals(listOf("late-to-ana-5", "Tells a contact in fixtures that I'm late: \"now\", with a colon."), listOf(skill.head.name, skill.head.description))
        assertEquals("\nOpen the chat, type the message and send it.\n", skill.body)
        assertEquals(before, store.view().items.size)
        assertTrue(desk.pending().none { it.id == offer })
        assertEquals(DraftStaging.Gone, desk.stageDraft(offer, draft()))
    }

    // 9. Approving the group commits both files as Kestrel's private revisions, learned and stamped, and the routine
    // matches through the guidance.
    @Test
    fun approvingTheGroupCommitsBothFilesPrivateLearnedAndStamped() = runTest {
        val (_, staged) = drafted()
        now = 5_000

        val results = store.approveAll(staged.group, group(staged.group).map { ref(it) })

        val done = results.map { it as ChangeResult.Done }
        val details = done.map { store.itemDetail(it.item)!!.approved!! }
        assertTrue(details.all { it.origin == Origin.Kestrel && it.private })
        val usages = rows.read { UseRows.items(it).values.toList() }
        assertEquals(done.map { it.item }.toSet(), usages.map(ItemUsage::of).toSet())
        assertTrue(usages.all { it.provenance == Provenance.LEARNED && it.since?.time == 5_000L })
        val routines = StoreGuidance(store, store.pin(), LearningScope.FULL).routines().map { it.routine }
        assertEquals("Late to Ana", RoutineMatcher.match("send Mila a fixtures message that I'm late", routines, emptySet(), setOf("Mila"))!!.routine.name)
    }

    // 10. A drafted routine that an approved routine overlaps by then, by name or a phrasing, is not approved.
    @Test
    fun aDraftedRoutineThatAnApprovedRoutineOverlapsIsNotApproved() = runTest {
        val (_, staged) = drafted()
        val routineFile = group(staged.group).single { it.path.endsWith(Layout.ROUTINE_FILE) }
        val named = approvedRoutine("mine", routine("late to  ANA", listOf("ping {contact} on fixtures with {text}")))

        assertEquals(ChangeResult.Overlaps, store.approve(ref(routineFile)))
        assertEquals(listOf(routineFile.id), group(staged.group).filter { it.path.endsWith(Layout.ROUTINE_FILE) }.map { it.id })
        assertEquals(listOf("late to  ANA"), store.skills.approvedRoutines().map { it.name })

        assertTrue(store.delete(named.item, named.revision))
        approvedRoutine("other", routine("Other", listOf("tell {contact} in fixtures that {text}")))

        assertEquals(ChangeResult.Overlaps, store.approve(ref(routineFile)))
        assertEquals(listOf("Other"), store.skills.approvedRoutines().map { it.name })
        assertEquals(2, group(staged.group).size)
    }

    // [routine], approved at once in the skill folder [folder].
    private suspend fun approvedRoutine(folder: String, routine: Routine): ChangeResult.Done =
        store.commitKestrel(OwnEdit(null, Layout.routinePath(folder), RoutineFormat.write(routine).decodeToString(), null), Privacy.PRIVATE, LineOrigin.OWNER) as ChangeResult.Done

    // 11. Reject of an offer and "Drop this draft" keep the signature away.
    @Test
    fun rejectAndDropKeepTheSignatureAway() = runTest {
        val offer = offered("rejected")!!
        assertEquals(SuggestionOutcome.Rejected, desk.answer(offer.id, SuggestionAnswer.REJECT))
        assertNull(offered("rejected"))

        val (_, staged) = drafted()
        assertEquals(2, store.dropImport(staged.group))
        assertTrue(store.view().pending.isEmpty())
        assertNull(offered())
        assertTrue(rows.read { tables -> tables.usage(UsageIds.REJECTED)!!.payload!!.let(RowCodec::rejected)!!.rejected }.contains(SkillOffers.fingerprint(SIGNATURE)))
    }

    // 12. The ledger finds an offer by its id: Accept wants its draft with the offer's recording, and the offer waits until
    // it is staged; a 7-day-old offer is gone.
    @Test
    fun theLedgerFindsAnOfferByIdUntilItsSevenDaysPass() = runTest {
        val offer = offered()!!

        val wanted = desk.answer(offer.id, SuggestionAnswer.ACCEPT) as SuggestionOutcome.DraftWanted
        assertEquals(offer.id, wanted.offer)
        assertEquals(listOf(recording.request, SIGNATURE, "c-1"), listOf(wanted.recording.request, wanted.recording.signature, wanted.conversation))
        assertEquals(steps, wanted.recording.steps)
        assertEquals(listOf(offer), desk.pending())

        now += WaitingSuggestions.LIFETIME_MILLIS + 1
        assertTrue(desk.pending().isEmpty())
        assertEquals(SuggestionOutcome.Gone, desk.answer(offer.id, SuggestionAnswer.ACCEPT))
        assertEquals(DraftStaging.Gone, desk.stageDraft(offer.id, draft()))
    }

    private companion object {
        const val SIGNATURE = "messaging.send_text.fixtures"
        val PHRASINGS = listOf("send {contact} a fixtures message that {text}", "tell {contact} in fixtures that {text}", "fixtures message to {contact} saying {text}")
    }
}
