package dev.kestrel.eval.task

import dev.kestrel.eval.device.FakeAdb

/**
 * The evaluation's own calendar account and its calendars for the tests, as `:testapp`'s account receiver and `content`
 * answer them on a device: the account (`dev.kestrel.testapp.eval`), which the receiver adds, removes and reports, and the
 * calendars, events and reminders that only the account's sync adapter writes. Deleting a calendar deletes its events and
 * their reminders, as the provider's triggers do, and removing the account deletes its calendars, as the provider does when
 * an account goes. The next insert into each table of [drops] ("calendars", "events" or "reminders") never reaches the
 * provider, as an insert whose command adb lost on its way; with [installed] false the fixture app is missing, and the
 * receiver's broadcast reaches nobody. Registered after [FakeProviders], its rules answer the commands that both would match.
 */
class FakeFixtureCalendars(adb: FakeAdb) {
    data class Calendar(val id: Long, val account: String, val type: String, val name: String, val values: Map<String, String>)

    data class Event(val id: Long, val calendar: Long, val title: String, val start: Long, val end: Long, val values: Map<String, String>)

    data class Reminder(val event: Long, val minutes: Int, val method: Int)

    val calendars = mutableListOf<Calendar>()
    val events = mutableListOf<Event>()
    val reminders = mutableListOf<Reminder>()

    /** The evaluation accounts on the device, by name. */
    val accounts = mutableSetOf<String>()
    var installed = true

    val drops = mutableListOf<String>()
    private var ids = 0L

    init {
        adb.on("^pm list packages dev\\.kestrel\\.testapp$") { if (installed) "package:dev.kestrel.testapp" else "" }
        adb.on("^am broadcast -n dev\\.kestrel\\.testapp/\\.EvalAccountReceiver --es action (\\w+) --es name (\\S+)$") { match ->
            val (action, name) = match.destructured
            if (!installed) return@on "Broadcasting: Intent { cmp=dev.kestrel.testapp/.EvalAccountReceiver }\nBroadcast completed: result=0"
            val outcome = when (action) {
                "add" -> if (accounts.add(name)) "added" else "exists"
                "remove" -> if (accounts.remove(name)) "removed".also { removeAccount(name) } else "absent"
                "state" -> if (name in accounts) "present" else "absent"
                else -> "failed"
            }
            "Broadcasting: Intent { cmp=dev.kestrel.testapp/.EvalAccountReceiver (has extras) }\nBroadcast completed: result=-1, data=\"$outcome\""
        }
        adb.on("^content query --uri content://com\\.android\\.calendar/calendars --projection _id:name --where (.+)$") { match ->
            val where = FakeProviders.unshell(match.groupValues[1])
            val (type, account) = ACCOUNT.matchEntire(where)?.destructured ?: throw IllegalArgumentException("The fake cannot read '$where'.")
            FakeProviders.rows(calendars.filter { it.type == type && it.account == account }.map { mapOf("_id" to "${it.id}", "name" to it.name) })
        }
        adb.on("^content insert --uri '$CALENDARS\\?$SYNC_ADAPTER' (.+)$") { match ->
            if (drop("calendars")) return@on ""
            val values = binds(match.groupValues[3])
            check(values["account_name"] == match.groupValues[1] && values["account_type"] == match.groupValues[2]) { "A sync adapter inserts only its own account's calendars." }
            calendars += Calendar(++ids, values.getValue("account_name"), values.getValue("account_type"), values.getValue("name"), values)
            ""
        }
        adb.on("^content delete --uri '$CALENDARS\\?$SYNC_ADAPTER' --where '_id=(\\d+)'$") { match ->
            val id = match.groupValues[3].toLong()
            if (calendars.removeIf { it.id == id && it.account == match.groupValues[1] && it.type == match.groupValues[2] }) deleteEvents(setOf(id))
            ""
        }
        adb.on("^content insert --uri '$EVENTS\\?$SYNC_ADAPTER' (.+)$") { match ->
            if (drop("events")) return@on ""
            val values = binds(match.groupValues[3])
            val calendar = values.getValue("calendar_id").toLong()
            if (calendars.none { it.id == calendar && it.account == match.groupValues[1] && it.type == match.groupValues[2] }) return@on null
            events += Event(++ids, calendar, values.getValue("title"), values.getValue("dtstart").toLong(), values.getValue("dtend").toLong(), values)
            ""
        }
        adb.on("^content query --uri content://com\\.android\\.calendar/events --projection _id:title --where 'calendar_id=(\\d+) AND deleted=0'$") { match ->
            FakeProviders.rows(events.filter { it.calendar == match.groupValues[1].toLong() }.map { mapOf("_id" to "${it.id}", "title" to it.title) })
        }
        adb.on("^content insert --uri '$REMINDERS\\?$SYNC_ADAPTER' (.+)$") { match ->
            if (drop("reminders")) return@on ""
            val values = binds(match.groupValues[3])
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

    private fun removeAccount(name: String) {
        val gone = calendars.filter { it.account == name && it.type == TYPE }.map { it.id }.toSet()
        calendars.removeIf { it.id in gone }
        deleteEvents(gone)
    }

    private fun deleteEvents(calendarIds: Set<Long>) {
        val gone = events.filter { it.calendar in calendarIds }.map { it.id }.toSet()
        events.removeIf { it.id in gone }
        reminders.removeIf { it.event in gone }
    }

    companion object {
        const val TYPE = "dev.kestrel.testapp.eval"
        private const val CALENDARS = "content://com\\.android\\.calendar/calendars"
        private const val EVENTS = "content://com\\.android\\.calendar/events"
        private const val REMINDERS = "content://com\\.android\\.calendar/reminders"
        private const val SYNC_ADAPTER = "caller_is_syncadapter=true&account_name=([^&]+)&account_type=([^']+)"
        private val ACCOUNT = Regex("account_type='([^']*)' AND account_name='([^']*)'")
        private val BIND = Regex("--bind (\\w+):[a-z]:('(?:[^']|'\\\\'')*'|\\S+)")

        /** A `content insert`'s `--bind name:type:value` arguments by name, each value with its shell quotes undone. */
        fun binds(arguments: String): Map<String, String> = BIND.findAll(arguments).associate { it.groupValues[1] to FakeProviders.unshell(it.groupValues[2]) }
    }
}
