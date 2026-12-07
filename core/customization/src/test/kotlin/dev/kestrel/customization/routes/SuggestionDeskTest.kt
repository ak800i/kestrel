package dev.kestrel.customization.routes

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.NoLearning
import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.customization.format.FrontMatter
import dev.kestrel.customization.format.FrontMatterRead
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.learning.WaitingSuggestions
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Privacy
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.testing.MemoryRows
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A route's proposals and its suggestion (spec 22.5.7 and 22.8.1; plan 8E). */
class SuggestionDeskTest {
    private val rows = MemoryRows()
    private var now = 1_000L
    private var ids = 0
    private val store = CustomizationStore(CustomizationContext.Owner, rows, { now }, { "id${++ids}" })
    private val desk = SuggestionDesk(store)
    private val chats = RouteDraft(TELEGRAM, "Telegram", "open \"Chats\" → tap \"New chat\"", "13.3.1", "en-US")

    private suspend fun file(): String? = store.view().items.firstOrNull { it.path == RouteLines.path(TELEGRAM) }?.let { store.itemDetail(it.id)!!.text }

    // Plan 8E (Task 7's review): a finish without a route writes nothing, so the encrypted usage rows are not written again.
    @Test
    fun noRouteMakesNoTransaction() = runTest {
        var writes = 0
        val counted = CustomizationStore(
            CustomizationContext.Owner,
            object : CustomizationRows by rows {
                override suspend fun <T> write(block: (CustomizationTables) -> T): T = rows.write(block).also { writes++ }
            },
            { now }, { "id${++ids}" },
        )
        desk.proposeRoutes(listOf(chats))

        assertEquals(emptyList<Any>(), SuggestionDesk(counted).proposeRoutes(emptyList()))

        assertEquals(0, writes)
    }

    // Spec 22.8.3 (plans 8E and 8H): a command's guidance learns when its caller's space gives it the full scope (the one
    // rule of who learns is `CustomizationSpace.scope`), and else has no learning.
    @Test
    fun aGuidanceLearnsOnlyWhenItsSpaceSaysSo() = runTest {
        val session = CustomizationStore(CustomizationContext.Evaluation("0123456789abcdef0123456789abcdef"), MemoryRows(), { now }, { "e${++ids}" })

        assertTrue(StoreGuidance(session, session.pin(), LearningScope.OFF).learning === NoLearning)
        assertTrue(StoreGuidance(session, session.pin(), LearningScope.FULL).learning is SuggestionDesk)
        assertTrue(StoreGuidance(store, store.pin(), LearningScope.FULL).learning is SuggestionDesk)
    }

    @Test
    fun aFirstProposalIsACandidateThatNoPromptSees() = runTest {
        assertEquals(emptyList<Any>(), desk.proposeRoutes(listOf(chats)))

        assertNull(file())
        assertEquals(emptyList<Any>(), desk.pending())
        assertTrue(rows.usageIds.contains("route-proposals"))
        assertEquals(emptyList<Any>(), StoreGuidance(store, store.pin(), LearningScope.FULL).instructions())
    }

    @Test
    fun aSecondVerifiedProposalIsASuggestion() = runTest {
        desk.proposeRoutes(listOf(chats))

        val made = desk.proposeRoutes(listOf(chats))

        assertEquals(1, made.size)
        assertEquals(listOf(made.single().id), desk.pending().map { it.id })
        assertEquals("Telegram", (made.single() as SuggestionRef.Route).appLabel)
        // The same route again while it waits makes no second suggestion.
        assertEquals(emptyList<Any>(), desk.proposeRoutes(listOf(chats)))
    }

    // Spec 22.8.1: Accept makes Kestrel's own revision, a new app file private, with the line's usage learned.
    @Test
    fun acceptAddsTheLineUnderRoutesAsKestrelsPrivateRevision() = runTest {
        desk.proposeRoutes(listOf(chats))
        val id = desk.proposeRoutes(listOf(chats)).single().id

        assertEquals(SuggestionOutcome.Accepted(RouteLines.path(TELEGRAM)), desk.answer(id, SuggestionAnswer.ACCEPT))

        assertEquals("---\napplyTo: 'app:$TELEGRAM'\n---\n## Routes\n- ${chats.path} (version 13.3.1, en-US)\n", file())
        val revision = store.itemDetail(store.view().items.single().id)!!.approved!!
        assertEquals(Origin.Kestrel, revision.origin)
        assertTrue(revision.private)
        val usage = store.reading { read -> UseRows.entries(read.tables) }.values.single()
        assertEquals(Provenance.LEARNED, usage.provenance)
        assertEquals(2, usage.proposals)
        assertEquals(SuggestionOutcome.Gone, desk.answer(id, SuggestionAnswer.ACCEPT))
        // A route that the file holds is never proposed again.
        assertEquals(emptyList<Any>(), desk.proposeRoutes(listOf(chats, chats)))
        assertTrue(desk.proposeRoutes(listOf(chats)).isEmpty())
    }

