package dev.kestrel.datatools.calendar

import android.Manifest
import android.content.Intent
import android.provider.CalendarContract
import dev.kestrel.agent.port.CalendarInfo
import dev.kestrel.agent.port.Calendars
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataPort
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.IntentExtra
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.datatools.DataLines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * `list_events` and `create_event` (design D12 of sub-project 5, plan 9A): the events of the owner's visible calendars
 * that cover two local days, in time order and [DataPort.EVENTS_PAGE] a page, each with its calendar's account and its
 * reminders, after a first line that names every calendar with events in those days; and the calendar app's own insert
 * screen for a new event, where the agent taps Save. [source] reads the provider, one query of the instances and one of
 * the reminders of a page's events; [granted] tells whether Kestrel holds a permission.
 */
class CalendarTool(private val source: CalendarSource, private val granted: (String) -> Boolean) {
    /** The calendars with events that cover the days, in the order of their line ([CalendarInfo.line]). */
    suspend fun calendars(from: LocalDate, to: LocalDate, zone: ZoneId): Calendars {
        if (!granted(Manifest.permission.READ_CALENDAR)) return Calendars.Unread(NEEDS_READ)
        return Calendars.Found(calendarsOf(withContext(Dispatchers.IO) { covered(from, to, zone) }))
    }

    /**
     * Page [page] (from 1) of the events that cover the days, narrowed to [calendarIds] when given; the first line names
     * every calendar with events in those days, also when [calendarIds] narrows the events, and a last line tells which
     * page comes next while more follow. A page past the end fails with the count.
     */
    suspend fun list(from: LocalDate, to: LocalDate, zone: ZoneId, calendarIds: Set<Long>?, page: Int): DataResult {
        if (!granted(Manifest.permission.READ_CALENDAR)) return NEEDS_READ
        return withContext(Dispatchers.IO) {
            val covered = covered(from, to, zone)
            val events = covered.filter { calendarIds == null || it.calendarId in calendarIds }
            val pages = maxOf(1, (events.size + PAGE - 1) / PAGE)
            if (page > pages) return@withContext DataResult.Failed("Page $page is past the end: ${count(events.size)} on ${count(pages, "page")}.")
            val first = (page - 1) * PAGE
            val shown = events.subList(first, minOf(events.size, first + PAGE))
            val reminders = if (shown.isEmpty()) emptyMap() else source.reminders(shown.map { it.eventId }.toSet()).groupBy { it.eventId }
            val lines = listOfNotNull(CalendarInfo.line(calendarsOf(covered))) +
                shown.map { DataLines.event(it, reminders[it.eventId].orEmpty(), zone) } +
                listOfNotNull(next(first, shown.size, events.size, page, pages))
            DataResult.Ok(lines)
        }
    }

    /** The provider's instances that cover the days ([covers]), in time order. */
    private fun covered(from: LocalDate, to: LocalDate, zone: ZoneId): List<EventRow> {
        val (start, end) = bounds(from, to, zone)
        // The provider's range includes its ends and holds all-day events at UTC midnights, so covers() keeps only the
        // events that cover the days.
        return source.instances(start, end).filter { covers(it.begin, it.end, it.allDay, from, to, zone) }.sortedWith(TIME_ORDER)
    }

    companion object {
        private const val PAGE = DataPort.EVENTS_PAGE

        private val NEEDS_READ = DataResult.NeedsPermission(listOf(Manifest.permission.READ_CALENDAR))

        private val TIME_ORDER = compareBy<EventRow>({ it.begin }, { it.end }, { it.eventId })

        /** Each calendar of [events] with its count, by name, then account, then id. */
        private fun calendarsOf(events: List<EventRow>): List<CalendarInfo> =
            events.groupBy { it.calendarId }.map { (id, rows) -> CalendarInfo(id, rows.first().calendar.orEmpty(), rows.first().account.orEmpty(), rows.size) }
                .sortedWith(compareBy({ it.name }, { it.account }, { it.id }))

        /** "Events 1–20 of 51; page 2 gives the next 20.", or "… gives the rest." before the last page; null on the last. */
        private fun next(first: Int, shown: Int, total: Int, page: Int, pages: Int): DataLine? {
            if (page >= pages) return null
            val then = if (page + 1 == pages) "the rest" else "the next $PAGE"
            return DataLine("Events ${first + 1}–${first + shown} of $total; page ${page + 1} gives $then.", emptyList())
        }

        private fun count(n: Int, word: String = "event"): String = if (n == 1) "1 $word" else "$n ${word}s"

        /**
         * Whether an event covers the local days [from] to [to]: an all-day event by its UTC days, a timed one when it
         * overlaps them, so that an event that ends as the first day starts is not listed.
         */
        fun covers(begin: Long, end: Long, allDay: Boolean, from: LocalDate, to: LocalDate, zone: ZoneId): Boolean {
            if (allDay) {
                val days = DataLines.allDayDates(begin, end)
                return days.start <= to && days.endInclusive >= from
            }
            val (start, finish) = bounds(from, to, zone)
            return begin < finish && maxOf(end, begin + 1) > start
        }

        private fun bounds(from: LocalDate, to: LocalDate, zone: ZoneId): Pair<Long, Long> =
            from.atStartOfDay(zone).toInstant().toEpochMilli() to to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

        /** The calendar app's insert screen with the event; without an end, the event lasts an hour. */
        fun insertIntent(title: String, start: LocalDateTime, end: LocalDateTime?, location: String?, zone: ZoneId): IntentSpec {
            val begin = start.atZone(zone).toInstant().toEpochMilli()
            val finish = end?.atZone(zone)?.toInstant()?.toEpochMilli() ?: (begin + 3_600_000)
            val extras = mapOf(
                CalendarContract.EXTRA_EVENT_BEGIN_TIME to IntentExtra.LongNumber(begin),
                CalendarContract.EXTRA_EVENT_END_TIME to IntentExtra.LongNumber(finish),
                CalendarContract.Events.TITLE to IntentExtra.Text(title),
            ) + listOfNotNull(location?.let { CalendarContract.Events.EVENT_LOCATION to IntentExtra.Text(it) })
            return IntentSpec(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI.toString(), extras = extras)
        }
    }
}
