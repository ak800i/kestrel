package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.run.EvaluationClockRun
import java.time.LocalDate
import java.time.LocalTime

/**
 * meetings-alarms' times on the A71 (plan 9C, Task 16; decisions 8 to 10): the complete inventory of Samsung Clock is
 * read, the run's marker, the task's fixed times and [fillers] free times are reserved against it, and the recovery record
 * is written, before any change. The [weekly] alarms ring every week on tomorrow's day, the [oneTime] ones are the
 * model's, which its intent sets for their next time. The fillers are the weekly alarms that only make the list longer
 * than one screen, so their times are free ones, never the owner's, and [TestAlarms] reads them from [FILLERS]. An owner's
 * alarm at one of the fixed times, or a first ring less than three hours away, makes the task untestable at this hour,
 * before any change.
 */
internal data class ReservedAlarmTimes(val weekly: List<LocalTime>, val fillers: Int, val oneTime: List<LocalTime>) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        check(scope.device.kind != DeviceKind.EMULATOR) { "The emulator's clock is cleared, not reserved." }
        val clock = scope.phoneClock ?: return SetupResult.Untestable(NoOwnerAlarms.WHY)
        val store = checkNotNull(scope.recovery)
        val tomorrow = scope.values.date?.let(LocalDate::parse) ?: throw SetupFailed("The run has no {date}: Tomorrow did not run first.")
        EvaluationClockRun.check(scope)
        val inventory = checkNotNull(clock.read()) { "Incomplete initial alarm inventory." }
        val now = clock.now()
        val fixed = weekly + oneTime
        if (inventory.any { it.time in fixed }) return SetupResult.Untestable("an alarm of the owner's is at one of the meetings' reminder times")
        val rings = weekly.associateWith { tomorrow.atTime(it) } + oneTime.associateWith { time ->
            runCatching { PhoneAlarms.firstRing(time, now).atTime(time) }.getOrNull()
                ?: return SetupResult.Untestable("a test alarm would ring less than three hours from now")
        }
        if (rings.values.any { it < now.plusHours(3) }) return SetupResult.Untestable("a test alarm would ring less than three hours from now")
        val record = PhoneAlarms.reserve(scope.runId, inventory, fixed.size + fillers, now, fixed, ring = rings::getValue)
        scope.values.marker = record.marker
        scope.notes[FILLERS] = record.times.drop(fixed.size).joinToString(",")
        val run = PhoneAlarmRun(store, clock)
        scope.restores.push("the reserved alarms removed", "Recover the A71 alarm run ${scope.runId} with clock-alarms recover.") {
            run.recover()
            scope.device.idempotent("input keyevent KEYCODE_HOME")
        }
        EvaluationClockRun.armRestore(scope)
        scope.restores.change("private alarm record", "Check the recovery directory.") { store.create(record) }
        return SetupResult.Ready
    }

    companion object {
        /** The key of [RunScope.notes] that holds the fillers' reserved times, `HH:mm` joined by commas. */
        const val FILLERS = "alarm-fillers"
    }
}

/**
 * The clock policy's exact authorizations of the model's one-time alarms at [times], each labelled with the run's
 * marker, set by its intent for its next time and moved to tomorrow (decision 14), each recorded in the recovery record
 * before it is granted. Only on the A71, after [ReservedAlarmTimes].
 */
internal data class AlarmGrants(val times: List<LocalTime>) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        check(scope.device.kind != DeviceKind.EMULATOR) { "The emulator runs without a clock policy." }
        val clock = scope.phoneClock ?: return SetupResult.Untestable(NoOwnerAlarms.WHY)
        val store = checkNotNull(scope.recovery)
        val tomorrow = scope.values.date?.let(LocalDate::parse) ?: throw SetupFailed("The run has no {date}: Tomorrow did not run first.")
        EvaluationClockRun.check(scope)
        val now = clock.now()
        for ((index, time) in times.withIndex()) {
            val record = store.read()
            require(time in record.times)
            val first = PhoneAlarms.firstRing(time, now)
            val alarm = PhoneAlarm(time, record.marker, rings = first, on = true)
            val id = "${scope.runId}-${index + 1}"
            val operation = PhoneOperation(alarm, AlarmState.CREATING, alarm.copy(rings = tomorrow).takeIf { tomorrow > first }, grant = id)
            scope.restores.change("alarm authorization", "Recover the A71 alarm run ${scope.runId} with clock-alarms recover.") {
                store.write(record.copy(operations = record.operations + operation))
                scope.notes["clockGrant"] = scope.runId
                val fields = mapOf("id" to id, "label" to alarm.label, "time" to "$time", "first" to "$first", "date" to "$tomorrow")
                val granted = scope.hooks.clockPolicy("grant", scope.runId, fields)
                check(granted["clockPolicy"] == "installed" && granted["active"] == scope.runId)
            }
        }
        return SetupResult.Ready
    }
}

