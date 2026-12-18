package dev.kestrel.datatools.calendar

import android.content.ContentResolver
import android.content.ContentUris
import android.provider.CalendarContract

/** [CalendarSource] over Android's calendar provider: the instances of the visible calendars and their reminders. */
class AndroidCalendar(private val resolver: ContentResolver) : CalendarSource {
    override fun instances(start: Long, end: Long): List<EventRow> {
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, start)
            ContentUris.appendId(it, end)
        }.build()
        val found = mutableListOf<EventRow>()
        resolver.query(uri, INSTANCE_COLUMNS, VISIBLE, null, null)?.use { rows ->
            while (rows.moveToNext()) {
                found += EventRow(
                    eventId = rows.getLong(0),
                    calendarId = rows.getLong(1),
                    calendar = rows.getString(2),
                    account = rows.getString(3),
                    title = rows.getString(4),
                    begin = rows.getLong(5),
                    end = rows.getLong(6),
                    allDay = rows.getInt(7) != 0,
                    location = rows.getString(8),
                )
            }
        }
        return found
    }

    override fun reminders(eventIds: Set<Long>): List<ReminderRow> {
        if (eventIds.isEmpty()) return emptyList()
        val selection = "${CalendarContract.Reminders.EVENT_ID} IN (${eventIds.joinToString(",") { "?" }})"
        val found = mutableListOf<ReminderRow>()
        resolver.query(CalendarContract.Reminders.CONTENT_URI, REMINDER_COLUMNS, selection, eventIds.map { it.toString() }.toTypedArray(), null)?.use { rows ->
            while (rows.moveToNext()) found += ReminderRow(rows.getLong(0), rows.getInt(1), rows.getInt(2))
        }
        return found
    }

    private companion object {
        const val VISIBLE = "${CalendarContract.Instances.VISIBLE} = 1"

        val INSTANCE_COLUMNS = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            // Instances has every column of Events (its provider's projection map), but its class lacks the sync columns.
            CalendarContract.Events.ACCOUNT_NAME,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_LOCATION,
        )

        val REMINDER_COLUMNS = arrayOf(
            CalendarContract.Reminders.EVENT_ID,
            CalendarContract.Reminders.MINUTES,
            CalendarContract.Reminders.METHOD,
        )
    }
}