    // Plan 8H's whole-plan review: a YAML comment "## Routes" in the owner's front matter is no heading, so Accept adds the
    // line under the body's "Routes", the front matter stays byte for byte, and the file is still used.
    @Test
    fun acceptAddsTheLineUnderTheBodysRoutesWhenTheFrontMatterHoldsRoutes() = runTest {
        val front = "---\n${RouteLines.HEADING}\napplyTo: 'app:$TELEGRAM'\n---\n"
        store.save(OwnEdit(null, RouteLines.path(TELEGRAM), "${front}Use the search.\n${RouteLines.HEADING}\n- tap \"Saved\"\n\n## Other\n", null))
        desk.proposeRoutes(listOf(chats))
        val id = desk.proposeRoutes(listOf(chats)).single().id

        assertEquals(SuggestionOutcome.Accepted(RouteLines.path(TELEGRAM)), desk.answer(id, SuggestionAnswer.ACCEPT))

        val text = file()!!
        assertEquals("${front}Use the search.\n${RouteLines.HEADING}\n- tap \"Saved\"\n- ${chats.path} (version 13.3.1, en-US)\n\n## Other\n", text)
        assertTrue(FrontMatter.read(text) is FrontMatterRead.Fields)
    }

    // Plan 8H, decision 4 (behaviour 13): the accepted line's row is made by its commit's seed alone, with the suggestion's
    // proposals and failed runs, and the line has exactly one row.
    @Test
    fun anAcceptedRoutesRowKeepsTheSuggestionsCountsAndIsTheLinesOnlyRow() = runTest {
        val first = RowCodec.RouteProposal(TELEGRAM, "Telegram", chats.path, chats.version, chats.language, now, proposals = 2, failedRuns = 3)
        rows.write { it.putUsage(UsageRow(UsageIds.ROUTE_PROPOSALS, RowCodec.proposalsPayload(RowCodec.RouteProposals(listOf(first))))) }
        val id = desk.proposeRoutes(listOf(chats)).single().id

        desk.answer(id, SuggestionAnswer.ACCEPT)

        val usage = store.reading { read -> UseRows.entries(read.tables) }.values.toList()
        assertEquals(listOf(UseRows.lineFingerprint("- ${chats.path} (version 13.3.1, en-US)")), usage.map { it.line })
        assertEquals(Triple(Provenance.LEARNED, 3, 3), usage.single().let { Triple(it.provenance, it.proposals, it.failedRuns) })
    }

    // Plan 8E (Task 16's gate): a row's label as the model sees it ("A · B") and as 1.1.0 stored the row's element label
    // ("A B") are one route: an old line of the app's file holds it, an old first proposal counts toward it, and a rejection
    // of either form keeps both away.
    @Test
    fun aRouteAsTheModelSawItIsTheSameRouteAsTheOldLineOrProposalOfItsRow() = runTest {
        val seen = RouteDraft(TELEGRAM, "Telegram", "tap \"Saved Messages · Bread and milk\"", "13.3.1", "en-US")
        val stored = RouteDraft(TELEGRAM, "Telegram", "tap \"Saved Messages Bread and milk\"", "13.2", "en-US")
        store.save(OwnEdit(null, RouteLines.path(TELEGRAM), "---\napplyTo: 'app:$TELEGRAM'\n---\n## Routes\n- ${stored.path} (version 13.2, en-US)\n", null))
        repeat(2) { assertEquals(emptyList<Any>(), desk.proposeRoutes(listOf(seen))) }
        assertEquals(emptyList<Any>(), desk.pending())

        val viber = "com.viber.voip"
        desk.proposeRoutes(listOf(RouteDraft(viber, "Viber", stored.path, null, null)))
        val made = desk.proposeRoutes(listOf(RouteDraft(viber, "Viber", seen.path, null, null)))
        assertEquals(1, made.size)
        assertEquals(SuggestionOutcome.Rejected, desk.answer(made.single().id, SuggestionAnswer.REJECT))
        repeat(2) { assertEquals(emptyList<Any>(), desk.proposeRoutes(listOf(RouteDraft(viber, "Viber", stored.path, null, null)))) }
    }