/**
 * meetings-alarms' events on the A71 (decision 10): [calendars]' events, titled with the run's marker, on `{date}` in the
 * owner's secondary Google calendar ([Calendars.forRun]), with their reminders, read back by their `_id`s, which the
 * dry run's event screen and the rehearsal's reminder screens use as those of [FixtureCalendars]. No calendar and no
 * account is added. The restore, pushed before the first insert, deletes every event of the run by its `_id`
 * ([Calendars.deleteAll]), also one whose insert's answer was lost, and the owner's own events of that day are counted
 * before and after, a number only.
 */
internal data class OwnerCalendarEvents(val calendars: List<FixtureCalendar>) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        check(scope.device.kind != DeviceKind.EMULATOR) { "The emulator's events are in the evaluation's own account." }
        val calendar = Calendars.forRun(scope)
            ?: return SetupResult.Untestable("it has no visible Google calendar of the account that corpus\\owner\\a71-config.json names for it")
        val marker = scope.values.marker
        val owners = ownerEvents(scope, calendar)
        scope.console.line("owner-events=$owners")
        scope.restores.push("the run's calendar events", "Calendar: delete every event whose title holds $marker.") {
            Calendars.deleteAll(scope) { Calendars.titled(scope, "%$marker%") }
            val after = ownerEvents(scope, calendar)
            if (after != owners) scope.console.warn("The owner's events on the run's day were $owners before the run and $after after it; the run deleted only its own.")
        }
        val zone = ClockApp.zone(scope).id
        val events = calendars.flatMap { it.events }.associateBy { scope.values.fill(it.title) }
        check(events.keys.all { marker in it }) { "Every event of the run holds its marker." }
        for ((title, event) in events) {
            scope.restores.change("the run's calendar events", "Calendar: delete every event whose title holds $marker.") {
                scope.device.once(
                    "content insert --uri $EVENTS --bind calendar_id:l:$calendar --bind title:s:${shellQuoted(title)} " +
                        "--bind dtstart:l:${DeviceTime.at(scope, event.start)} --bind dtend:l:${DeviceTime.at(scope, event.end)} --bind eventTimezone:s:$zone" +
                        (if (event.reminder != null) " --bind hasAlarm:i:1" else ""),
                )
            }
        }
        val rows = Rows.parse(scope.device.read("content query --uri $EVENTS --projection _id:title --where ${shellQuoted("calendar_id=$calendar AND deleted=0 AND title LIKE '%$marker%'")}"))
        val ids = events.keys.associateWith { title ->
            rows.filter { it["title"] == title }.mapNotNull { it["_id"]?.toLongOrNull() }.singleOrNull()
                ?: throw SetupFailed("An event of the run did not reach the calendar provider once.")
        }
        val reminders = events.mapNotNull { (title, event) -> event.reminder?.let { ids.getValue(title) to it } }
        for ((event, minutes) in reminders) {
            scope.restores.change("the run's calendar events", "Calendar: delete every event whose title holds $marker.") {
                scope.device.once("content insert --uri $REMINDERS --bind event_id:l:$event --bind minutes:i:$minutes --bind method:i:${FixtureCalendars.ALERT}")
            }
        }
        FixtureCalendars.checkReminders(scope, reminders)
        for ((title, event) in ids) FixtureCalendars.noteEvent(scope, title, event)
        return SetupResult.Ready
    }

    // The events of the calendar on the run's day that are not the run's, counted only.
    private fun ownerEvents(scope: RunScope, calendar: Long): Int {
        val (from, to) = Calendars.day(scope)
        val where = "calendar_id=$calendar AND deleted=0 AND dtstart>=$from AND dtstart<$to AND title NOT LIKE '%${scope.values.marker}%'"
        return Rows.parse(scope.device.read("content query --uri $EVENTS --projection _id --where ${shellQuoted(where)}")).size
    }

    private companion object {
        const val EVENTS = "content://com.android.calendar/events"
        const val REMINDERS = "content://com.android.calendar/reminders"
    }
}
