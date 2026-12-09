package dev.kestrel.customization.conversion

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryKeys
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.Limits
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.format.RoutineProblem
import dev.kestrel.customization.format.RoutineRead
import dev.kestrel.customization.guidance.StoreGuidance
import dev.kestrel.customization.learning.LearningScope
import dev.kestrel.customization.memory.FactsFormat
import dev.kestrel.customization.memory.FactsRead
import dev.kestrel.customization.routes.RouteLines
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.ItemKind
import dev.kestrel.customization.store.Origin
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.RowCodec
import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import dev.kestrel.screen.model.Region
import dev.kestrel.screen.model.Signature
import dev.kestrel.screen.model.SignaturePart
import dev.kestrel.screen.model.WindowKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The conversion of 1.1.0's facts, aliases, route notes (plan 8E) and routines (plan 8F) (spec 22.5.6; D45). */
class MemoryConversionTest {
    private val rows = MemoryRows()
    private var ids = 0
    private val store = testStore(CustomizationContext.Owner, rows, { 1_000L }, { "s${++ids}" })
    private val conversion = MemoryConversion(rows, { 1_000L }, { "c${++ids}" })
    private val telegram = "org.telegram.messenger"
    private val app = RouteLines.path(telegram)

    private fun note(path: String, proposals: Int, strikes: Int = 0, created: Long = 1, version: String? = "13.3.1") =
        LegacyRouteNote(telegram, path, version, "en-US", proposals, strikes, created)

    private suspend fun usages() = store.reading { UseRows.entries(it.tables) }.values.toList()

    private suspend fun waiting() = rows.read { it.usage(UsageIds.ROUTE_PROPOSALS)?.payload?.let(RowCodec::proposals) }?.proposals.orEmpty()

    private suspend fun text(path: String) = store.view().items.first { it.path == path }.let { store.itemDetail(it.id)!! }

    // Spec 22.5.6: the facts and aliases become one private facts item, as they were; their key goes in the same transaction.
    @Test
    fun theFactsBecomeOnePrivateFactsItemAsTheyWereAndTheirKeyGoes() = runTest {
        rows.legacyFacts = listOf(LegacyFact("mom", "contact Mama", LegacyFactKind.ALIAS, 5), LegacyFact("gate colour", "blue", LegacyFactKind.FACT, 6))

        val report = conversion.run()

        assertEquals(ConvertedDomain("facts", mapOf("facts" to 1, "aliases" to 1)), report.converted.first { it.domain == "facts" })
        assertNull(rows.legacyFacts)
        val memory = store.memory().single()
        assertEquals(Layout.CONVERTED_FACTS, memory.path)
        assertTrue(memory.private)
        assertEquals(listOf(MemoryEntry.Alias("mom", "contact Mama"), MemoryEntry.Fact("gate colour", "blue")), memory.entries)
        val revision = store.itemDetail(store.view().items.single().id)!!.approved!!
        assertEquals(Origin.Conversion("facts"), revision.origin)
        assertEquals(listOf(5L, 6L), (FactsFormat.read(revision.content) as FactsRead.Used).facts.map { it.created })
    }

