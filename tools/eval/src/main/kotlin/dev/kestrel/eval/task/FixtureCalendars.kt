package dev.kestrel.eval.task

import dev.kestrel.eval.device.Dumps
import dev.kestrel.testavds.AvdRole
import java.time.LocalTime

/** An event of a [FixtureCalendar] on `{date}` from [start] to [end], with a reminder [reminder] minutes before it when given; [title] may hold the run's placeholders. */
data class FixtureEvent(val title: String, val start: LocalTime, val end: LocalTime, val reminder: Int? = null)

/** A calendar of the evaluation's own account ([EvalCalendarAccount]), named [name], which may hold the run's placeholders, with its [events]. */
data class FixtureCalendar(val name: String, val events: List<FixtureEvent>)

/**
 * Only the signed-out twin needs a writable destination for calendar-add's editor. It has no event until the agent saves
 * one, and it is the run's calendar ([Calendars.forRun]), into which the task's rehearsal writes its event too.
 */
data object CleanCalendarDestination : Setup {
    private val calendar = FixtureCalendar("Kestrel {marker}", emptyList())
    private val destination = FixtureCalendars(listOf(calendar))

    override fun apply(scope: RunScope): SetupResult {
        if (scope.device.test.avd?.role != AvdRole.CLEAN) return SetupResult.Ready
        val result = destination.apply(scope)
        scope.notes[Calendars.FOR_RUN] = FixtureCalendars.calendarId(scope, calendar).toString()
        return result
    }

    override fun probe(scope: RunScope): Map<String, String> = if (scope.device.test.avd?.role == AvdRole.CLEAN) destination.probe(scope) else emptyMap()
}

/**
 * Opens the event screen of the first marked meeting through Android's public event view, which every calendar app opens
 * as it is, whatever view the app showed last and without changing it, and checks that Kestrel can see the meeting there.
 * The dry run starts on that screen; a live run starts at Home.
 */
data class ShowFixtureEvent(val first: FixtureEvent) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        val view = FixtureCalendarViews.resolve(scope).detail(scope, first)
        if (!view.marked) throw SetupFailed("Calendar did not show the first marked meeting's event screen (front=${view.front}).")
        return SetupResult.Ready
    }
}

/**
 * The evaluation's own calendar account [NAME] (plan 9A), of the account type that `:testapp` registers ([TYPE]), with a
 * calendar sync adapter that syncs nothing. Its calendars show in a calendar app as those of any synced account do, which
 * a calendar of the type `LOCAL` does not in Google Calendar; Google Calendar shows an account of another app's type only
 * after it was turned on once in its settings (docs/testing.md). `:testapp`'s `EvalAccountReceiver` adds the account,
 * removes it and says whether it is there, and only a sender with DUMP, as adb's shell, reaches it. No Google account is
 * touched.
 */
internal object EvalCalendarAccount {
    const val NAME = "kestrel-eval"

    /** `:testapp`'s `EvalAccount.TYPE`. */
    const val TYPE = "dev.kestrel.testapp.eval"

    /** The broadcast that adds (`add`), removes (`remove`) or reports (`state`) the account. */
    fun command(action: String): String = "am broadcast -n ${Fixtures.PACKAGE}/.EvalAccountReceiver --es action $action --es name $NAME"

    /** Fails the setup when the fixture app, which holds the account's type, is not installed. */
    fun requireInstalled(scope: RunScope) {
        if (!installed(scope)) throw SetupFailed("The fixture app ${Fixtures.PACKAGE}, which holds the evaluation's calendar account, is not installed: install it with scripts\\install.ps1 -TestApp.")
    }

    /** Whether the account is on the device; fails the setup when the installed fixture app is too old to say. */
    fun present(scope: RunScope): Boolean = when (state(scope)) {
        "present" -> true
        "absent" -> false
        else -> throw SetupFailed("The fixture app did not say whether the evaluation's calendar account is there: install it again with scripts\\install.ps1 -TestApp.")
    }

    /** `present`, `absent`, or `unknown` when the fixture app does not answer. */
    fun state(scope: RunScope): String = outcome(scope.device.read(command("state"))) ?: "unknown"

