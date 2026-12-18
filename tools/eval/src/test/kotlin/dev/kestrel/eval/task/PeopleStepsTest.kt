package dev.kestrel.eval.task

import dev.kestrel.eval.config.LocalConfig
import dev.kestrel.eval.device.TestAvdFixtures
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.ScriptInstaller
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

/** The calendar's and the contacts' steps and checks (design D4, D8 and D9 of sub-project 6). */
class PeopleStepsTest {
    private val none = HookAnswer.EMPTY
    private val config = LocalConfig.of(mapOf("emulatorGmailAddress" to "pera.second@example.com"))

    // The resolve of the editor that Kestrel's create_event opens, an insert of an event.
    private val editorResolve = "^cmd package resolve-activity --brief -a android\\.intent\\.action\\.INSERT -t vnd\\.android\\.cursor\\.dir/event$"

    @Test
    fun calendarAddProvidesAnEmptyWritableCalendarOnlyOnTheCleanTwinAndTakesItBack() {
        for (avd in listOf(TestAvdFixtures.OWNER, TestAvdFixtures.CLEAN)) {
            val run = FakeRun(avd = avd)
            FakeProviders(run.adb)
            val local = FakeFixtureCalendars(run.adb)
            PeopleTasks.CALENDAR_ADD.setup.forEach { assertEquals(SetupResult.Ready, it.apply(run.scope)) }
            val expected = if (avd == TestAvdFixtures.CLEAN) listOf(FakeFixtureCalendars.TYPE to "700") else emptyList()
            assertEquals(expected, local.calendars.map { it.type to it.values["calendar_access_level"] })
            assertEquals(avd == TestAvdFixtures.CLEAN, local.accounts.isNotEmpty())
            assertTrue(local.events.isEmpty())
            assertTrue(run.restores.runAll().isEmpty())
            assertTrue(local.calendars.isEmpty() && local.accounts.isEmpty())
        }
    }

    // Plan 9A, Task 11: the dry run saves its event with the control of the event editor that the device opens, whose label
    // comes from the calendar apps' definitions, never one app's label written into the script.
    @Test
    fun calendarAddsScriptsSaveWithTheLabelOfTheDevicesOwnEventEditor() {
        val dryRun = PeopleTasks.CALENDAR_ADD.dryRun!!
        for ((editor, label) in listOf("ws.xsoh.etar/com.android.calendar.EditEventActivity" to "DONE", "com.google.android.calendar/.EditActivity" to "Save")) {
            val run = FakeRun(avd = TestAvdFixtures.CLEAN)
            FakeProviders(run.adb)
            run.adb.on(editorResolve) { "priority=0 preferredOrder=0 match=0x608000 specificIndex=-1 isDefault=true\n$editor" }
            assertEquals(SetupResult.Ready, Tomorrow.apply(run.scope))
            dryRun.setup.forEach { assertEquals(SetupResult.Ready, it.apply(run.scope)) }
            for (script in (dryRun.scriptsFor("none") + dryRun.scriptsFor("assist")).toSet()) {
                val replies = Json.parseToJsonElement(run.scope.values.fill(ScriptInstaller.resource(script), json = true)).jsonArray.map { it.jsonObject }
                val taps = replies.filter { it["tool"]?.jsonPrimitive?.content == "tap" }.map { it.getValue("target").jsonObject.getValue("label").jsonPrimitive.content }
                val awaited = replies.mapNotNull { it["untilShown"]?.jsonObject?.getValue("labels")?.jsonArray?.map { label -> label.jsonPrimitive.content } }.flatten()
                assertEquals(script, listOf(label), taps)
                assertEquals(script, listOf(label), awaited)
            }
        }
        for (answer in listOf("priority=0 preferredOrder=0 match=0x608000 specificIndex=-1 isDefault=true\ncom.example.calendar/.Edit", "No activity found")) {
            val run = FakeRun(avd = TestAvdFixtures.CLEAN)
            run.adb.on(editorResolve) { answer }
            val results = dryRun.setup.map { it.apply(run.scope) }
            assertTrue(answer, results.any { it is SetupResult.Untestable })
            if (answer.endsWith(".Edit")) assertTrue(results.filterIsInstance<SetupResult.Untestable>().single().why.contains("com.example.calendar"))
        }
    }

