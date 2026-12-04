package dev.kestrel.app.customization

import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.customization.conversion.ConversionCounts
import dev.kestrel.customization.conversion.ConversionDomain
import dev.kestrel.customization.conversion.ConvertedDomain
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyFactKind
import dev.kestrel.customization.conversion.LegacyRouteNote
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The conversion before a context's first use (spec 22.5.6; plan 8E). */
class ConversionStartTest {
    private val rows = MemoryRows()
    private val notes = mutableListOf<ActivityEvent>()
    private val failures = mutableListOf<String>()
    private val start = ConversionStart(rows, { 1_000L }, { notes += it }, { what, _ -> failures += what })

    // The activity log says what moved, by counts only, never a word of the owner's.
    @Test
    fun aConversionIsNotedByItsCounts() = runTest {
        rows.legacyFacts = listOf(LegacyFact("mom", "contact Mama", LegacyFactKind.ALIAS, 1), LegacyFact("gate", "blue", LegacyFactKind.FACT, 2))
        rows.legacyNotes = mapOf("org.telegram.messenger" to listOf(LegacyRouteNote("org.telegram.messenger", "tap \"Chats\"", proposals = 2)))

        start.run()

        assertEquals(ActivityKind.NOTE, notes.single().kind)
        assertEquals("Kestrel moved its memory into its store of customizations: 1 fact, 1 alias, 1 route of 1 app.", notes.single().text)
        for (word in listOf("mom", "Mama", "gate", "blue", "Chats", "telegram")) assertTrue(word, word !in notes.single().text)
    }

    // A second start converts nothing and notes nothing.
    @Test
    fun aSecondStartNotesNothing() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        start.run()
        notes.clear()

        assertEquals(emptyList<Any>(), start.run().converted)
        assertEquals(emptyList<ActivityEvent>(), notes)
    }

    // Review: a domain whose old key cannot be read is noted by its own words, and its key stays for a later start.
    @Test
    fun anUnreadableDomainIsNotedAndItsKeyStays() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.legacyUnreadable = setOf(MemoryRows.Key.FACTS)

        assertEquals(listOf(ConversionDomain.FACTS), start.run().unreadable)
        assertEquals(ConversionStart.unreadable(ConversionDomain.FACTS), notes.single { it.kind == ActivityKind.ERROR }.text)
        assertEquals(listOf(LegacyFact("a", "b")), rows.legacyFacts)
    }

    // Review M1 of Task 10: when the facts move and the route notes fail, the log keeps the facts' counts and names the
    // route notes' failure, which is reported by its class.
    @Test
    fun aDomainThatFailsIsNotedBesideTheCountsOfWhatMoved() = runTest {
        rows.legacyFacts = listOf(LegacyFact("gate", "blue", LegacyFactKind.FACT, 2))
        rows.legacyNotes = mapOf("org.telegram.messenger" to listOf(LegacyRouteNote("org.telegram.messenger", "tap \"Chats\"", proposals = 2)))
        rows.interrupt = { step -> if (step == "deleteRouteNotes") throw IllegalStateException("the disk is full") }

        start.run()

        assertEquals(
            listOf(
                ActivityEvent(ActivityKind.NOTE, "Kestrel moved its memory into its store of customizations: 1 fact."),
                ActivityEvent(ActivityKind.ERROR, ConversionStart.failed(ConversionDomain.ROUTE_NOTES)),
            ),
            notes,
        )
        assertEquals(listOf("Converting the memory"), failures)
        assertNull(rows.legacyFacts)
    }

    // Spec 22.5.6: a failed conversion changes nothing, is reported, and is tried again at the next start; the start goes on.
    @Test
    fun aFailedConversionIsReportedAndTriedAgainAtTheNextStart() = runTest {
        rows.legacyFacts = listOf(LegacyFact("a", "b"))
        rows.interrupt = { throw IllegalStateException("the disk is full") }

        assertEquals(emptyList<Any>(), start.run().converted)
        assertEquals(List(3) { "Converting the memory" }, failures)
        assertEquals(ConversionDomain.entries.map(ConversionStart::failed), notes.map { it.text })
        assertEquals(listOf(LegacyFact("a", "b")), rows.legacyFacts)

        rows.interrupt = null
        // The next start converts every domain, the second and third with nothing in them.
        assertEquals(3, start.run().converted.size)
        assertNull(rows.legacyFacts)
    }

    // Plan 8F (Task 6): the start converts the routines too, beside the facts and the route notes, each domain in its own
    // transaction, and notes them by their count.
    @Test
    fun theStartConvertsTheRoutinesBesideTheOtherDomains() = runTest {
        rows.legacyFacts = listOf(LegacyFact("gate", "blue", LegacyFactKind.FACT, 2))
        rows.legacyRoutines = listOf(Routine("evening", listOf("run the evening"), emptyList(), listOf(RoutineStep("open_settings"))))
        rows.legacySignatures = mapOf("open.settings" to 2)

        val report = start.run()

        assertEquals(ConversionDomain.entries, report.outcomes.map { it.domain })
        assertEquals(mapOf(ConversionCounts.ROUTINES to 1, ConversionCounts.SIGNATURES to 1), report.converted.single { it.domain == ConversionDomain.ROUTINES.wire }.counts)
        assertNull(rows.legacyRoutines)
        assertNull(rows.legacySignatures)
        assertEquals("Kestrel moved its memory into its store of customizations: 1 fact, 1 routine.", notes.single().text)
    }

    // Plan 8F: each domain's failure and unreadable key are noted in the owner's words for that domain, and a conversion
    // that moved routines names them by their count; the signatures' counts are no words of his.
    @Test
    fun eachDomainHasItsOwnSentencesAndMovedRoutinesAreCounted() {
        val saved = mapOf(
            ConversionDomain.FACTS to "the facts and aliases saved before 1.2.0",
            ConversionDomain.ROUTE_NOTES to "the route notes saved before 1.2.0",
            ConversionDomain.ROUTINES to "the routines saved before 1.2.0",
        )
        for ((domain, words) in saved) {
            assertEquals("Kestrel could not move $words into its store of customizations. It keeps them and tries again at its next start.", ConversionStart.failed(domain))
            assertEquals("Kestrel could not read $words. It keeps them and tries again at its next start.", ConversionStart.unreadable(domain))
        }
        val routines = { n: Int -> ConvertedDomain(ConversionDomain.ROUTINES.wire, mapOf(ConversionCounts.ROUTINES to n, ConversionCounts.SIGNATURES to 7)) }

        assertEquals(
            "Kestrel moved its memory into its store of customizations: 1 fact, 3 routines.",
            ConversionStart.sentence(listOf(ConvertedDomain(ConversionDomain.FACTS.wire, mapOf(ConversionCounts.FACTS to 1)), routines(3))),
        )
        assertEquals("Kestrel moved its memory into its store of customizations: 1 routine.", ConversionStart.sentence(listOf(routines(1))))
        assertNull(ConversionStart.sentence(listOf(routines(0))))
    }
}
