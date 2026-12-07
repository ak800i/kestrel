package dev.kestrel.app.debug

import dev.kestrel.app.orchestrator.OfferNote
import dev.kestrel.privacy.logs.ActivityEvent
import dev.kestrel.privacy.logs.ActivityKind
import dev.kestrel.privacy.logs.LogEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** The "Ask Kestrel?" offer's counts by week from the activity log's notes, by counts only (spec 22.7.4; plan 8I, Task 6). */
class OfferHooksTest {
    private val zone = ZoneId.of("Europe/Belgrade")

    private fun at(local: String): Instant = LocalDateTime.parse(local).atZone(zone).toInstant()

    private fun counts(shown: Int = 0, accepted: Int = 0, dismissed: Int = 0, ended: Int = 0, timedOut: Int = 0) = mapOf(
        OfferNote.SHOWN to shown,
        OfferNote.ACCEPTED to accepted,
        OfferNote.DISMISSED to dismissed,
        OfferNote.ENDED to ended,
        OfferNote.TIMED_OUT to timedOut,
    )

    // 2026-12-06 is a Sunday; at 23:30 and 00:30 in Belgrade (UTC+1) both notes fall on that Sunday in UTC, so only the zone
    // splits them. 2027-01-01 is a Friday of the week-based year 2026, whose last week is its 53rd.
    @Test
    fun notesAreGroupedByTheIsoWeekOfTheGivenZone() {
        val notes = listOf(
            at("2026-12-07T00:30") to OfferNote.SHOWN,
            at("2026-12-06T23:30") to OfferNote.SHOWN,
            at("2027-01-01T12:00") to OfferNote.SHOWN,
        )

        val weeks = OfferWeeks.count(notes, zone)

        assertEquals(listOf("2026-W49", "2026-W50", "2026-W53"), weeks.map { it.week })
        assertEquals(listOf(counts(shown = 1), counts(shown = 1), counts(shown = 1)), weeks.map { it.counts })
    }

    @Test
    fun eachNoteHasItsOwnColumnAnotherNoteIsLeftOutAndNoNoteIsNone() {
        val day = "2026-12-08T10:00"
        val notes = listOf(
            OfferNote.SHOWN,
            OfferNote.SHOWN,
            OfferNote.ACCEPTED,
            OfferNote.DISMISSED,
            OfferNote.DISMISSED,
            OfferNote.DISMISSED,
            OfferNote.ENDED,
            OfferNote.TIMED_OUT,
        )
        val entries = notes.map { entry(day, ActivityKind.NOTE, it.text) } +
            entry(day, ActivityKind.NOTE, "Ask Kestrel offer: shown twice") +
            entry(day, ActivityKind.ACTION, OfferNote.ACCEPTED.text)

        val weeks = OfferWeeks.count(OfferWeeks.notes(entries), zone)

        assertEquals(listOf(WeekCounts("2026-W50", counts(shown = 2, accepted = 1, dismissed = 3, ended = 1, timedOut = 1))), weeks)
        assertEquals("weeks=2026-W50:2/1/3/1/1 total=2/1/3/1/1", OfferWeeks.answer(weeks))
        assertEquals("weeks=none total=0/0/0/0/0", OfferWeeks.answer(OfferWeeks.count(emptyList(), zone)))
    }

    // The log's paged read starts at since (LogStoreTest shows that its query does), here two entries a page, so that the
    // counts are folded over the pages.
    @Test
    fun theHooksAnswerWithSinceCountsOnlyTheNotesFromThatInstantOnByWeekWordsAndCounts() = runBlocking {
        val since = at("2026-12-07T10:00")
        val entries = listOf(
            entry("2026-12-07T09:59", ActivityKind.NOTE, OfferNote.SHOWN.text),
            entry("2026-12-07T10:00", ActivityKind.NOTE, OfferNote.SHOWN.text),
            entry("2026-12-07T10:01", ActivityKind.NOTE, OfferNote.TIMED_OUT.text),
            entry("2026-12-14T08:00", ActivityKind.NOTE, OfferNote.SHOWN.text),
            entry("2026-12-14T08:00", ActivityKind.NOTE, OfferNote.ACCEPTED.text),
            entry("2026-12-14T08:01", ActivityKind.NOTE, "Kestrel heard the owner's words"),
        )
        val reads = mutableListOf<Long>()
        val hooks = OfferHooks(
            { fromMillis, page ->
                reads += fromMillis
                entries.filter { it.timestampMillis >= fromMillis }.chunked(2).forEach { page(it) }
            },
            { zone },
        )

        val answer = hooks.answer(since.toString())
        val all = hooks.answer(since = null)

        assertEquals(listOf(since.toEpochMilli(), Long.MIN_VALUE), reads)
        assertEquals("weeks=2026-W50:1/0/0/0/1,2026-W51:1/1/0/0/0 total=2/1/0/0/1", answer)
        assertEquals("weeks=2026-W50:2/0/0/0/1,2026-W51:1/1/0/0/0 total=3/1/0/0/1", all)
        val counts = "\\d+/\\d+/\\d+/\\d+/\\d+"
        val form = Regex("weeks=(none|\\d{4}-W\\d{2}:$counts(,\\d{4}-W\\d{2}:$counts)*) total=$counts")
        assertTrue(form.matches(answer))
        assertTrue(form.matches(all))
        assertThrows(TestHooks.HookError::class.java) { runBlocking { hooks.answer("yesterday") } }
        assertEquals(2, reads.size)
    }

    private fun entry(local: String, kind: ActivityKind, text: String) = LogEntry(0, at(local).toEpochMilli(), ActivityEvent(kind, text))
}
