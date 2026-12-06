package dev.kestrel.customization.learning

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.agent.guidance.SuggestionOutcome
import dev.kestrel.agent.memory.MemoryDraft
import dev.kestrel.agent.memory.RoutePath
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.routes.SuggestionDesk
import dev.kestrel.customization.routes.SuggestionEdit
import dev.kestrel.customization.routes.SuggestionEditing
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Fingerprint
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow
import dev.kestrel.customization.testing.MemoryRows
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one ledger of waiting suggestions for the route lines and the memory entries (spec 22.8.1; plan 8H, Task 7, "Changes to the design" 22). */
class WaitingSuggestionsTest {
    private val rows = MemoryRows()
    private var now = 1_000L
    private var ids = 0
    private val store = CustomizationStore(CustomizationContext.Owner, rows, { now }, { "id${++ids}" })
    private val desk = SuggestionDesk(store)

    private fun route(packageName: String, path: String) = RouteDraft(packageName, packageName.substringAfterLast('.'), path, null, null)

    // A route's suggestion after its second verified proposal.
    private suspend fun suggested(draft: RouteDraft) = desk.proposeRoutes(listOf(draft)).ifEmpty { desk.proposeRoutes(listOf(draft)) }

    // 12. answer and edit find a route's and a memory entry's suggestion by its id; a 7-day-old one of each kind is gone;
    // a route that plan 8E rejected stays away, and a rejected memory line keeps no route away.
    @Test
    fun theLedgerHoldsRoutesAndMemoryEntriesAlike() = runTest {
        val viber = route(VIBER, "tap \"Chats\"")
        // Plan 8E's rejection, as its store wrote it: the SHA-256 of the app and the route's key.
        val old = Fingerprint.of("$VIBER\n${RoutePath.key(viber.path)}".encodeToByteArray())
        rows.write { it.putUsage(UsageRow(UsageIds.REJECTED, RowCodec.rejectedPayload(RowCodec.RejectedSuggestions(listOf(old))))) }

        val chats = suggested(route(TELEGRAM, "tap \"Chats\"")).single()
        now += 1
        val ana = desk.proposeMemory(listOf(MemoryDraft("Ana → contact Ana Petrović"))).single()
        assertEquals(listOf(chats.id, ana.id), desk.pending().map { it.id })

        assertTrue((desk.edit(chats.id) { false } as SuggestionEditing.Waits).edit is SuggestionEdit.Route)
        assertTrue((desk.edit(ana.id) { false } as SuggestionEditing.Waits).edit is SuggestionEdit.Memory)
        assertEquals(SuggestionOutcome.Rejected, desk.answer(ana.id, SuggestionAnswer.REJECT))
        assertEquals(SuggestionOutcome.Accepted(RouteLines.path(TELEGRAM)), desk.answer(chats.id, SuggestionAnswer.ACCEPT))

        repeat(2) { assertTrue(desk.proposeRoutes(listOf(viber)).isEmpty()) }
        val calls = suggested(route(TELEGRAM, "tap \"Calls\"")).single()
        val mila = desk.proposeMemory(listOf(MemoryDraft("Mila = park"))).single()
        assertEquals(SuggestionOutcome.Accepted(Layout.OWNER_MEMORY), desk.answer(mila.id, SuggestionAnswer.ACCEPT))

        val bakery = desk.proposeMemory(listOf(MemoryDraft("bakery = Hleb i kifle"))).single()
        now += WaitingSuggestions.LIFETIME_MILLIS
        assertEquals(listOf(calls.id, bakery.id), desk.pending().map { it.id })
        now += 1
        assertTrue(desk.pending().isEmpty())
        assertEquals(SuggestionOutcome.Gone, desk.answer(calls.id, SuggestionAnswer.ACCEPT))
        assertEquals(SuggestionEditing.Gone, desk.edit(bakery.id))
    }

    private companion object {
        const val TELEGRAM = "org.telegram.messenger"
        const val VIBER = "com.viber.voip"
    }
}
