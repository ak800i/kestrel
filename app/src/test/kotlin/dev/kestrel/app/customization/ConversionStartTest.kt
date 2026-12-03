package dev.kestrel.app.customization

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
        rows.legacyUnreadable = setOf("facts")

        assertEquals(listOf("facts"), start.run().unreadable)
        assertEquals(ConversionStart.unreadable("facts"), notes.single { it.kind == ActivityKind.ERROR }.text)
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
                ActivityEvent(ActivityKind.ERROR, ConversionStart.failed("route-notes")),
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
        assertEquals(listOf("Converting the memory", "Converting the memory"), failures)
        assertEquals(listOf(ConversionStart.failed("facts"), ConversionStart.failed("route-notes")), notes.map { it.text })
        assertEquals(listOf(LegacyFact("a", "b")), rows.legacyFacts)

        rows.interrupt = null
        // The next start converts both domains, the second with nothing in it.
        assertEquals(2, start.run().converted.size)
        assertNull(rows.legacyFacts)
    }
}