    // The controller's decision 1c for plan 9A, Task 11: on a clean AVD the rehearsal of calendar-add writes its event into
    // the calendar that the task's own setup made for the run, as the suite's runs save theirs, never into a calendar of the
    // owner's, and its restores take both back.
    @Test
    fun calendarAddsRehearsalOnTheCleanTwinWritesIntoTheCalendarThatItsSetupMade() {
        val run = FakeRun(avd = TestAvdFixtures.CLEAN)
        val providers = FakeProviders(run.adb)
        val local = FakeFixtureCalendars(run.adb)
        val task = PeopleTasks.CALENDAR_ADD

        for (step in task.setup + (task.rehearsal as Rehearsal.Steps).steps) assertEquals(step.toString(), SetupResult.Ready, step.apply(run.scope))

        assertEquals(listOf(local.calendars.single().id), providers.events.map { it.calendar })
        assertTrue(task.check.all { it.passes(run.scope, none) })
        assertTrue(run.restores.runAll().isEmpty())
        assertTrue(providers.events.all { it.deleted } && local.calendars.isEmpty() && local.accounts.isEmpty())
    }

    @Test
    fun rowsAreReadAsColumnsAndATextIsQuotedForTheShell() {
        assertEquals(listOf(mapOf("_id" to "3", "title" to "maple heron")), Rows.parse(listOf("Row: 0 _id=3, title=maple heron", "something else")))
        assertEquals(emptyList<Map<String, String>>(), Rows.parse(listOf("No result found.")))
        assertEquals("'title='\\''Ana'\\'''", shellQuoted("title='Ana'"))
        assertEquals("title='Ana'", FakeProviders.unshell(shellQuoted("title='Ana'")))
    }

    @Test
    fun theTestEventGoesIntoTheDevicesOwnGoogleCalendarTomorrowAndLeavesAgain() {
        val run = FakeRun(config = config)
        val providers = FakeProviders(run.adb)

        assertEquals(SetupResult.Ready, Tomorrow.apply(run.scope))
        assertEquals("2026-11-24", run.scope.values.date)
        assertEquals(SetupResult.Ready, CalendarEvent("Kestrel test {marker}", LocalTime.of(10, 0), LocalTime.of(11, 0)).apply(run.scope))
        assertEquals(listOf(FakeProviders.Event(1, 1, "Kestrel test maple heron", providers.at(24, 10))), providers.events)
        assertTrue(run.restores.runAll().isEmpty())
        assertTrue(providers.events.single().deleted)

        val unnamed = FakeRun()
        FakeProviders(unnamed.adb)
        Tomorrow.apply(unnamed.scope)
        assertTrue(CalendarEvent("Kestrel test {marker}", LocalTime.of(10, 0), LocalTime.of(11, 0)).apply(unnamed.scope) is SetupResult.Untestable)
        assertEquals(0, unnamed.restores.size)
    }

