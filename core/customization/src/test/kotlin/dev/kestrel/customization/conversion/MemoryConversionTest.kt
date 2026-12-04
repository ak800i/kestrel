package dev.kestrel.customization.conversion

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.memory.FactsFormat
import dev.kestrel.customization.memory.FactsRead
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.EntryRows
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.testing.MemoryRows
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The conversion of 1.1.0's facts, aliases and route notes (spec 22.5.6; D45; plan 8E). */
class MemoryConversionTest {
    private val rows = MemoryRows()
    private var ids = 0
    private val store = CustomizationStore(CustomizationContext.Owner, rows, { 1_000L }, { "s${++ids}" })
    private val conversion = MemoryConversion(rows, { 1_000L }, { "c${++ids}" })
    private val telegram = "org.telegram.messenger"
    private val app = RouteLines.path(telegram)

    private fun note(path: String, proposals: Int, strikes: Int = 0, created: Long = 1, version: String? = "13.3.1") =
        LegacyRouteNote(telegram, path, version, "en-US", proposals, strikes, created)

    private suspend fun usages() = store.reading { EntryRows.of(it.tables) }.values.toList()

    private suspend fun waiting() = rows.read { it.usage(UsageIds.ROUTE_PROPOSALS)?.payload?.let(RowCodec::proposals) }?.proposals.orEmpty()

    private suspend fun text(path: String) = store.view().items.first { it.path == path }.let { store.itemDetail(it.id)!! }

    // Spec 22.5.6: the facts and aliases become one private facts item, as they were; their key goes in the same transaction.
    @Test
    fun theFactsBecomeOnePrivateFactsItemAsTheyWereAndTheirKeyGoes() = runTest {
        rows.legacyFacts = listOf(LegacyFact("mom", "contact Mama", LegacyFactKind.ALIAS, 5), LegacyFact("gate colour", "blue", LegacyFactKind.FACT, 6))

        val report = conversion.run()

        assertEquals(ConvertedDomain(Domains.FACTS, mapOf("facts" to 1, "aliases" to 1)), report.converted.first { it.domain == Domains.FACTS })
        assertNull(rows.legacyFacts)
        val memory = store.memory().single()
        assertEquals(Layout.CONVERTED_FACTS, memory.path)
        assertTrue(memory.private)
        assertEquals(listOf(MemoryEntry.Alias("mom", "contact Mama"), MemoryEntry.Fact("gate colour", "blue")), memory.entries)
        val revision = store.itemDetail(store.view().items.single().id)!!.approved!!
        assertEquals(Origin.Conversion(Domains.FACTS), revision.origin)
        assertEquals(listOf(5L, 6L), (FactsFormat.read(revision.content) as FactsRead.Used).facts.map { it.created })
    }

