package dev.kestrel.datatools.calendar

import android.Manifest
import android.provider.CalendarContract
import dev.kestrel.agent.port.CalendarFilter
import dev.kestrel.agent.port.CalendarInfo
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** `list_events` over the calendar provider's rows (plan 9A, Task 8): pages, the calendars' line and the reminders. */
class CalendarToolTest {
    private val zone = ZoneId.of("Europe/Belgrade")
    private val day = LocalDate.of(2026, 11, 20)

    private fun millis(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    /** The provider's rows, unordered, and how often each query ran. */
    private class Source(private val rows: List<EventRow>, private val alarms: List<ReminderRow> = emptyList()) : CalendarSource {
        var instanceQueries = 0
        val reminderQueries = mutableListOf<Set<Long>>()

        override fun instances(start: Long, end: Long): List<EventRow> = rows.also { instanceQueries++ }

        override fun reminders(eventIds: Set<Long>): List<ReminderRow> {
            reminderQueries += eventIds
            return alarms.filter { it.eventId in eventIds }
        }
    }

    private fun row(id: Long, calendarId: Long, begin: Long, end: Long = begin + 900_000, allDay: Boolean = false, title: String = "Event %02d".format(id)): EventRow {
        val (name, account) = CALENDARS.getValue(calendarId)
        return EventRow(id, calendarId, name, account, title, begin, end, allDay, null)
    }

    /** 51 events of the day, 25 minutes apart and unordered, event i in Work when odd (26) and in Home when even (25). */
    private val day51 = (1L..51L).map { row(it, if (it % 2 == 1L) WORK else HOME, millis("2026-11-20T00:00") + it * 1_500_000) }.shuffled(java.util.Random(7))

    private val bothCalendars = DataLine(
        "2 calendars with events",
        listOf(
            DataField("calendar (25 events)", "Home"),
            DataField("account", "home@example.com"),
            DataField("calendar (26 events)", "Work"),
            DataField("account", "work@example.com"),
        ),
    )

    private fun titles(result: DataResult) = (result as DataResult.Ok).lines.mapNotNull { line -> line.fields.firstOrNull { it.name == "title" }?.value }

    @Test
    fun eventsAreListedTwentyAPageInTimeOrderAfterTheCalendarsLineWithANoteOfTheNextPage() = runTest {
        val source = Source(day51)
        val tool = CalendarTool(source) { true }

        val first = tool.list(day, day, zone, null, 1) as DataResult.Ok
        assertEquals(bothCalendars, first.lines.first())
        assertEquals((1..20).map { "Event %02d".format(it) }, titles(first))
        // The next page's note is the list's footer, which counts no item: the calendars' line and 20 events.
        assertEquals("Events 1–20 of 51; page 2 gives the next 20.", first.footer)
        assertEquals(21, first.lines.size)

        val second = tool.list(day, day, zone, null, 2) as DataResult.Ok
        assertEquals(bothCalendars, second.lines.first())
        assertEquals((21..40).map { "Event %02d".format(it) }, titles(second))
        assertEquals("Events 21–40 of 51; page 3 gives the rest.", second.footer)

        val last = tool.list(day, day, zone, null, 3) as DataResult.Ok
        assertEquals(bothCalendars, last.lines.first())
        assertEquals((41..51).map { "Event %02d".format(it) }, titles(last))
        assertEquals(12, last.lines.size)
        assertNull(last.footer)

        assertEquals(DataResult.Failed("Page 4 is past the end: 51 events on 3 pages."), tool.list(day, day, zone, null, 4))
        assertEquals(4, source.instanceQueries)
    }

    @Test
    fun aCalendarFilterPicksFromTheCalendarsOfTheSameReadAndNarrowsTheEventsWhileTheFirstLineStillNamesEveryCalendar() = runTest {
        // An event of the next day is in no count, and a calendar with only such events is not named.
        val source = Source(day51 + row(99, TRIPS, millis("2026-11-21T09:00")))
        val tool = CalendarTool(source) { true }
        val offered = mutableListOf<List<CalendarInfo>>()
        val work = CalendarFilter { calendars -> setOf(WORK).also { offered += calendars } }

        val first = tool.list(day, day, zone, work, 1) as DataResult.Ok
        assertEquals(listOf(listOf(CalendarInfo(HOME, "Home", "home@example.com", 25), CalendarInfo(WORK, "Work", "work@example.com", 26))), offered)
        assertEquals(1, source.instanceQueries)
        assertEquals(bothCalendars, first.lines.first())
        assertEquals((1..39 step 2).map { "Event %02d".format(it) }, titles(first))
        assertEquals("Events 1–20 of 26; page 2 gives the rest.", first.footer)
        assertEquals((41..51 step 2).map { "Event %02d".format(it) }, titles(tool.list(day, day, zone, work, 2)))

        // A filter that picks none fails with the calendars' line of that read, which names the choices.
        assertEquals(DataResult.Failed(CalendarFilter.NO_CALENDAR, listOf(bothCalendars)), tool.list(day, day, zone, { null }, 1))
        assertEquals(DataResult.Ok(emptyList()), tool.list(day.plusDays(2), day.plusDays(2), zone, null, 1))
        val refused = CalendarTool(Source(day51)) { false }
        assertEquals(DataResult.NeedsPermission(listOf(Manifest.permission.READ_CALENDAR)), refused.list(day, day, zone, work, 1))
        assertEquals(2, offered.size)
    }

    @Test
    fun eachEventShowsItsRemindersInOrderFromOneQueryOfThePage() = runTest {
        val rows = listOf(
            row(1, WORK, millis("2026-11-20T09:00"), millis("2026-11-20T10:00")),
            row(2, WORK, millis("2026-11-20T11:00"), millis("2026-11-20T12:00")),
            row(3, HOME, millis("2026-11-20T13:00"), millis("2026-11-20T14:00")),
        )
        val alarms = listOf(
            ReminderRow(1, 30, CalendarContract.Reminders.METHOD_EMAIL),
            ReminderRow(1, 10, CalendarContract.Reminders.METHOD_ALERT),
            ReminderRow(3, -1, CalendarContract.Reminders.METHOD_SMS),
        )
        val source = Source(rows.reversed(), alarms)

        val result = CalendarTool(source) { true }.list(day, day, zone, null, 1) as DataResult.Ok

        assertEquals(
            listOf(
                "event · 2026-11-20 09:00 to 10:00 · reminders: 10 min before, alert; 30 min before, e-mail",
                "event · 2026-11-20 11:00 to 12:00 · no reminder",
                "event · 2026-11-20 13:00 to 14:00 · reminder: default time, another method",
            ),
            result.lines.drop(1).map { it.fixed },
        )
        assertEquals(listOf(setOf(1L, 2L, 3L)), source.reminderQueries)

        // A page without events reads no reminders.
        CalendarTool(source) { true }.list(day.plusDays(2), day.plusDays(2), zone, null, 1)
        assertEquals(1, source.reminderQueries.size)
    }

    @Test
    fun allDayEventsAndTheOverlapRuleDecideWhichEventsAPageAndTheCountsHold() = runTest {
        val utcMidnight = { date: String -> LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
        val rows = listOf(
            row(1, WORK, utcMidnight("2026-11-19"), utcMidnight("2026-11-20"), allDay = true, title = "Yesterday"),
            row(2, WORK, utcMidnight("2026-11-20"), utcMidnight("2026-11-21"), allDay = true, title = "Today"),
            row(3, HOME, millis("2026-11-19T22:00"), millis("2026-11-20T00:00"), title = "Ends as the day starts"),
            row(4, HOME, millis("2026-11-19T23:00"), millis("2026-11-20T01:00"), title = "Overlaps"),
            row(5, HOME, millis("2026-11-21T00:00"), millis("2026-11-21T01:00"), title = "Starts as the day ends"),
        )
        val tool = CalendarTool(Source(rows)) { true }

        val result = tool.list(day, day, zone, null, 1) as DataResult.Ok

        assertEquals(listOf("Overlaps", "Today"), titles(result))
        assertTrue(result.lines[2].fixed, result.lines[2].fixed.startsWith("event · 2026-11-20 · all day"))
        assertEquals(listOf("calendar (1 event)", "account", "calendar (1 event)", "account"), result.lines[0].fields.map { it.name })
    }

    private companion object {
        const val WORK = 1L
        const val HOME = 2L
        const val TRIPS = 3L
        val CALENDARS = mapOf(WORK to ("Work" to "work@example.com"), HOME to ("Home" to "home@example.com"), TRIPS to ("Trips" to "trips@example.com"))
    }
}