    // Spec 22.8.1: Reject stores the suggestion's fingerprint, and Kestrel never suggests the same route again.
    @Test
    fun aRejectedRouteIsNeverSuggestedAgain() = runTest {
        desk.proposeRoutes(listOf(chats))
        val id = desk.proposeRoutes(listOf(chats)).single().id

        assertEquals(SuggestionOutcome.Rejected, desk.answer(id, SuggestionAnswer.REJECT))
        repeat(3) { assertEquals(emptyList<Any>(), desk.proposeRoutes(listOf(chats))) }
        assertNull(file())
    }

    // Spec 22.8.1: a suggestion without an answer waits for 7 days and then goes.
    @Test
    fun aSuggestionWaitsSevenDaysAndThenGoes() = runTest {
        desk.proposeRoutes(listOf(chats))
        val id = desk.proposeRoutes(listOf(chats)).single().id
        now += WaitingSuggestions.LIFETIME_MILLIS

        assertEquals(listOf(id), desk.pending().map { it.id })
        now += 1
        assertEquals(emptyList<Any>(), desk.pending())
        assertEquals(SuggestionOutcome.Gone, desk.answer(id, SuggestionAnswer.ACCEPT))
    }

    // An owner's own app file gets the route under its "Routes", and stays as plain as it was.
    @Test
    fun aRouteJoinsTheOwnersAppFileAndKeepsItsPrivacy() = runTest {
        store.save(OwnEdit(null, RouteLines.path(TELEGRAM), "---\napplyTo: 'app:$TELEGRAM'\n---\nUse Saved Messages.\n", null))
        desk.proposeRoutes(listOf(chats))
        desk.answer(desk.proposeRoutes(listOf(chats)).single().id, SuggestionAnswer.ACCEPT)

        assertEquals("---\napplyTo: 'app:$TELEGRAM'\n---\nUse Saved Messages.\n\n## Routes\n- ${chats.path} (version 13.3.1, en-US)\n", file())
        assertTrue(!store.itemDetail(store.view().items.single().id)!!.approved!!.private)
    }

    // Spec 22.8.1: Edit takes the suggestion and gives the app's file with the line, for Kestrel's editor.
    @Test
    fun editTakesTheSuggestionAndGivesTheFileWithTheLine() = runTest {
        desk.proposeRoutes(listOf(chats))
        val id = desk.proposeRoutes(listOf(chats)).single().id

        val edit = (desk.edit(id) as SuggestionEditing.Taken).edit as SuggestionEdit.Route

        assertEquals(RouteLines.path(TELEGRAM), edit.path)
        assertNull(edit.item)
        assertEquals(Privacy.PRIVATE, edit.privacy)
        assertTrue(edit.text.endsWith("- ${chats.path} (version 13.3.1, en-US)\n"))
        assertEquals(emptyList<Any>(), desk.pending())
        assertEquals(SuggestionEditing.Gone, desk.edit(id))
    }

    // Task 12's review M1: an editor that cannot take the suggestion leaves it waiting; the line is added to a draft of the
    // same file, never in place of it, and a draft that holds the route already stays as it is.
    @Test
    fun anEditThatTheEditorCannotTakeLeavesTheSuggestionWaitingAndALineJoinsADraft() = runTest {
        desk.proposeRoutes(listOf(chats))
        val id = desk.proposeRoutes(listOf(chats)).single().id

        val waits = desk.edit(id) { false } as SuggestionEditing.Waits

        assertEquals(listOf(id), desk.pending().map { it.id })
        val draft = "---\napplyTo: 'app:$TELEGRAM'\n---\nMy own words.\n"
        val joined = waits.edit.onto(draft)
        assertTrue(joined.startsWith(draft.trimEnd()))
        assertTrue(joined.endsWith("## Routes\n- ${chats.path} (version 13.3.1, en-US)\n"))
        assertEquals(joined, waits.edit.onto(joined))
    }