    /**
     * Removes the account, which also deletes its calendars, and fails unless it is gone; without the fixture app no account
     * of its type can be there, because Android removes an app's accounts with the app.
     */
    fun remove(scope: RunScope) {
        val outcome = outcome(scope.device.idempotent(command("remove")))
        check(outcome == "removed" || outcome == "absent" || (outcome == null && !installed(scope))) { "the account $NAME is left" }
    }

    /** The result data of `am broadcast` when the receiver ran: `Broadcast completed: result=-1, data="added"`. */
    fun outcome(lines: List<String>): String? = lines.firstNotNullOfOrNull { RESULT.find(it)?.groupValues?.get(1) }

    private fun installed(scope: RunScope): Boolean = Dumps.packageListed(scope.device.read("pm list packages ${Fixtures.PACKAGE}"), Fixtures.PACKAGE)

    private val RESULT = Regex("""Broadcast completed: result=-1, data="(\w+)"""")
}

/**
 * The run's own calendars (plan 9A, Task 1): calendars of the evaluation's account [EvalCalendarAccount], which the setup
 * adds for the run, each with its events on `{date}` and their reminders, all written as the account's sync adapter. The
 * account holds only the evaluation's calendars, never one of the owner's. The restore, pushed before the account is
 * added, deletes every calendar of the account by its `_id`, which deletes their events and reminders with them, removes
 * the account and checks that neither is left; so it finds them also when an answer was lost. The account, each calendar,
 * event and reminder is read back, and an account or a calendar of it that an earlier run left fails this run's setup,
 * after which the restore removes it.
 */
data class FixtureCalendars(val calendars: List<FixtureCalendar>) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        val what = "the evaluation's calendar account ${EvalCalendarAccount.NAME} and its calendars"
        scope.restores.push(what, BY_HAND) {
            for (id in owned(scope).keys) scope.device.idempotent("content delete --uri ${shellQuoted(syncAdapter(CALENDARS))} --where ${shellQuoted("_id=$id")}")
            EvalCalendarAccount.remove(scope)
            check(owned(scope).isEmpty()) { "calendars of the account ${EvalCalendarAccount.NAME} are left" }
        }
        EvalCalendarAccount.requireInstalled(scope)
        if (EvalCalendarAccount.present(scope) || owned(scope).isNotEmpty()) {
            throw SetupFailed("An earlier run left the account ${EvalCalendarAccount.NAME} or a calendar of it; the restore removes them.")
        }
        // A lost answer is read back below.
        scope.restores.change(what, BY_HAND) { scope.device.once(EvalCalendarAccount.command("add")) }
        if (!EvalCalendarAccount.present(scope)) throw SetupFailed("The fixture app did not add the evaluation's calendar account.")
        val zone = ClockApp.zone(scope).id
        for (calendar in calendars) {
            val name = scope.values.fill(calendar.name)
            scope.restores.change(what, BY_HAND) { scope.device.once(calendarInsert(name, zone)) }
            val id = owned(scope).filterValues { it == name }.keys.singleOrNull() ?: throw SetupFailed("The calendar \"$name\" did not reach the calendar provider.")
            scope.notes[calendarKey(name)] = id.toString()
            val events = calendar.events.associateBy { scope.values.fill(it.title) }
            for ((title, event) in events) {
                scope.restores.change(what, BY_HAND) { scope.device.once(eventInsert(scope, id, title, event, zone)) }
            }
            val ids = eventIds(scope, id, events.keys)
            val reminders = events.mapNotNull { (title, event) -> event.reminder?.let { ids.getValue(title) to it } }
            for ((event, minutes) in reminders) {
                scope.restores.change(what, BY_HAND) {
                    scope.device.once("content insert --uri ${shellQuoted(syncAdapter(REMINDERS))} --bind event_id:l:$event --bind minutes:i:$minutes --bind method:i:$ALERT")
                }
            }
            checkReminders(scope, reminders)
            for ((title, event) in ids) noteEvent(scope, title, event)
        }
        return SetupResult.Ready
    }

    override fun probe(scope: RunScope): Map<String, String> = mapOf(
        "account:${EvalCalendarAccount.NAME}" to EvalCalendarAccount.state(scope),
        "calendars:${EvalCalendarAccount.NAME}" to "${owned(scope).size}",
    )

    /** The account's calendars, their names by their `_id`s. */
    private fun owned(scope: RunScope): Map<Long, String> =
        Rows.parse(scope.device.read(QUERY)).mapNotNull { row -> row["_id"]?.toLongOrNull()?.let { it to row["name"].orEmpty() } }.toMap()

    private fun calendarInsert(name: String, zone: String): String =
        "content insert --uri ${shellQuoted(syncAdapter(CALENDARS))} --bind account_name:s:${EvalCalendarAccount.NAME} --bind account_type:s:${EvalCalendarAccount.TYPE} " +
            "--bind name:s:${shellQuoted(name)} --bind calendar_displayName:s:${shellQuoted(name)} --bind calendar_access_level:i:$OWNER_ACCESS " +
            "--bind ownerAccount:s:${EvalCalendarAccount.NAME} --bind visible:i:1 --bind sync_events:i:1 --bind calendar_timezone:s:$zone --bind calendar_color:i:$COLOUR"

    private fun eventInsert(scope: RunScope, calendar: Long, title: String, event: FixtureEvent, zone: String): String =
        "content insert --uri ${shellQuoted(syncAdapter(EVENTS))} --bind calendar_id:l:$calendar --bind title:s:${shellQuoted(title)} " +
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

    companion object {
        private fun eventKey(title: String) = "fixture-event:$title"

        /** Notes the `_id` of the run's event [title], which [eventId] gives the run's later steps. */
        internal fun noteEvent(scope: RunScope, title: String, id: Long) {
            scope.notes[eventKey(title)] = id.toString()
        }

        /** Checks that each of the [reminders] (an event's `_id` and its minutes) is in the provider exactly once. */
        internal fun checkReminders(scope: RunScope, reminders: List<Pair<Long, Int>>) {
            if (reminders.isEmpty()) return
            val where = "event_id IN (${reminders.joinToString(",") { "${it.first}" }})"
            val rows = Rows.parse(scope.device.read("content query --uri $REMINDERS --projection event_id:minutes --where ${shellQuoted(where)}"))
            val found = rows.mapNotNull { row -> row["event_id"]?.toLongOrNull()?.let { it to row["minutes"]?.toIntOrNull() } }
            if (found.sortedBy { it.first } != reminders.sortedBy { it.first }) throw SetupFailed("A reminder of the fixture calendars did not reach the calendar provider once.")
        }

        private fun calendarKey(name: String) = "fixture-calendar:$name"

        /** The `_id` of a fixture calendar that this run's setup read back. */
        internal fun calendarId(scope: RunScope, calendar: FixtureCalendar): Long =
            scope.notes[calendarKey(scope.values.fill(calendar.name))]?.toLongOrNull() ?: throw SetupFailed("The requested fixture calendar was not made.")

        /** The `_id` of a fixture event that this run's setup read back from its own calendar. */
        internal fun eventId(scope: RunScope, event: FixtureEvent): Long =
            scope.notes[eventKey(scope.values.fill(event.title))]?.toLongOrNull() ?: throw SetupFailed("The requested fixture event was not seeded.")

        private const val CALENDARS = "content://com.android.calendar/calendars"
        private const val EVENTS = "content://com.android.calendar/events"
        private const val REMINDERS = "content://com.android.calendar/reminders"
        private const val OWNER_ACCESS = 700
        internal const val ALERT = 1
        private const val COLOUR = -13_730_510

        /** [table] written as the account's sync adapter. */
        private fun syncAdapter(table: String) =
            "$table?caller_is_syncadapter=true&account_name=${EvalCalendarAccount.NAME}&account_type=${EvalCalendarAccount.TYPE}"

        private val QUERY = "content query --uri $CALENDARS --projection _id:name " +
            "--where ${shellQuoted("account_type='${EvalCalendarAccount.TYPE}' AND account_name='${EvalCalendarAccount.NAME}'")}"
        private val BY_HAND = "Run `adb shell ${EvalCalendarAccount.command("remove")}`, which removes the account and its calendars, " +
            "and check that `adb shell content query --uri $CALENDARS --projection _id --where \"account_type='${EvalCalendarAccount.TYPE}'\"` lists none."
    }
}
