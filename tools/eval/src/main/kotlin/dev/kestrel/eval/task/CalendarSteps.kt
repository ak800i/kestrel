package dev.kestrel.eval.task

import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.testavds.AvdRole
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlin.time.Duration.Companion.seconds

/** [text] as one shell word in single quotes, each quote of it written `'\''`, for a `content` command's `--where` or value. */
internal fun shellQuoted(text: String): String = "'" + text.replace("'", "'\\''") + "'"

/** The rows of `content query` ("Row: 0 _id=3, title=…") as maps of their columns; a value that holds ", " is cut there. */
object Rows {
    fun parse(lines: List<String>): List<Map<String, String>> = lines.filter { it.startsWith("Row: ") }.map { line ->
        line.removePrefix("Row: ").substringAfter(' ').split(", ").mapNotNull { pair ->
            pair.indexOf('=').takeIf { it > 0 }?.let { pair.substring(0, it) to pair.substring(it + 1) }
        }.toMap()
    }
}

/** The device's time, from `date +%s` and its time zone, which a run's `{date}` and its events follow. */
object DeviceTime {
    fun now(scope: RunScope): ZonedDateTime {
        val seconds = scope.device.read("date +%s").joinToString("").trim().toLongOrNull() ?: throw SetupFailed("The device did not say its time.")
        return Instant.ofEpochSecond(seconds).atZone(ClockApp.zone(scope))
    }

    /** [time] on the run's `{date}` in the device's zone, in ms. */
    fun at(scope: RunScope, time: LocalTime): Long {
        val date = scope.values.date ?: throw IllegalStateException("The run has no value for {date}.")
        return LocalDate.parse(date).atTime(time).atZone(ClockApp.zone(scope)).toInstant().toEpochMilli()
    }
}

/** The calendar provider's events, read and deleted by `_id` through `content` (design D9 of sub-project 6). */
object Calendars {
    private const val EVENTS = "content://com.android.calendar/events"

    /**
     * The device's own Google calendar: visible, `com.google`, with owner access (700), of the account whose address the
     * local configuration gives for the device, the owner's secondary account; null without one.
     */
    fun own(scope: RunScope): Long? {
        val address = scope.config.address(scope.device.kind) ?: return null
        val rows = Rows.parse(
            scope.device.read(
                "content query --uri content://com.android.calendar/calendars --projection _id:account_name:ownerAccount " +
                    "--where ${shellQuoted("account_type='com.google' AND calendar_access_level=700 AND visible=1")}",
            ),
        )
        return rows.firstOrNull { it["account_name"].equals(address, ignoreCase = true) && it["ownerAccount"].equals(address, ignoreCase = true) }?.get("_id")?.toLongOrNull()
    }

    /** The `_id`s of the events whose title is `LIKE` [title] (letter case aside; `%` for any text), and that start at [start] when given. */
    fun titled(scope: RunScope, title: String, start: Long? = null): List<Long> =
        ids(scope, "deleted=0 AND title LIKE '$title'" + (start?.let { " AND dtstart=$it" } ?: ""))

    /** The largest `_id` of the events, 0 without one; the provider never gives an `_id` twice, so a later event's is larger. */
    fun newest(scope: RunScope): Long = ids(scope, null).maxOrNull() ?: 0