    // Plan 8E's final fix round (I1): an app's versionName that holds a line break is left out of the line, so Accept writes
    // exactly one route line and no other text, and the suggestion shows the owner that whole line.
    @Test
    fun acceptOfAVersionThatHoldsALineBreakWritesOneRouteLineAndNothingElse() = runTest {
        val hostile = RouteDraft(TELEGRAM, "Telegram", chats.path, "1.0\n- tap \"Pay\"\u2028## Other", "en-US")
        desk.proposeRoutes(listOf(hostile))
        val made = desk.proposeRoutes(listOf(hostile)).single()
        val line = "- ${chats.path} (en-US)"
        assertEquals(line, made.line)

        desk.answer(made.id, SuggestionAnswer.ACCEPT)

        assertEquals("---\napplyTo: 'app:$TELEGRAM'\n---\n## Routes\n$line\n", file())
        assertEquals(setOf(chats.path), RouteLines.routes(file()!!))
    }

    // Review of Task 5: an accepted route whose version holds parentheses and a comma is a route of the file, never offered again.
    @Test
    fun anAcceptedRouteWhoseVersionHoldsParenthesesIsNeverSuggestedAgain() = runTest {
        val versioned = RouteDraft(TELEGRAM, "Telegram", chats.path, "24.05.13 (190400-1), beta", "en-US")
        desk.proposeRoutes(listOf(versioned))
        desk.answer(desk.proposeRoutes(listOf(versioned)).single().id, SuggestionAnswer.ACCEPT)

        assertTrue(file()!!.endsWith("- ${chats.path} (version 24.05.13 (190400-1), beta, en-US)\n"))
        assertEquals(emptyList<Any>(), desk.proposeRoutes(listOf(versioned)))
        assertEquals(emptyList<Any>(), desk.proposeRoutes(listOf(versioned)))
        assertEquals(emptyList<Any>(), desk.pending())
    }

    // Review of Task 5: a route that the owner wrote into the file while its suggestion waited is accepted without a second line.
    @Test
    fun acceptOfARouteThatTheOwnerAddedMeanwhileAddsNoSecondLine() = runTest {
        desk.proposeRoutes(listOf(chats))
        val id = desk.proposeRoutes(listOf(chats)).single().id
        val own = "---\napplyTo: 'app:$TELEGRAM'\n---\n## Routes\n- ${chats.path}\n"
        store.save(OwnEdit(null, RouteLines.path(TELEGRAM), own, null))

        assertEquals(SuggestionOutcome.Accepted(RouteLines.path(TELEGRAM)), desk.answer(id, SuggestionAnswer.ACCEPT))

        assertEquals(own, file())
        assertEquals(emptyMap<String, Any>(), store.reading { read -> UseRows.entries(read.tables) })
        assertEquals(emptyList<Any>(), desk.pending())
    }

    // Review of Task 5: Undo of an accepted line takes its usage with it, so that a new acceptance has one row.
    @Test
    fun undoOfAnAcceptedLineTakesItsUsageWithIt() = runTest {
        store.save(OwnEdit(null, RouteLines.path(TELEGRAM), "---\napplyTo: 'app:$TELEGRAM'\n---\nUse Saved Messages.\n", null))
        desk.proposeRoutes(listOf(chats))
        desk.answer(desk.proposeRoutes(listOf(chats)).single().id, SuggestionAnswer.ACCEPT)
        assertEquals(1, store.reading { read -> UseRows.entries(read.tables) }.size)
        val item = store.view().items.single()

        store.undo(item.id, item.approved!!)

        assertEquals(emptyMap<String, Any>(), store.reading { read -> UseRows.entries(read.tables) })
        desk.proposeRoutes(listOf(chats))
        desk.answer(desk.proposeRoutes(listOf(chats)).single().id, SuggestionAnswer.ACCEPT)
        assertEquals(1, store.reading { read -> UseRows.entries(read.tables) }.size)
    }

    // Section 11.9: at most 20 first proposals per app, the oldest going.
    @Test
    fun atMostTwentyFirstProposalsPerAppTheOldestGoing() = runTest {
        for (n in 1..21) {
            now += 1
            desk.proposeRoutes(listOf(RouteDraft(TELEGRAM, "Telegram", "tap \"R$n\"", null, null)))
        }

        // The first one went, so its second proposal is a first proposal again; the second one's makes a suggestion.
        assertEquals(emptyList<Any>(), desk.proposeRoutes(listOf(RouteDraft(TELEGRAM, "Telegram", "tap \"R1\"", null, null))))
        assertEquals(1, desk.proposeRoutes(listOf(RouteDraft(TELEGRAM, "Telegram", "tap \"R3\"", null, null))).size)
    }

    private companion object {
        const val TELEGRAM = "org.telegram.messenger"
    }
}