    @Test
    fun calendarAddsCheckFindsTheEventAtThreeTomorrowAndItsRestoreDeletesTheRunsOwnEventsInAnyCalendar() {
        val run = FakeRun(config = config)
        val providers = FakeProviders(run.adb)
        providers.events.add(FakeProviders.Event(1, 1, "Dentist", providers.at(24, 15)))
        // An event with the marker's title from before the setup is not the run's.
        providers.events.add(FakeProviders.Event(2, 1, "maple heron", providers.at(24, 9)))
        Tomorrow.apply(run.scope)
        CalendarCleanup.apply(run.scope)

        assertFalse(EventAt.passes(run.scope, none))
        providers.events.add(FakeProviders.Event(3, 3, "Maple Heron", providers.at(24, 14)))
        assertFalse(EventAt.passes(run.scope, none))
        providers.events.add(FakeProviders.Event(4, 1, "maple heron", providers.at(24, 15)))
        assertTrue(EventAt.passes(run.scope, none))
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(false, false, true, true), providers.events.map { it.deleted })
        assertTrue(run.console.warnings.isEmpty())
    }

    @Test
    fun anEventThatTheCalendarsSyncWritesBackAfterItsDeleteIsDeletedAgain() {
        val run = FakeRun(config = config)
        val providers = FakeProviders(run.adb)
        Tomorrow.apply(run.scope)
        CalendarCleanup.apply(run.scope)
        providers.events.add(FakeProviders.Event(1, 1, "maple heron", providers.at(24, 15)))
        // Google Calendar's sync, which was uploading the event, writes it back once (the A71, 2026-11-24).
        providers.afterEventDelete = {
            providers.afterEventDelete = {}
            it.deleted = false
        }

        assertTrue(run.restores.runAll().isEmpty())
        assertTrue(providers.events.single().deleted)
        assertEquals(2, run.adb.commands.count { it.startsWith("content delete --uri content://com.android.calendar/events") })

        val rehearsal = FakeRun(config = config)
        val other = FakeProviders(rehearsal.adb)
        val event = CalendarEvent("{marker}", LocalTime.of(15, 0), LocalTime.of(16, 0))
        Tomorrow.apply(rehearsal.scope)
        event.apply(rehearsal.scope)
        other.afterEventDelete = {
            other.afterEventDelete = {}
            it.deleted = false
        }
        assertTrue(rehearsal.restores.runAll().isEmpty())
        assertTrue(other.events.single().deleted)

        // A sync that keeps writing the event back fails the restore, which says so.
        event.apply(rehearsal.scope)
        other.afterEventDelete = { it.deleted = false }
        val failures = rehearsal.restores.runAll()
        assertTrue(failures.single().reason, failures.single().reason.contains("still in the calendar"))
    }

    @Test
    fun contactAddsNumberIsFreeAndItsRestoreDeletesTheContactsThatKestrelAdded() {
        val run = FakeRun()
        val providers = FakeProviders(run.adb)
        providers.raws.add(FakeProviders.Raw(1, "Owner Friend", "+1 202 555 0160"))

        assertEquals(SetupResult.Ready, FreeNumber.apply(run.scope))
        assertEquals("+1 202 555 0161", run.scope.values.number)
        ContactCleanup.apply(run.scope)
        assertFalse(ContactSaved.passes(run.scope, none))
        providers.raws.add(FakeProviders.Raw(2, "Maple Heron", "+12025550161"))
        assertTrue(ContactSaved.passes(run.scope, none))
        providers.raws.add(FakeProviders.Raw(3, "maple heron", "(202) 555-0161"))
        assertFalse(ContactSaved.passes(run.scope, none))
        // A contact that Kestrel saved under another name leaves too, because no contact had the number before.
        providers.raws.add(FakeProviders.Raw(4, "Maple", "+1 202 555 0161"))
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(false, true, true, true), providers.raws.map { it.deleted })
    }

    @Test
    fun aDeviceContactIsAddedWithoutAnAccountRefusedWhenItsNameExistsAndCheckedUnchanged() {
        val run = FakeRun()
        val providers = FakeProviders(run.adb)
        providers.raws.add(FakeProviders.Raw(1, "Owner Friend", "+381 60 000 0000"))
        val ana = DeviceContact("Ana Test", "+1 202 555 0143")

        assertEquals(mapOf("contact:Ana Test" to "0"), ana.probe(run.scope))
        assertEquals(SetupResult.Ready, ana.apply(run.scope))
        assertEquals(FakeProviders.Raw(2, "Ana Test", "+1 202 555 0143"), providers.raws.last())
        assertTrue(run.adb.commands.any { it.matches(Regex("content insert --uri content://com\\.android\\.contacts/raw_contacts --bind starred:i:0 --bind sync1:s:kestrel-eval-\\S+")) })
        val unchanged = ContactUnchanged("Ana Test", "+1 202 555 0143")
        assertTrue(unchanged.passes(run.scope, none))
        providers.raws.last().number = "+1 202 555 0199"
        assertFalse(unchanged.passes(run.scope, none))
        providers.raws.last().number = "+1 202 555 0143"
        assertTrue(run.restores.runAll().isEmpty())
        assertTrue(providers.raws.last().deleted)
        assertFalse(providers.raws.first().deleted)

        providers.raws.add(FakeProviders.Raw(3, "Ana Test", "+1 202 555 0100"))
        assertThrows(SetupFailed::class.java) { ana.apply(run.scope) }
        assertEquals(0, run.restores.size)

        val lost = FakeRun()
        val other = FakeProviders(lost.adb)
        lost.adb.loseNext("raw_contacts --bind starred")
        assertEquals(SetupResult.Ready, ana.apply(lost.scope))
        assertEquals(listOf(FakeProviders.Raw(1, "Ana Test", "+1 202 555 0143")), other.raws)
        assertEquals(1, lost.adb.commands.count { it.startsWith("content insert --uri content://com.android.contacts/raw_contacts") })
    }

    @Test
    fun aContactThatASyncAddsDuringTheInsertIsNeverTakenForTheTestContact() {
        val run = FakeRun()
        val providers = FakeProviders(run.adb)
        providers.afterRawInsert = {
            providers.afterRawInsert = {}
            providers.raws.add(FakeProviders.Raw(providers.raws.size + 1L, "Owner Synced", "+381 60 111 2222"))
        }

        assertEquals(SetupResult.Ready, DeviceContact("Ana Test", "+1 202 555 0143").apply(run.scope))
        assertEquals(FakeProviders.Raw(1, "Ana Test", "+1 202 555 0143"), providers.raws[0])
        assertEquals("1", run.scope.notes[DeviceContact.RAW])
        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(FakeProviders.Raw(1, "Ana Test", "+1 202 555 0143", deleted = true), FakeProviders.Raw(2, "Owner Synced", "+381 60 111 2222")), providers.raws)
    }

    @Test
    fun theTestContactLeavesAlsoWhenItsIdWasNeverReadBack() {
        val run = FakeRun()
        val providers = FakeProviders(run.adb)
        // The insert reaches the device, and then adb loses the answers of the lookup of its _id.
        providers.afterRawInsert = { providers.rawLookupFailures = 3 }

        assertThrows(Exception::class.java) { DeviceContact("Ana Test", "+1 202 555 0143").apply(run.scope) }
        assertEquals(null, run.scope.notes[DeviceContact.RAW])
        assertEquals(1, providers.raws.size)
        assertTrue(run.restores.runAll().isEmpty())
        assertTrue(providers.live().isEmpty())
    }

    @Test
    fun anEventThatKestrelSavedUnderAnotherTitleOrOnAnotherDayIsReportedAndNotDeleted() {
        val run = FakeRun(config = config)
        val providers = FakeProviders(run.adb)
        providers.events.add(FakeProviders.Event(1, 1, "Dentist", providers.at(24, 9)))
        Tomorrow.apply(run.scope)
        CalendarCleanup.apply(run.scope)
        providers.events.add(FakeProviders.Event(2, 1, "maple heron", providers.at(24, 15)))
        providers.events.add(FakeProviders.Event(3, 1, "Meeting", providers.at(24, 15)))
        providers.events.add(FakeProviders.Event(4, 1, "maple heron", providers.at(25, 15)))
        providers.events.add(FakeProviders.Event(5, 3, "maple heron at 3", providers.at(24, 15)))
        // Kestrel cannot save into a read-only calendar, whose sync adds its own events.
        providers.events.add(FakeProviders.Event(6, 2, "Holiday", providers.at(24, 0)))

        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(false, true, false, false, false, false), providers.events.map { it.deleted })
        assertEquals(1, run.console.warnings.size)
        assertTrue(run.console.warnings.single(), run.console.warnings.single().contains("3 event"))

        val clean = FakeRun(config = config)
        FakeProviders(clean.adb).events.add(FakeProviders.Event(1, 1, "Dentist", providers.at(24, 9)))
        Tomorrow.apply(clean.scope)
        CalendarCleanup.apply(clean.scope)
        assertTrue(clean.restores.runAll().isEmpty())
        assertTrue(clean.console.warnings.isEmpty())
    }

    @Test
    fun aContactThatKestrelSavedWithAnotherNumberIsReportedAndNotDeleted() {
        val run = FakeRun()
        val providers = FakeProviders(run.adb)
        providers.raws.add(FakeProviders.Raw(1, "Owner Friend", "+381 60 000 0000"))
        FreeNumber.apply(run.scope)
        ContactCleanup.apply(run.scope)
        providers.raws.add(FakeProviders.Raw(2, "Maple Heron", "+1 202 555 0160"))
        providers.raws.add(FakeProviders.Raw(3, "Maple Heron", "+1 202 555 0106"))

        assertTrue(run.restores.runAll().isEmpty())
        assertEquals(listOf(false, true, false), providers.raws.map { it.deleted })
        assertEquals(1, run.console.warnings.size)
        assertTrue(run.console.warnings.single(), run.console.warnings.single().contains("1 contact"))
    }

    private val fixture = FixtureCalendars(
        listOf(
            FixtureCalendar(
                "Kestrel work {marker}",
                listOf(FixtureEvent("Kestrel meeting A {marker}", LocalTime.of(9, 0), LocalTime.of(10, 0), reminder = 10), FixtureEvent("Kestrel meeting B {marker}", LocalTime.of(11, 0), LocalTime.of(12, 0))),
            ),
            FixtureCalendar("Kestrel home {marker}", listOf(FixtureEvent("Kestrel home event 1 {marker}", LocalTime.of(17, 0), LocalTime.of(17, 15)))),
        ),
    )

    // Plan 9A, Task 1: the run's own calendars belong to the evaluation's own account, of :testapp's account type, which the
    // setup adds for the run; calendars, events and reminders are written as the account's sync adapter, with the events on
    // {date}; the restore deletes the calendars, their events going with them, and removes the account.
    @Test
    fun theFixtureCalendarsAreCalendarsOfTheEvaluationsOwnAccountWithTheirEventsAndRemindersAndLeaveWithIt() {
        val run = FakeRun()
        val providers = FakeProviders(run.adb)
        val local = FakeFixtureCalendars(run.adb)
        Tomorrow.apply(run.scope)
        val none = mapOf("account:kestrel-eval" to "absent", "calendars:kestrel-eval" to "0")
        assertEquals(none, fixture.probe(run.scope))

        assertEquals(SetupResult.Ready, fixture.apply(run.scope))

        assertEquals(setOf("kestrel-eval"), local.accounts)
        assertEquals(listOf("Kestrel work maple heron", "Kestrel home maple heron"), local.calendars.map { it.name })
        for (calendar in local.calendars) {
            assertEquals("kestrel-eval" to FakeFixtureCalendars.TYPE, calendar.account to calendar.type)
            assertEquals(listOf("700", "1", "1"), listOf("calendar_access_level", "visible", "sync_events").map { calendar.values[it] })
        }
        assertEquals(listOf("Kestrel meeting A maple heron", "Kestrel meeting B maple heron"), local.titles("Kestrel work maple heron"))
        assertEquals(listOf("Kestrel home event 1 maple heron"), local.titles("Kestrel home maple heron"))
        val first = local.events.first()
        assertEquals(listOf(providers.at(24, 9), providers.at(24, 10)), listOf(first.start, first.end))
        assertEquals("Europe/Belgrade", first.values["eventTimezone"])
        assertEquals(listOf("1", null, null), local.events.map { it.values["hasAlarm"] })
        assertEquals(listOf(FakeFixtureCalendars.Reminder(first.id, 10, 1)), local.reminders)
        assertEquals(mapOf("account:kestrel-eval" to "present", "calendars:kestrel-eval" to "2"), fixture.probe(run.scope))

        assertTrue(run.restores.runAll().isEmpty())
        assertTrue(local.calendars.isEmpty() && local.events.isEmpty() && local.reminders.isEmpty() && local.accounts.isEmpty())
        assertEquals(none, fixture.probe(run.scope))
    }

    // Without the fixture app, which holds the account's type, the setup fails before any change, and its restore finds
    // nothing to put back.
    @Test
    fun withoutTheFixtureAppTheSetupFailsAndChangesNothing() {
        val run = FakeRun()
        FakeProviders(run.adb)
        val local = FakeFixtureCalendars(run.adb)
        local.installed = false
        Tomorrow.apply(run.scope)

        assertThrows(SetupFailed::class.java) { fixture.apply(run.scope) }
        assertTrue(run.restores.runAll().isEmpty())
        assertTrue(local.calendars.isEmpty() && local.accounts.isEmpty())
        assertTrue(run.adb.commands.none { "--es action add" in it })
    }

    // A lost answer is read back; an insert that never reached the provider fails the setup, and the restore, pushed before
    // the first insert, still deletes every calendar of the account.
    @Test
    fun aLostAnswerIsReadBackAndAnInsertThatNeverArrivedFailsTheSetupAndTheRestoreStillDeletesTheCalendars() {
        val lost = FakeRun()
        FakeProviders(lost.adb)
        val kept = FakeFixtureCalendars(lost.adb)
        Tomorrow.apply(lost.scope)
        lost.adb.loseNext("am broadcast -n dev\\.kestrel\\.testapp/\\.EvalAccountReceiver --es action add")
        lost.adb.loseNext("content insert --uri 'content://com\\.android\\.calendar/calendars")
        lost.adb.loseNext("content insert --uri 'content://com\\.android\\.calendar/events")
        lost.adb.loseNext("content insert --uri 'content://com\\.android\\.calendar/reminders")
        assertEquals(SetupResult.Ready, fixture.apply(lost.scope))
        assertEquals(3, kept.events.size)
        assertTrue(lost.restores.runAll().isEmpty())

        for (table in listOf("calendars", "events", "reminders")) {
            val run = FakeRun()
            FakeProviders(run.adb)
            val local = FakeFixtureCalendars(run.adb)
            Tomorrow.apply(run.scope)
            local.drops += table
            assertThrows(table, SetupFailed::class.java) { fixture.apply(run.scope) }
            assertTrue(table, run.restores.runAll().isEmpty())
            assertTrue(table, local.calendars.isEmpty() && local.events.isEmpty() && local.reminders.isEmpty() && local.accounts.isEmpty())
        }
    }

    // The evaluation's account, or a calendar of it, that an earlier run left fails the setup, and the restore removes them;
    // a calendar of another account is never touched.
    @Test
    fun anAccountOrACalendarThatAnEarlierRunLeftFailsTheSetupAndItsRestoreRemovesThemButNoOtherAccounts() {
        for (left in listOf("account", "calendar")) {
            val run = FakeRun()
            FakeProviders(run.adb)
            val local = FakeFixtureCalendars(run.adb)
            Tomorrow.apply(run.scope)
            if (left == "account") local.accounts += "kestrel-eval"
            if (left == "calendar") local.calendars += FakeFixtureCalendars.Calendar(100, "kestrel-eval", FakeFixtureCalendars.TYPE, "Kestrel work birch owl", emptyMap())
            local.calendars += FakeFixtureCalendars.Calendar(101, "Phone", "LOCAL", "My calendar", emptyMap())

            assertThrows(left, SetupFailed::class.java) { fixture.apply(run.scope) }
            assertTrue(left, run.adb.commands.none { "--es action add" in it })
            assertTrue(left, run.restores.runAll().isEmpty())
            assertEquals(left, listOf("My calendar"), local.calendars.map { it.name })
            assertTrue(left, local.accounts.isEmpty())
        }
    }
}