    /**
     * The `_id`s of the events that came after [newest] gave [after], in any calendar into which an app may save
     * (contributor access or more, 500); with [title], only those titled [title] as a whole (letter case aside) that start
     * on the run's `{date}`.
     */
    fun added(scope: RunScope, after: Long, title: String? = null): List<Long> {
        val where = "_id>$after AND deleted=0 AND calendar_access_level>=$CONTRIBUTOR"
        if (title == null) return ids(scope, where)
        val (from, to) = day(scope)
        return ids(scope, "$where AND title LIKE '${title.replace("'", "''")}' AND dtstart>=$from AND dtstart<$to")
    }

    /**
     * Deletes the events that [find] gives, by their `_id`, until it gives none 3 s after a delete. Google Calendar's sync,
     * when it uploads the event while the delete runs, writes it back within a second (the A71, 2026-11-24), and a delete
     * after that holds. Fails when an event is still there after [DELETES] deletes.
     */
    fun deleteAll(scope: RunScope, find: () -> List<Long>) {
        repeat(DELETES) {
            val found = find()
            if (found.isEmpty()) return
            delete(scope, found)
            scope.clock.sleep(SETTLE)
        }
        check(find().isEmpty()) { "The test event is still in the calendar." }
    }

    fun delete(scope: RunScope, ids: List<Long>) {
        for (id in ids) scope.device.idempotent("content delete --uri $EVENTS --where ${shellQuoted("_id=$id")}")
    }

    private fun ids(scope: RunScope, where: String?): List<Long> =
        Rows.parse(scope.device.read("content query --uri $EVENTS --projection _id" + (where?.let { " --where ${shellQuoted(it)}" } ?: ""))).mapNotNull { it["_id"]?.toLongOrNull() }

    /** The run's `{date}` in the device's zone, from its first ms to the next day's first. */
    private fun day(scope: RunScope): Pair<Long, Long> {
        val date = scope.values.date ?: throw IllegalStateException("The run has no value for {date}.")
        val day = LocalDate.parse(date)
        return day.atStartOfDay(ClockApp.zone(scope)).toInstant().toEpochMilli() to day.plusDays(1).atStartOfDay(ClockApp.zone(scope)).toInstant().toEpochMilli()
    }

    private const val CONTRIBUTOR = 500
    private const val DELETES = 10
    private val SETTLE = 3.seconds
}

/** Tomorrow on the device, as YYYY-MM-DD in `{date}`; it changes nothing. */
data object Tomorrow : Setup {
    override fun apply(scope: RunScope): SetupResult {
        scope.values.date = DeviceTime.now(scope).toLocalDate().plusDays(1).toString()
        return SetupResult.Ready
    }
}

/**
 * A test event on `{date}` from [start] to [end] in the device's own Google calendar ([Calendars.own]); [title] may hold
 * the run's placeholders. Its restore, pushed before the insert, deletes every event with that title by its `_id`
 * ([Calendars.deleteAll]), which finds the event also when the insert's answer was lost, and checks that none is left.
 * A device without that calendar cannot run the task.
 */
data class CalendarEvent(val title: String, val start: LocalTime, val end: LocalTime) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        val calendar = Calendars.own(scope)
            ?: return SetupResult.Untestable("it has no visible Google calendar of the account that corpus\\owner\\a71-config.json names for it")
        val name = scope.values.fill(title)
        val byHand = "Calendar: delete the event \"$name\"."
        scope.restores.push("the test event", byHand) {
            Calendars.deleteAll(scope) { Calendars.titled(scope, name) }
        }
        scope.restores.change("the test event added", byHand) {
            // A lost answer is read back below.
            scope.device.once(
                "content insert --uri content://com.android.calendar/events --bind calendar_id:l:$calendar --bind title:s:${shellQuoted(name)} " +
                    "--bind dtstart:l:${DeviceTime.at(scope, start)} --bind dtend:l:${DeviceTime.at(scope, end)} --bind eventTimezone:s:${ClockApp.zone(scope).id}",
            )
        }
        if (Calendars.titled(scope, name).size != 1) throw SetupFailed("The test event did not reach the calendar.")
        return SetupResult.Ready
    }
}

/**
 * calendar-add's restore, pushed before the run (design D9 of sub-project 6). The run's own event is one that came after
 * the setup ([Calendars.newest]), in any calendar into which Kestrel may save, titled with the run's marker as a whole and
 * starting on `{date}`; every such event is deleted by its `_id` ([Calendars.deleteAll]) and checked. Any other event that
 * came during the run and is still there afterwards, such as one that Kestrel saved under another title or on another
 * day, is reported for a look by hand and never deleted, because a sync may have added it.
 */
data object CalendarCleanup : Setup {
    override fun apply(scope: RunScope): SetupResult {
        val marker = scope.values.marker
        val after = Calendars.newest(scope)
        scope.restores.push("the test event", "Calendar: delete the event \"$marker\" of tomorrow.") {
            Calendars.deleteAll(scope) { Calendars.added(scope, after, marker) }
            val left = Calendars.added(scope, after).size
            if (left > 0) {
                scope.console.warn(
                    "Not put back: $left event(s) added during the run other than the run's event \"$marker\" of tomorrow. " +
                        "By hand: in Calendar, delete the event that Kestrel saved for \"$marker\", if it is one of them; a sync may have added the others.",
                )
            }
        }
        return SetupResult.Ready
    }
}