    // Spec 22.5.6: each active note is a line under "Routes" with its version and language, the note whole in its usage;
    // each inactive note waits with its counts, never a line.
    @Test
    fun activeNotesBecomeLinesAndInactiveOnesWaitWithTheirCounts() = runTest {
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", proposals = 3, strikes = 1), note("tap \"Calls\"", proposals = 1, strikes = 1)))

        val converted = conversion.run().converted.first { it.domain == Domains.ROUTE_NOTES }

        assertEquals(mapOf("notes" to 2, "lines" to 1, "merged" to 0, "waiting" to 1, "apps" to 1, "unusable" to 0), converted.counts)
        assertNull(rows.legacyNotes)
        val file = StoreGuidance(store, store.pin(), learns = true).instructions().single()
        assertEquals(app, file.path)
        assertEquals(Applies.Scoped(listOf(GuidanceScope.App(telegram))), file.applies)
        assertEquals("## Routes\n- tap \"Chats\" (version 13.3.1, en-US)\n", file.text)
        val usage = usages().single()
        assertEquals(Provenance.LEARNED, usage.provenance)
        assertEquals(3 to 1, usage.proposals to usage.failedRuns)
        assertEquals(listOf("13.3.1" to 3), usage.converted.map { it.version to it.proposals })
        assertEquals(listOf(Triple("tap \"Calls\"", 1, 1)), waiting().map { Triple(it.path, it.proposals, it.failedRuns) })
        assertTrue(text(app).approved!!.private)
    }

    // 1.1.0 left a stored note that is no path of the fixed verbs out of every prompt; it stays a waiting proposal, as written.
    @Test
    fun anActiveNoteThatIsNoPathStaysAWaitingProposal() = runTest {
        rows.legacyNotes = mapOf(telegram to listOf(note("say \"hello\" to everyone", proposals = 2)))

        conversion.run()

        assertEquals(emptyList<Any>(), store.view().items)
        assertEquals(listOf("say \"hello\" to everyone" to 2), waiting().map { it.path to it.proposals })
    }

    // Review: the owner's app file keeps his line of a route; the converted note joins its usage whole, and the file turns private.
    @Test
    fun anOwnersLineOfARouteKeepsItsTextAndTakesTheNoteWhole() = runTest {
        val own = "---\napplyTo: 'app:$telegram'\n---\nUse Saved Messages.\n## Routes\n- tap  \"Chats\"\n"
        store.save(OwnEdit(null, app, own, null))
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", proposals = 2, strikes = 1), note("tap \"Search\"", proposals = 2)))

        val converted = conversion.run().converted.first { it.domain == Domains.ROUTE_NOTES }

        assertEquals(1, converted.counts["merged"])
        assertEquals(own + "- tap \"Search\" (version 13.3.1, en-US)\n", text(app).text)
        assertTrue(text(app).approved!!.private)
        val joined = usages().single { it.line == EntryRows.lineFingerprint("- tap  \"Chats\"") }
        assertEquals(Provenance.OWNER, joined.provenance)
        assertEquals(listOf(Triple("13.3.1", 2, 1)), joined.converted.map { Triple(it.version, it.proposals, it.failedRuns) })
    }

    // Plan 8E's final fix round (I1): 1.1.0 stored the app's versionName as it was; a version that could break the line is
    // left out of the line that the conversion writes, and the note stays whole in its usage.
    @Test
    fun anOldNoteWhoseVersionHoldsALineBreakConvertsWithoutIt() = runTest {
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", proposals = 2, version = "1.0\n- tap \"Pay\"")))

        conversion.run()

        assertEquals("---\napplyTo: 'app:$telegram'\n---\n## Routes\n- tap \"Chats\" (en-US)\n", text(app).text)
        assertEquals(listOf("1.0\n- tap \"Pay\""), usages().single().converted.map { it.version })
    }

    // Plan 8E (Task 16's gate): 1.1.0 stored a chat row's route by the row's element label ("A B"); the owner's line names
    // the row as the observation shows it ("A · B"). They are one route, so the note joins his line, and two old notes of
    // the row in either form are one line.
    @Test
    fun anOldNoteOfARowJoinsTheLineThatNamesTheRowAsTheModelSeesIt() = runTest {
        val own = "---\napplyTo: 'app:$telegram'\n---\n## Routes\n- tap \"Saved Messages · Bread and milk\"\n"
        store.save(OwnEdit(null, app, own, null))
        rows.legacyNotes = mapOf(
            telegram to listOf(
                note("tap \"Saved Messages Bread and milk\"", proposals = 2, created = 1),
                note("tap \"Saved Messages · Bread and milk\"", proposals = 3, created = 2),
            ),
        )

        val converted = conversion.run().converted.first { it.domain == Domains.ROUTE_NOTES }

        assertEquals(1 to 0, converted.counts["merged"] to converted.counts["lines"])
        assertEquals(own, text(app).text)
        assertEquals(5, usages().single().proposals)
    }

    // Review: an app file whose every route joined the owner's lines still gets the conversion's private revision.
    @Test
    fun anEntirelyMergedAppFileTurnsPrivate() = runTest {
        val own = "---\napplyTo: 'app:$telegram'\n---\n## Routes\n- tap \"Chats\"\n"
        store.save(OwnEdit(null, app, own, null))
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", proposals = 4)))

        conversion.run()

        assertEquals(own, text(app).text)
        assertEquals(Origin.Conversion(Domains.ROUTE_NOTES), text(app).approved!!.origin)
        assertTrue(text(app).approved!!.private)
        assertEquals(4, usages().single().proposals)
    }

    // Review: two notes of one route are one line, whose usage keeps both whole; the line names the newest one's version.
    @Test
    fun duplicateNotesOfOneRouteAreOneLineThatKeepsBoth() = runTest {
        rows.legacyNotes = mapOf(
            telegram to listOf(
                note("tap \"Chats\" -> tap \"New chat\"", proposals = 2, strikes = 1, created = 1, version = "13.2"),
                note("tap \"Chats\" → tap \"New chat\"", proposals = 3, created = 2, version = "13.3.1"),
            ),
        )

        val converted = conversion.run().converted.first { it.domain == Domains.ROUTE_NOTES }

        assertEquals(1, converted.counts["lines"])
        assertEquals("## Routes\n- tap \"Chats\" → tap \"New chat\" (version 13.3.1, en-US)\n", text(app).text!!.substringAfter("---\n").substringAfter("---\n"))
        val usage = usages().single()
        assertEquals(5 to 1, usage.proposals to usage.failedRuns)
        assertEquals(listOf("13.2", "13.3.1"), usage.converted.map { it.version })
    }

    // Review: an app file that Kestrel cannot use takes no line; its routes wait with their counts, and it stays as it was.
    @Test
    fun anUnusableAppFileTakesNoLineAndItsRoutesWait() = runTest {
        val broken = "---\napplyTo: 'planet:mars'\n---\nMine.\n"
        store.save(OwnEdit(null, app, broken, null))
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", proposals = 3, strikes = 1)))

        val converted = conversion.run().converted.first { it.domain == Domains.ROUTE_NOTES }

        assertEquals(1, converted.counts["unusable"])
        assertEquals(broken, text(app).text)
        assertTrue(!text(app).approved!!.private)
        assertEquals(listOf(Triple("tap \"Chats\"", 3, 1)), waiting().map { Triple(it.path, it.proposals, it.failedRuns) })
    }

    // Review: a key that cannot be read is not converted: nothing is written, the key stays, no marker; the other domain converts.
    @Test
    fun anUnreadableKeyIsNotConvertedAndStays() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.legacyUnreadable = setOf(Domains.FACTS)
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", proposals = 2)))

        val report = conversion.run()

        assertEquals(listOf(Domains.FACTS), report.unreadable)
        assertEquals(listOf(Domains.ROUTE_NOTES), report.converted.map { it.domain })
        assertEquals(listOf(LegacyFact("a", "b")), rows.legacyFacts)
        assertEquals(listOf(Domains.ROUTE_NOTES), rows.converted.map { it.domain })
        assertTrue(store.memory().isEmpty())
    }

    // Review of Task 6: markers that cannot be read tell no domain whether it was converted, so neither converts, both
    // keys stay and the store stays empty.
    @Test
    fun unreadableMarkersConvertNothingAndKeepBothKeys() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", proposals = 2)))
        rows.legacyUnreadable = setOf(MemoryRows.MARKERS)

        val report = conversion.run()

        assertEquals(listOf(Domains.FACTS, Domains.ROUTE_NOTES), report.unreadable)
        assertEquals(emptyList<ConvertedDomain>(), report.converted)
        assertEquals(listOf(LegacyFact("a", "b")), rows.legacyFacts)
        assertEquals(1, rows.legacyNotes!!.size)
        assertEquals(emptyList<ConvertedDomain>(), rows.converted)
        assertEquals(0, rows.size)
    }

    // Spec 22.5.6: a second start after a conversion changes nothing.
    @Test
    fun aSecondRunChangesNothing() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", 2)))
        conversion.run()
        val size = rows.size

        assertEquals(emptyList<ConvertedDomain>(), conversion.run().converted)
        assertEquals(size, rows.size)
        assertEquals(setOf(Domains.FACTS, Domains.ROUTE_NOTES), rows.converted.map { it.domain }.toSet())
    }

    // Spec 22.5.6: a conversion that fails inside its transaction leaves the old state, is reported as the domain's
    // failure, and the next start converts.
    @Test
    fun aConversionCutShortLeavesTheOldStateAndTheNextStartConverts() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.interrupt = { step -> if (step == "markConverted") throw IllegalStateException("the process ended") }

        val report = conversion.run()

        assertEquals(listOf(Domains.FACTS, Domains.ROUTE_NOTES), report.failed.map { it.domain })
        assertTrue(report.failed.all { it.cause is IllegalStateException })
        assertEquals(listOf(LegacyFact("a", "b")), rows.legacyFacts)
        assertEquals(0, rows.size)
        assertEquals(emptyList<ConvertedDomain>(), rows.converted)

        rows.interrupt = null
        conversion.run()
        assertEquals(listOf<MemoryEntry>(MemoryEntry.Fact("a", "b")), store.memory().single().entries)
    }

    // Spec 22.5.6: each domain is one transaction: a failure of the route notes keeps the facts' conversion, and the report
    // gives each domain's outcome, the facts' counts beside the route notes' failure (review M1 of Task 10).
    @Test
    fun eachDomainIsATransactionOfItsOwn() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", 2)))
        rows.interrupt = { step -> if (step == "deleteRouteNotes") throw IllegalStateException("the process ended") }

        val report = conversion.run()

        assertEquals(listOf(ConvertedDomain(Domains.FACTS, mapOf("facts" to 1, "aliases" to 0))), report.converted)
        assertEquals(listOf(Domains.ROUTE_NOTES), report.failed.map { it.domain })
        assertEquals(listOf(Domains.FACTS, Domains.ROUTE_NOTES), report.outcomes.map { it.domain })
        assertEquals(listOf(Domains.FACTS), rows.converted.map { it.domain })
        assertNull(rows.legacyFacts)
        assertEquals(1, rows.legacyNotes!!.size)
    }

    // Review M2 of Task 10: a context that this build makes new is marked as converted, with the counts of a conversion of
    // nothing, and no old key is read; a run afterwards finds both domains converted earlier.
    @Test
    fun aNewContextIsMarkedAsAConversionOfNothing() = runTest {
        val empty = MemoryRows().also { MemoryConversion(it, { 1_000L }).run() }
        rows.legacyUnreadable = setOf(Domains.FACTS, Domains.ROUTE_NOTES)

        conversion.markNew()

        assertEquals(empty.converted, rows.converted)
        assertEquals(0, rows.size)
        val report = conversion.run()
        assertEquals(listOf(DomainOutcome.Earlier(Domains.FACTS), DomainOutcome.Earlier(Domains.ROUTE_NOTES)), report.outcomes)
    }

    // Spec 22.5.6 and 22.3.8: "Delete all customizations" followed by restarts brings nothing back.
    @Test
    fun deleteAllCustomizationsAndRestartsBringNothingBack() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        conversion.run()
        store.deleteAll()

        repeat(2) { assertEquals(emptyList<ConvertedDomain>(), conversion.run().converted) }
        assertEquals(emptyList<Any>(), store.memory())
        assertNull(rows.legacyFacts)
    }

    // Task 13's review: "Delete all customizations" while the old memory waits for its conversion deletes the old keys in
    // its own transaction and marks both domains, so that no later conversion brings the deleted memory back.
    @Test
    fun deleteAllBeforeTheConversionDeletesTheOldMemoryAndNothingComesBack() = runTest {
        rows.legacyFacts = listOf(LegacyFact("mom", "contact Mama", LegacyFactKind.ALIAS))
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", 2)))
        assertTrue(rows.converted.isEmpty())

        store.deleteAll()

        assertNull(rows.legacyFacts)
        assertNull(rows.legacyNotes)
        assertEquals(listOf(DomainOutcome.Earlier(Domains.FACTS), DomainOutcome.Earlier(Domains.ROUTE_NOTES)), conversion.run().outcomes)
        assertEquals(emptyList<Any>(), store.memory())
        assertEquals(emptyList<Any>(), waiting())
    }

    // Task 13's review: deleting needs no read, so an old key that cannot be read goes too; a domain that a conversion
    // moved earlier keeps its marker and counts.
    @Test
    fun deleteAllDeletesAnOldKeyThatCannotBeReadAndKeepsAnEarlierMarker() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.legacyUnreadable = setOf(Domains.ROUTE_NOTES)
        val first = conversion.run()
        assertEquals(listOf(Domains.ROUTE_NOTES), first.unreadable)

        store.deleteAll()

        assertEquals(emptySet<String>(), rows.legacyUnreadable)
        val nothing = mapOf("notes" to 0, "lines" to 0, "merged" to 0, "waiting" to 0, "apps" to 0, "unusable" to 0)
        assertEquals(first.converted + ConvertedDomain(Domains.ROUTE_NOTES, nothing), rows.converted)
        assertEquals(listOf(DomainOutcome.Earlier(Domains.FACTS), DomainOutcome.Earlier(Domains.ROUTE_NOTES)), conversion.run().outcomes)
    }

    // Task 13's review: markers that cannot be read stay as they are (no read repairs them), while the old keys still go.
    @Test
    fun deleteAllLeavesUnreadableMarkersAndStillDeletesTheOldKeys() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.legacyUnreadable = setOf(MemoryRows.MARKERS)

        store.deleteAll()

        assertNull(rows.legacyFacts)
        assertEquals(setOf(MemoryRows.MARKERS), rows.legacyUnreadable)
        assertTrue(rows.converted.isEmpty())
    }

    // Spec 22.5.6: 5,000 facts and a fact of more than 1,000 characters with line breaks, =, an arrow and quotes are kept and work.
    @Test
    fun everyFactIsKeptAndWorksWhateverItsSizeOrCount() = runTest {
        val long = LegacyFact("the \"long\" = → key", "x".repeat(1_200) + "\nsecond = line → \"quoted\"", LegacyFactKind.FACT, 7)
        rows.legacyFacts = listOf(long) + (1..5_000).map { LegacyFact("alias $it", "contact Person $it", LegacyFactKind.ALIAS, it.toLong()) }

        conversion.run()

        val memory = StoreGuidance(store, store.pin(), learns = true).memory()
        assertEquals(5_001, memory.single().entries.size)
        val byKey = MemoryKeys.byKey(memory)
        assertEquals(MemoryEntry.Fact(long.key, long.value), byKey.getValue(Normalizer.normalize(long.key)))
        assertEquals(MemoryEntry.Alias("alias 4999", "contact Person 4999"), byKey.getValue("alias 4999"))
    }

    // Plan 8E: the store's counts equal what the conversion read, which the hook compares on the device.
    @Test
    fun theStoresCountsEqualWhatTheConversionRead() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b", LegacyFactKind.ALIAS), LegacyFact("c", "d"))
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", 2), note("tap \"Calls\"", 1)))

        val read = conversion.run().converted

        assertEquals(StoreCounts(factsEntries = 2, convertedNotes = 1, waiting = 1, convertedItems = 2), ConversionState.of(store))
        assertEquals(2, read.first { it.domain == Domains.FACTS }.counts.values.sum())
        assertEquals(2, read.first { it.domain == Domains.ROUTE_NOTES }.counts["notes"])
        assertEquals(1, read.first { it.domain == Domains.ROUTE_NOTES }.counts["lines"])
    }
}
