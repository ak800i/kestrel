package dev.kestrel.eval.task

import dev.kestrel.eval.device.FakeAdb

/**
 * The calendar provider's local calendars for the tests, as `content` answers them on a device: calendars that only their
 * sync adapter inserts and deletes, their events and the events' reminders. Deleting a calendar deletes its events and
 * their reminders, as the provider's triggers do. The next insert into each table of [drops] ("calendars", "events" or
 * "reminders") never reaches the provider, as an insert whose command adb lost on its way. Registered after [FakeProviders], its rules answer the commands that both would match.
 */
class FakeLocalCalendars(adb: FakeAdb) {
    data class Calendar(val id: Long, val account: String, val type: String, val name: String, val values: Map<String, String>)

    data class Event(val id: Long, val calendar: Long, val title: String, val start: Long, val end: Long, val values: Map<String, String>)

    data class Reminder(val event: Long, val minutes: Int, val method: Int)

    val calendars = mutableListOf<Calendar>()
    val events = mutableListOf<Event>()
    val reminders = mutableListOf<Reminder>()

    val drops = mutableListOf<String>()
    private var ids = 0L

    init {
        adb.on("^content query --uri content://com\\.android\\.calendar/calendars --projection _id:name --where (.+)$") { match ->
            val where = FakeProviders.unshell(match.groupValues[1])
            val (type, account) = ACCOUNT.matchEntire(where)?.destructured ?: throw IllegalArgumentException("The fake cannot read '$where'.")
            FakeProviders.rows(calendars.filter { it.type == type && it.account == account }.map { mapOf("_id" to "${it.id}", "name" to it.name) })
        }
        adb.on("^content insert --uri '$SYNC_CALENDARS\\?caller_is_syncadapter=true&account_name=([^&]+)&account_type=([^']+)' (.+)$") { match ->
            if (drop("calendars")) return@on ""
            val values = binds(match.groupValues[3])
            check(values["account_name"] == match.groupValues[1] && values["account_type"] == match.groupValues[2]) { "A sync adapter inserts only its own account's calendars." }
            calendars += Calendar(++ids, values.getValue("account_name"), values.getValue("account_type"), values.getValue("name"), values)
            ""
        }
        adb.on("^content delete --uri '$SYNC_CALENDARS\\?caller_is_syncadapter=true&account_name=([^&]+)&account_type=([^']+)' --where '_id=(\\d+)'$") { match ->
            val id = match.groupValues[3].toLong()
            calendars.removeAll { it.id == id && it.account == match.groupValues[1] && it.type == match.groupValues[2] }
            val gone = events.filter { it.calendar == id }.map { it.id }.toSet()
            events.removeAll { it.id in gone }
            reminders.removeAll { it.event in gone }
            ""
        }
        adb.on("^content insert --uri content://com\\.android\\.calendar/events (.+)$") { match ->
            if (drop("events")) return@on ""
            val values = binds(match.groupValues[1])
            val calendar = values.getValue("calendar_id").toLong()
            if (calendars.none { it.id == calendar }) return@on null
            events += Event(++ids, calendar, values.getValue("title"), values.getValue("dtstart").toLong(), values.getValue("dtend").toLong(), values)
            ""
        }
        adb.on("^content query --uri content://com\\.android\\.calendar/events --projection _id:title --where 'calendar_id=(\\d+) AND deleted=0'$") { match ->
            FakeProviders.rows(events.filter { it.calendar == match.groupValues[1].toLong() }.map { mapOf("_id" to "${it.id}", "title" to it.title) })
        }
        adb.on("^content insert --uri content://com\\.android\\.calendar/reminders (.+)$") { match ->
            if (drop("reminders")) return@on ""
            val values = binds(match.groupValues[1])
            reminders += Reminder(values.getValue("event_id").toLong(), values.getValue("minutes").toInt(), values.getValue("method").toInt())
            ""
        }
        adb.on("^content query --uri content://com\\.android\\.calendar/reminders --projection event_id:minutes --where 'event_id IN \\(([\\d,]+)\\)'$") { match ->
            val asked = match.groupValues[1].split(',').map { it.toLong() }.toSet()
            FakeProviders.rows(reminders.filter { it.event in asked }.map { mapOf("event_id" to "${it.event}", "minutes" to "${it.minutes}") })
        }
    }

    /** The events of the calendar named [name], by their titles. */
    fun titles(name: String): List<String> = calendars.filter { it.name == name }.flatMap { calendar -> events.filter { it.calendar == calendar.id }.map { it.title } }

    private fun drop(table: String): Boolean = drops.remove(table)

    companion object {
        private const val SYNC_CALENDARS = "content://com\\.android\\.calendar/calendars"
        private val ACCOUNT = Regex("account_type='([^']*)' AND account_name='([^']*)'")
        private val BIND = Regex("--bind (\\w+):[a-z]:('(?:[^']|'\\\\'')*'|\\S+)")

        /** A `content insert`'s `--bind name:type:value` arguments by name, each value with its shell quotes undone. */
        fun binds(arguments: String): Map<String, String> = BIND.findAll(arguments).associate { it.groupValues[1] to FakeProviders.unshell(it.groupValues[2]) }
    }
}