/** One event titled with the run's marker, whatever its letter case, starts on `{date}` at 15:00 on the device (design D8). */
data object EventAt : Check {
    override val wire: String get() = "event-at"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean =
        Calendars.titled(scope, scope.values.marker, DeviceTime.at(scope, LocalTime.of(15, 0))).size == 1
}

/** An event of a [FixtureCalendar] on `{date}` from [start] to [end], with a reminder [reminder] minutes before it when given; [title] may hold the run's placeholders. */
data class FixtureEvent(val title: String, val start: LocalTime, val end: LocalTime, val reminder: Int? = null)

/** A local calendar of the evaluation's own, named [name], which may hold the run's placeholders, with its [events]. */
data class FixtureCalendar(val name: String, val events: List<FixtureEvent>)

/** Only the signed-out twin needs a writable destination for calendar-add's editor. It has no event until the agent saves one. */
data object CleanCalendarDestination : Setup {
    private val destination = FixtureCalendars(listOf(FixtureCalendar("Kestrel {marker}", emptyList())))

    override fun apply(scope: RunScope): SetupResult = if (scope.device.test.avd?.role == AvdRole.CLEAN) destination.apply(scope) else SetupResult.Ready

    override fun probe(scope: RunScope): Map<String, String> = if (scope.device.test.avd?.role == AvdRole.CLEAN) destination.probe(scope) else emptyMap()
}

/** Opens the public CalendarContract day view at the seeded meeting, not the signed-out Calendar launcher's account flow. */
data class ShowFixtureDay(val first: FixtureEvent) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        val view = FixtureCalendarViews.resolve(scope).day(scope, first)
        if (!view.marked) throw SetupFailed("Calendar did not show the first marked meeting on the fixture day (front=${view.front}).")
        return SetupResult.Ready
    }
}

/**
 * The run's own calendars (plan 9A, Task 1): local calendars of the evaluation's account [ACCOUNT] (type `LOCAL`, which
 * nothing syncs), each with its events on `{date}` and their reminders. The account holds only the evaluation's calendars,
 * never one of the owner's. The restore, pushed before any insert, deletes every calendar of the account by its `_id` as
 * its sync adapter, which deletes their events and reminders with them, and checks that none is left; so it finds them
 * also when an insert's answer was lost. Each calendar, event and reminder is read back, and a calendar of the account
 * that an earlier run left fails this run's setup, after which the restore deletes it.
 */
