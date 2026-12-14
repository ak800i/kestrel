package dev.kestrel.datatools.calendar

/**
 * The calendar provider's rows that `list_events` reads (plan 9A): the instances of the visible calendars between two
 * instants, each with its calendar's name and account, and the reminders of some events. Each method is one query;
 * [AndroidCalendar] reads them from Android, and the JVM tests give their own rows.
 */
interface CalendarSource {
    /** The instances of the visible calendars that the provider holds between [start] and [end], in no fixed order. */
    fun instances(start: Long, end: Long): List<EventRow>

    /** The reminders of the events [eventIds], in no fixed order. */
    fun reminders(eventIds: Set<Long>): List<ReminderRow>
}

/** An instance of an event: its texts ([calendar], [account], [title], [location]) are the owner's. */
data class EventRow(
    val eventId: Long,
    val calendarId: Long,
    val calendar: String?,
    val account: String?,
    val title: String?,
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    val location: String?,
) {
    override fun toString(): String =
        "EventRow(eventId=$eventId, calendarId=$calendarId, calendar=${calendar?.length} chars, account=${account?.length} chars, " +
            "title=${title?.length} chars, begin=$begin, end=$end, allDay=$allDay, location=${location?.length} chars)"
}

/**
 * A reminder of the event [eventId]: [minutes] before its start, or the calendar's default time when negative, by
 * [method], one of `CalendarContract.Reminders`' methods.
 */
data class ReminderRow(val eventId: Long, val minutes: Int, val method: Int)