    // Spec 22.5.6: each active note is a line under "Routes" with its version and language, the note whole in its usage;
    // each inactive note waits with its counts, never a line.
    @Test
    fun activeNotesBecomeLinesAndInactiveOnesWaitWithTheirCounts() = runTest {
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", proposals = 3, strikes = 1), note("tap \"Calls\"", proposals = 1, strikes = 1)))

        val converted = conversion.run().converted.first { it.domain == "route-notes" }

        assertEquals(mapOf("notes" to 2, "lines" to 1, "merged" to 0, "waiting" to 1, "apps" to 1, "unusable" to 0), converted.counts)
        assertNull(rows.legacyNotes)
        val file = StoreGuidance(store, store.pin(), LearningScope.FULL).instructions().single()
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

        val converted = conversion.run().converted.first { it.domain == "route-notes" }

        assertEquals(1, converted.counts["merged"])
        assertEquals(own + "- tap \"Search\" (version 13.3.1, en-US)\n", text(app).text)
        assertTrue(text(app).approved!!.private)
        val joined = usages().single { it.line == UseRows.lineFingerprint("- tap  \"Chats\"") }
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

        val converted = conversion.run().converted.first { it.domain == "route-notes" }

        assertEquals(1 to 0, converted.counts["merged"] to converted.counts["lines"])
        assertEquals(own, text(app).text)
        assertEquals(5, usages().single().proposals)
    }

    // Plan 8H, decision 4 (behaviour 12): the app file is one commit whose seeds give each line its row: the added lines
    // learned and the joined line the owner's, each with its converted notes, and every line has exactly one row.
    @Test
    fun theRoutesConversionCommitsOneFileWhoseLinesEachHaveOneRowWithTheirNotes() = runTest {
        val own = "---\napplyTo: 'app:$telegram'\n---\n## Routes\n- tap \"Chats\"\n"
        val saved = store.save(OwnEdit(null, app, own, null)) as ChangeResult.Done
        rows.legacyNotes = mapOf(
            telegram to listOf(note("tap \"Chats\"", proposals = 2, strikes = 1), note("tap \"Search\"", proposals = 3), note("tap \"Calls\"", proposals = 4, strikes = 2)),
        )

        conversion.run()

        val detail = text(app)
        assertEquals(saved.revision, detail.item.previous)
        val lines = listOf("- tap \"Chats\"", "- tap \"Search\" (version 13.3.1, en-US)", "- tap \"Calls\" (version 13.3.1, en-US)")
        val byLine = lines.map { line -> usages().filter { it.line == UseRows.lineFingerprint(line) } }
        assertEquals(listOf(1, 1, 1), byLine.map { it.size })
        assertEquals(3, usages().size)
        assertEquals(
            listOf(Triple(Provenance.OWNER, 2, 1), Triple(Provenance.LEARNED, 3, 0), Triple(Provenance.LEARNED, 4, 2)),
            byLine.map { Triple(it.single().provenance, it.single().proposals, it.single().failedRuns) },
        )
        assertEquals(listOf(listOf(2), listOf(3), listOf(4)), byLine.map { rows -> rows.single().converted.map { it.proposals } })
    }

    // Review: an app file whose every route joined the owner's lines still gets the conversion's private revision.
    @Test
    fun anEntirelyMergedAppFileTurnsPrivate() = runTest {
        val own = "---\napplyTo: 'app:$telegram'\n---\n## Routes\n- tap \"Chats\"\n"
        store.save(OwnEdit(null, app, own, null))
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", proposals = 4)))

        conversion.run()

        assertEquals(own, text(app).text)
        assertEquals(Origin.Conversion("route-notes"), text(app).approved!!.origin)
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

        val converted = conversion.run().converted.first { it.domain == "route-notes" }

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

        val converted = conversion.run().converted.first { it.domain == "route-notes" }

        assertEquals(1, converted.counts["unusable"])
        assertEquals(broken, text(app).text)
        assertTrue(!text(app).approved!!.private)
        assertEquals(listOf(Triple("tap \"Chats\"", 3, 1)), waiting().map { Triple(it.path, it.proposals, it.failedRuns) })
    }

    // Review: a key that cannot be read is not converted: nothing is written, the key stays, no marker; the other domain converts.
    @Test
    fun anUnreadableKeyIsNotConvertedAndStays() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.legacyUnreadable = setOf(MemoryRows.Key.FACTS)
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", proposals = 2)))

        val report = conversion.run()

        assertEquals(listOf(ConversionDomain.FACTS), report.unreadable)
        assertEquals(listOf("route-notes", "routines"), report.converted.map { it.domain })
        assertEquals(listOf(LegacyFact("a", "b")), rows.legacyFacts)
        assertEquals(listOf("route-notes", "routines"), rows.converted.map { it.domain })
        assertTrue(store.memory().isEmpty())
    }

    // Review of Task 6: markers that cannot be read tell no domain whether it was converted, so neither converts, both
    // keys stay and the store stays empty.
    @Test
    fun unreadableMarkersConvertNothingAndKeepBothKeys() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", proposals = 2)))
        rows.legacyUnreadable = setOf(MemoryRows.Key.MARKERS)

        val report = conversion.run()

        assertEquals(ConversionDomain.entries, report.unreadable)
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
        assertEquals(setOf("facts", "route-notes", "routines"), rows.converted.map { it.domain }.toSet())
    }

    // Spec 22.5.6: a conversion that fails inside its transaction leaves the old state, is reported as the domain's
    // failure, and the next start converts.
    @Test
    fun aConversionCutShortLeavesTheOldStateAndTheNextStartConverts() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.interrupt = { step -> if (step == "markConverted") throw IllegalStateException("the process ended") }

        val report = conversion.run()

        assertEquals(ConversionDomain.entries, report.failed.map { it.domain })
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

        val routines = ConvertedDomain("routines", mapOf("routines" to 0, "signatures" to 0))
        assertEquals(listOf(ConvertedDomain("facts", mapOf("facts" to 1, "aliases" to 0)), routines), report.converted)
        assertEquals(listOf(ConversionDomain.ROUTE_NOTES), report.failed.map { it.domain })
        assertEquals(ConversionDomain.entries, report.outcomes.map { it.domain })
        assertEquals(listOf("facts", "routines"), rows.converted.map { it.domain })
        assertNull(rows.legacyFacts)
        assertEquals(1, rows.legacyNotes!!.size)
    }

    // Review M2 of Task 10: a context that this build makes new is marked as converted, with the counts of a conversion of
    // nothing, and no old key is read; a run afterwards finds every domain converted earlier.
    @Test
    fun aNewContextIsMarkedAsAConversionOfNothing() = runTest {
        val empty = MemoryRows().also { rows -> ConversionDomain.entries.forEach { MemoryConversion(rows, { 1_000L }).convert(it) } }
        rows.legacyUnreadable = setOf(MemoryRows.Key.FACTS, MemoryRows.Key.ROUTE_NOTES)

        conversion.markNew()

        assertEquals(empty.converted, rows.converted)
        assertEquals(0, rows.size)
        val report = conversion.run()
        assertEquals(ConversionDomain.entries.map { DomainOutcome.Earlier(it) }, report.outcomes)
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
    // its own transaction and marks every domain, so that no later conversion brings the deleted memory back.
    @Test
    fun deleteAllBeforeTheConversionDeletesTheOldMemoryAndNothingComesBack() = runTest {
        rows.legacyFacts = listOf(LegacyFact("mom", "contact Mama", LegacyFactKind.ALIAS))
        rows.legacyNotes = mapOf(telegram to listOf(note("tap \"Chats\"", 2)))
        assertTrue(rows.converted.isEmpty())

        store.deleteAll()

        assertNull(rows.legacyFacts)
        assertNull(rows.legacyNotes)
        assertEquals(ConversionDomain.entries.map { DomainOutcome.Earlier(it) }, conversion.run().outcomes)
        assertEquals(emptyList<Any>(), store.memory())
        assertEquals(emptyList<Any>(), waiting())
    }

    // Task 13's review: deleting needs no read, so an old key that cannot be read goes too; a domain that a conversion
    // moved earlier keeps its marker and counts.
    @Test
    fun deleteAllDeletesAnOldKeyThatCannotBeReadAndKeepsAnEarlierMarker() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.legacyUnreadable = setOf(MemoryRows.Key.ROUTE_NOTES)
        val first = conversion.run()
        assertEquals(listOf(ConversionDomain.ROUTE_NOTES), first.unreadable)

        store.deleteAll()

        assertEquals(emptySet<MemoryRows.Key>(), rows.legacyUnreadable)
        val nothing = mapOf("notes" to 0, "lines" to 0, "merged" to 0, "waiting" to 0, "apps" to 0, "unusable" to 0)
        assertEquals(first.converted + ConvertedDomain("route-notes", nothing), rows.converted)
        assertEquals(ConversionDomain.entries.map { DomainOutcome.Earlier(it) }, conversion.run().outcomes)
    }

    // Task 13's review: markers that cannot be read stay as they are (no read repairs them), while the old keys still go.
    @Test
    fun deleteAllLeavesUnreadableMarkersAndStillDeletesTheOldKeys() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.legacyUnreadable = setOf(MemoryRows.Key.MARKERS)

        store.deleteAll()

        assertNull(rows.legacyFacts)
        assertEquals(setOf(MemoryRows.Key.MARKERS), rows.legacyUnreadable)
        assertTrue(rows.converted.isEmpty())
    }

    // Spec 22.5.6: 5,000 facts and a fact of more than 1,000 characters with line breaks, =, an arrow and quotes are kept and work.
    @Test
    fun everyFactIsKeptAndWorksWhateverItsSizeOrCount() = runTest {
        val long = LegacyFact("the \"long\" = → key", "x".repeat(1_200) + "\nsecond = line → \"quoted\"", LegacyFactKind.FACT, 7)
        rows.legacyFacts = listOf(long) + (1..5_000).map { LegacyFact("alias $it", "contact Person $it", LegacyFactKind.ALIAS, it.toLong()) }

        conversion.run()

        val memory = StoreGuidance(store, store.pin(), LearningScope.FULL).memory()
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

        assertEquals(StoreCounts(factsEntries = 2, convertedNotes = 1, waiting = 1, convertedItems = 2, routines = 0, signatures = 0), ConversionState.of(store))
        assertEquals(2, read.first { it.domain == "facts" }.counts.values.sum())
        assertEquals(2, read.first { it.domain == "route-notes" }.counts["notes"])
        assertEquals(1, read.first { it.domain == "route-notes" }.counts["lines"])
    }

    // Plan 8F: a routine of 1.1.0's, in its stored form; its one step opens the settings.
    private fun routine(name: String, steps: List<RoutineStep> = listOf(RoutineStep("open_settings"))) = Routine(name, listOf("run the $name"), emptyList(), steps, created = 3)

    private suspend fun routineItems() = store.view().items.filter { it.kind == ItemKind.ROUTINE }

    private suspend fun signatures() = rows.read { it.usage(UsageIds.ROUTINE_SIGNATURES)?.payload?.let(RowCodec::signatures)?.counts }

    // Spec 22.5.6 (plan 8F): the routines and their signature counts move in one transaction: each routine is a private
    // routine.json of the conversion's origin with RoutineFormat's bytes, the counts are added into the store's, both keys
    // go, and the marker records what was read.
    @Test
    fun theRoutinesAndTheirSignaturesConvertInOneTransaction() = runTest {
        val morning = routine("Morning news")
        val mom = routine("call mom")
        rows.legacyRoutines = listOf(morning, mom)
        rows.legacySignatures = mapOf("open-viber" to 2, "call" to 1)
        assertEquals(1, store.skills.countSignature("open-viber"))

        val outcome = conversion.convert(ConversionDomain.ROUTINES)

        val counts = mapOf("routines" to 2, "signatures" to 2)
        assertEquals(DomainOutcome.Converted(ConversionDomain.ROUTINES, counts), outcome)
        assertEquals(listOf("skills/call-mom/routine.json", "skills/morning-news/routine.json"), routineItems().map { it.path }.sorted())
        for ((path, saved) in listOf("skills/morning-news/routine.json" to morning, "skills/call-mom/routine.json" to mom)) {
            val approved = text(path).approved!!
            assertTrue(approved.private)
            assertEquals(Origin.Conversion("routines"), approved.origin)
            assertArrayEquals(RoutineFormat.write(saved), approved.content)
        }
        assertEquals(mapOf("open-viber" to 3, "call" to 1), signatures())
        assertNull(rows.legacyRoutines)
        assertNull(rows.legacySignatures)
        assertEquals(ConvertedDomain("routines", counts), rows.converted.single { it.domain == "routines" })
    }

    // Spec 22.5.6: two names with one slug, a name that leaves no letter of a slug, and a name whose folder a skill holds
    // get unique slugs in stored order, and each name stays in its JSON.
    @Test
    fun eachRoutineGetsAUniqueSlugAndKeepsItsName() = runTest {
        store.save(OwnEdit(null, "skills/call-mom/SKILL.md", "---\nname: call-mom\ndescription: Calls Mom.\n---\nCall her.\n", null))
        val names = listOf("Call Mom!", "call  mom", "Позови маму")
        rows.legacyRoutines = names.map { routine(it) }

        conversion.convert(ConversionDomain.ROUTINES)

        val paths = listOf("skills/call-mom-2/routine.json", "skills/call-mom-3/routine.json", "skills/routine/routine.json")
        assertEquals(paths, routineItems().map { it.path }.sorted())
        assertEquals(names, paths.map { (RoutineFormat.read(text(it).approved!!.content) as RoutineRead.Used).routine.name })
    }

    // Spec 22.5.6 and 9.2: 1.1.0 recorded the window list between two screens, after a tap that opened an activity, as a
    // screen without an app (the update rehearsal of release 1.2.0). The converted routine keeps no screen there, by
    // Routine.withoutScreensBetween; a screen without an app that a step reached otherwise, and every other field, stay.
    @Test
    fun theWindowListThat110RecordedBetweenTwoScreensIsNoScreenOfTheConvertedRoutine() = runTest {
        fun screen(button: String) = Signature("dev.kestrel.testapp", 7, WindowKind.APPLICATION, listOf(SignaturePart("android.widget.Button", button, Region.TOP, 1)))
        val between = Signature(null, null, null, emptyList())
        val steps = listOf(
            RoutineStep("open_app", after = screen("views")),
            RoutineStep("tap", key = "views", label = "VIEWS", before = screen("views"), after = between),
            RoutineStep("back", before = between, after = screen("send")),
            RoutineStep("wait", before = screen("send"), after = between),
        )
        rows.legacyRoutines = listOf(routine("Upgrade views", steps))

        conversion.convert(ConversionDomain.ROUTINES)

        val converted = (RoutineFormat.read(text("skills/upgrade-views/routine.json").approved!!.content) as RoutineRead.Used).routine
        val expected = listOf(steps[0], steps[1].copy(after = null), steps[2].copy(before = null), steps[3])
        assertEquals(routine("Upgrade views", expected), converted)
    }

    // Spec 22.5.6: nothing is dropped: a routine over 256 KB and one that the reader refuses convert whole.
    @Test
    fun aRoutineOverTheLimitAndOneThatTheReaderRefusesConvertWhole() = runTest {
        val big = routine("big", List(3) { RoutineStep("type_text", text = "x".repeat(100_000)) })
        val refused = routine("refused", emptyList())
        rows.legacyRoutines = listOf(big, refused)

        conversion.convert(ConversionDomain.ROUTINES)

        val bigBytes = text("skills/big/routine.json").approved!!.content
        assertTrue(bigBytes.size > Limits.ROUTINE)
        assertArrayEquals(RoutineFormat.write(big), bigBytes)
        val refusedBytes = text("skills/refused/routine.json").approved!!.content
        assertEquals(RoutineRead.NotUsed(RoutineProblem.STEPS), RoutineFormat.read(refusedBytes))
        assertArrayEquals(RoutineFormat.write(refused), refusedBytes)
    }

    // Spec 22.5.6: a second conversion of the routines is Earlier and changes nothing.
    @Test
    fun aSecondConversionOfTheRoutinesIsEarlierAndChangesNothing() = runTest {
        rows.legacyRoutines = listOf(routine("one"))
        rows.legacySignatures = mapOf("a" to 1)
        conversion.convert(ConversionDomain.ROUTINES)
        val size = rows.size
        val items = store.view().items.map { it.id to it.approved }

        assertEquals(DomainOutcome.Earlier(ConversionDomain.ROUTINES), conversion.convert(ConversionDomain.ROUTINES))

        assertEquals(size, rows.size)
        assertEquals(items, store.view().items.map { it.id to it.approved })
        assertEquals(mapOf("a" to 1), signatures())
    }

    // Spec 22.5.6: the routines key, the signatures key or the markers that cannot be read leave the domain Unreadable,
    // and nothing changes: both keys stay, no item, no count, no marker.
    @Test
    fun anUnreadableRoutinesOrSignaturesKeyOrMarkersChangeNothing() = runTest {
        for (key in listOf(MemoryRows.Key.ROUTINES, MemoryRows.Key.SIGNATURES, MemoryRows.Key.MARKERS)) {
            val rows = MemoryRows()
            rows.legacyRoutines = listOf(routine("one"))
            rows.legacySignatures = mapOf("a" to 1)
            rows.legacyUnreadable = setOf(key)

            val outcome = MemoryConversion(rows, { 1_000L }).convert(ConversionDomain.ROUTINES)

            assertEquals(key.name, DomainOutcome.Unreadable(ConversionDomain.ROUTINES), outcome)
            assertEquals(key.name, 0, rows.size)
            assertEquals(key.name, listOf(routine("one")), rows.legacyRoutines)
            assertEquals(key.name, mapOf("a" to 1), rows.legacySignatures)
            assertEquals(key.name, setOf(key), rows.legacyUnreadable)
            assertTrue(key.name, rows.converted.isEmpty())
        }
    }

    // Spec 22.5.6: a failure inside the transaction after the items' writes changes nothing, is the domain's Failed, and
    // the next conversion moves the routines.
    @Test
    fun aRoutinesConversionCutShortChangesNothingAndTheNextOneConverts() = runTest {
        rows.legacyRoutines = listOf(routine("one"))
        rows.legacySignatures = mapOf("a" to 1)
        rows.interrupt = { step -> if (step == "markConverted") throw IllegalStateException("the process ended") }

        val outcome = conversion.convert(ConversionDomain.ROUTINES)

        assertTrue(outcome is DomainOutcome.Failed && outcome.domain == ConversionDomain.ROUTINES && outcome.cause is IllegalStateException)
        assertEquals(0, rows.size)
        assertEquals(listOf(routine("one")), rows.legacyRoutines)
        assertEquals(mapOf("a" to 1), rows.legacySignatures)
        assertTrue(rows.converted.isEmpty())

        rows.interrupt = null
        assertTrue(conversion.convert(ConversionDomain.ROUTINES) is DomainOutcome.Converted)
        assertEquals(listOf("skills/one/routine.json"), routineItems().map { it.path })
        assertEquals(mapOf("a" to 1), signatures())
    }

    // Plan 8F: from plan 8E's state, the facts and route notes marked and the routine keys still there, a run converts only
    // the routines, and the earlier markers keep their counts.
    @Test
    fun fromPlan8EsStateOnlyTheRoutinesConvert() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        conversion.convert(ConversionDomain.FACTS)
        conversion.convert(ConversionDomain.ROUTE_NOTES)
        val earlier = rows.converted
        rows.legacyRoutines = listOf(routine("one"))
        rows.legacySignatures = mapOf("a" to 2)

        val outcomes = conversion.run().outcomes

        assertEquals(listOf(DomainOutcome.Earlier(ConversionDomain.FACTS), DomainOutcome.Earlier(ConversionDomain.ROUTE_NOTES)), outcomes.take(2))
        assertEquals(DomainOutcome.Converted(ConversionDomain.ROUTINES, mapOf("routines" to 1, "signatures" to 1)), outcomes.last())
        assertEquals(earlier + ConvertedDomain("routines", mapOf("routines" to 1, "signatures" to 1)), rows.converted)
        assertEquals(1, store.memory().single().entries.size)
    }

    // Note 4 of plan 8F: deleting the old memory takes the routine keys too, also ones that cannot be read, and marks the
    // routines as a conversion of nothing; a new context's markers name all three domains.
    @Test
    fun deleteOldTakesTheRoutineKeysAndMarkNewMarksAllThreeDomains() = runTest {
        rows.legacyRoutines = listOf(routine("one"))
        rows.legacySignatures = mapOf("a" to 1)
        rows.legacyUnreadable = setOf(MemoryRows.Key.ROUTINES, MemoryRows.Key.SIGNATURES)

        rows.converting { _, legacy -> MemoryConversion.deleteOld(legacy) }

        assertNull(rows.legacyRoutines)
        assertNull(rows.legacySignatures)
        assertEquals(emptySet<MemoryRows.Key>(), rows.legacyUnreadable)
        assertEquals(ConvertedDomain("routines", mapOf("routines" to 0, "signatures" to 0)), rows.converted.single { it.domain == "routines" })
        assertEquals(DomainOutcome.Earlier(ConversionDomain.ROUTINES), conversion.convert(ConversionDomain.ROUTINES))

        val fresh = MemoryRows().also { it.legacyUnreadable = MemoryRows.Key.entries.toSet() - MemoryRows.Key.MARKERS }
        MemoryConversion(fresh, { 1_000L }).markNew()
        assertEquals(listOf("facts", "route-notes", "routines"), fresh.converted.map { it.domain })
        assertTrue(fresh.converted.all { domain -> domain.counts.values.all { it == 0 } })
        assertEquals(DomainOutcome.Earlier(ConversionDomain.ROUTINES), MemoryConversion(fresh, { 1_000L }).convert(ConversionDomain.ROUTINES))
    }

    // Spec 22.5.6 and 22.3.8: "Delete all customizations" after the routines' conversion, followed by two conversions,
    // brings no routine and no count back.
    @Test
    fun deleteAllAfterTheRoutinesConversionAndTwoRunsBringNothingBack() = runTest {
        rows.legacyRoutines = listOf(routine("one"))
        rows.legacySignatures = mapOf("a" to 1)
        conversion.convert(ConversionDomain.ROUTINES)
        assertEquals(1, routineItems().size)

        store.deleteAll()

        repeat(2) {
            conversion.run()
            assertEquals(DomainOutcome.Earlier(ConversionDomain.ROUTINES), conversion.convert(ConversionDomain.ROUTINES))
        }
        assertEquals(emptyList<Any>(), routineItems())
        assertNull(signatures())
        assertNull(rows.legacyRoutines)
    }

    // Plan 8F: the store's counts give the routine items and the signatures; a marker of a domain that this build does not
    // know is kept through every run and deletion, stays among the converted domains, and converts nothing.
    @Test
    fun theStoresCountsGiveTheRoutinesAndAnUnknownMarkerIsKeptAndConvertsNothing() = runTest {
        rows.converting { _, legacy -> legacy.markConverted(ConvertedDomain("contacts", mapOf("contacts" to 4))) }
        store.skills.saveRoutine(routine("own"))
        store.skills.countSignature("x")
        rows.legacyRoutines = listOf(routine("one"), routine("two"))
        rows.legacySignatures = mapOf("x" to 1, "y" to 1, "z" to 1)

        val outcomes = conversion.run().outcomes
        rows.converting { _, legacy -> MemoryConversion.deleteOld(legacy) }

        assertEquals(ConversionDomain.entries, outcomes.map { it.domain })
        assertEquals(StoreCounts(factsEntries = 0, convertedNotes = 0, waiting = 0, convertedItems = 2, routines = 3, signatures = 3), ConversionState.of(store))
        assertEquals(listOf("contacts", "facts", "route-notes", "routines"), rows.converted.map { it.domain })
        assertEquals(mapOf("contacts" to 4), rows.converted.first().counts)
        assertNull(ConversionDomain.of("contacts"))
    }
}