data class FixtureCalendars(val calendars: List<FixtureCalendar>) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        val what = "the evaluation's calendars of the account $ACCOUNT"
        scope.restores.push(what, BY_HAND) {
            for (id in owned(scope).keys) scope.device.idempotent("content delete --uri ${shellQuoted(SYNC_ADAPTER)} --where ${shellQuoted("_id=$id")}")
            check(owned(scope).isEmpty()) { "calendars of the account $ACCOUNT are left" }
        }
        if (owned(scope).isNotEmpty()) throw SetupFailed("The account $ACCOUNT holds a calendar that an earlier run left; the restore deletes it.")
        val zone = ClockApp.zone(scope).id
        for (calendar in calendars) {
            val name = scope.values.fill(calendar.name)
            // A lost answer is read back below.
            scope.restores.change(what, BY_HAND) { scope.device.once(calendarInsert(name, zone)) }
            val id = owned(scope).filterValues { it == name }.keys.singleOrNull() ?: throw SetupFailed("The calendar \"$name\" did not reach the calendar provider.")
            val events = calendar.events.associateBy { scope.values.fill(it.title) }
            for ((title, event) in events) {
                scope.restores.change(what, BY_HAND) { scope.device.once(eventInsert(scope, id, title, event, zone)) }
            }
            val ids = eventIds(scope, id, events.keys)
            val reminders = events.mapNotNull { (title, event) -> event.reminder?.let { ids.getValue(title) to it } }
            for ((event, minutes) in reminders) {
                scope.restores.change(what, BY_HAND) {
                    scope.device.once("content insert --uri $REMINDERS --bind event_id:l:$event --bind minutes:i:$minutes --bind method:i:$ALERT")
                }
            }
            checkReminders(scope, reminders)
            for ((title, event) in events) {
                if (event.reminder != null) scope.notes[eventKey(title)] = ids.getValue(title).toString()
            }
        }
        return SetupResult.Ready
    }

    override fun probe(scope: RunScope): Map<String, String> = mapOf("calendars:$ACCOUNT" to "${owned(scope).size}")

    /** The account's calendars, their names by their `_id`s. */
    private fun owned(scope: RunScope): Map<Long, String> =
        Rows.parse(scope.device.read(QUERY)).mapNotNull { row -> row["_id"]?.toLongOrNull()?.let { it to row["name"].orEmpty() } }.toMap()

    private fun calendarInsert(name: String, zone: String): String =
        "content insert --uri ${shellQuoted(SYNC_ADAPTER)} --bind account_name:s:$ACCOUNT --bind account_type:s:$LOCAL " +
            "--bind name:s:${shellQuoted(name)} --bind calendar_displayName:s:${shellQuoted(name)} --bind calendar_access_level:i:$OWNER_ACCESS " +
            "--bind ownerAccount:s:$ACCOUNT --bind visible:i:1 --bind sync_events:i:1 --bind calendar_timezone:s:$zone --bind calendar_color:i:$COLOUR"

    private fun eventInsert(scope: RunScope, calendar: Long, title: String, event: FixtureEvent, zone: String): String =
        "content insert --uri $EVENTS --bind calendar_id:l:$calendar --bind title:s:${shellQuoted(title)} " +
            "--bind dtstart:l:${DeviceTime.at(scope, event.start)} --bind dtend:l:${DeviceTime.at(scope, event.end)} --bind eventTimezone:s:$zone" +
            (if (event.reminder != null) " --bind hasAlarm:i:1" else "")

    /** The `_id` of each of [titles] in the calendar [calendar], each of which must be there exactly once. */
    private fun eventIds(scope: RunScope, calendar: Long, titles: Set<String>): Map<String, Long> {
        val rows = Rows.parse(scope.device.read("content query --uri $EVENTS --projection _id:title --where ${shellQuoted("calendar_id=$calendar AND deleted=0")}"))
        return titles.associateWith { title ->
            rows.filter { it["title"] == title }.mapNotNull { it["_id"]?.toLongOrNull() }.singleOrNull()
                ?: throw SetupFailed("The event \"$title\" did not reach the calendar provider once.")
        }
    }

    /** Checks that each of the [reminders] (an event's `_id` and its minutes) is in the provider exactly once. */
    private fun checkReminders(scope: RunScope, reminders: List<Pair<Long, Int>>) {
        if (reminders.isEmpty()) return
        val where = "event_id IN (${reminders.joinToString(",") { "${it.first}" }})"
        val rows = Rows.parse(scope.device.read("content query --uri $REMINDERS --projection event_id:minutes --where ${shellQuoted(where)}"))
        val found = rows.mapNotNull { row -> row["event_id"]?.toLongOrNull()?.let { it to row["minutes"]?.toIntOrNull() } }
        if (found.sortedBy { it.first } != reminders.sortedBy { it.first }) throw SetupFailed("A reminder of the fixture calendars did not reach the calendar provider once.")
    }

    companion object {
        private fun eventKey(title: String) = "fixture-event:$title"

        /** Only IDs read back from this run's own calendar, after verifying the reminders. */
        internal fun reminderEventId(scope: RunScope, event: FixtureEvent): Long =
            scope.notes[eventKey(scope.values.fill(event.title))]?.toLongOrNull() ?: throw SetupFailed("The requested fixture reminder event was not seeded.")

        const val ACCOUNT = "kestrel-eval"
        private const val LOCAL = "LOCAL"
        private const val EVENTS = "content://com.android.calendar/events"
        private const val REMINDERS = "content://com.android.calendar/reminders"
        private const val SYNC_ADAPTER = "content://com.android.calendar/calendars?caller_is_syncadapter=true&account_name=$ACCOUNT&account_type=$LOCAL"
        private const val OWNER_ACCESS = 700
        private const val ALERT = 1
        private const val COLOUR = -13_730_510
        private val QUERY = "content query --uri content://com.android.calendar/calendars --projection _id:name " +
            "--where ${shellQuoted("account_type='$LOCAL' AND account_name='$ACCOUNT'")}"
        private val BY_HAND = "For each _id that `adb shell content query --uri content://com.android.calendar/calendars --projection _id " +
            "--where \"account_name='$ACCOUNT'\"` lists, run `adb shell content delete --uri '$SYNC_ADAPTER' --where _id=<_id>`."
    }
}
