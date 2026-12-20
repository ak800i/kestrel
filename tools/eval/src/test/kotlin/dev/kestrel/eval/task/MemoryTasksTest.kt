package dev.kestrel.eval.task

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.Reason
import dev.kestrel.eval.run.ScriptInstaller
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

/** meetings-alarms (plan 9A, Task 1): the S23+'s failed task as a multi-turn task, against a scripted test AVD. */
class MemoryTasksTest {
    private val task = MemoryTasks.MEETINGS_ALARMS

    // The alarms at the meetings' reminder times: the meeting's start less its reminder.
    private val reminded = MemoryTasks.WORK.events.map { it.start.minusMinutes(it.reminder!!.toLong()) }

    private fun setAlarms(): List<LocalTime> = task.setup.filterIsInstance<TestAlarms>().single().times

    private fun bench(live: Boolean = false, handler: String = "com.google.android.calendar"): Triple<TaskBench, ClockPhone, FakeFixtureCalendars> {
        val bench = TaskBench(live = live)
        FakeProviders(bench.adb)
        val phone = ClockPhone(bench.run).withScreenBinding()
        val calendars = FakeFixtureCalendars(bench.adb)
        var front = "com.google.android.apps.nexuslauncher"
        bench.adb.on("^dumpsys activity activities$") { "topResumedActivity=ActivityRecord{abc u0 $front/.Main t1}" }
        bench.adb.on("^cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.APP_CALENDAR$") { "$handler/.Main" }
        var shown: FakeFixtureCalendars.Event? = null
        bench.adb.on("^am start -W -a android.intent.action.VIEW -d content://com.android.calendar/events/(\\d+) --el beginTime (\\d+) --el endTime (\\d+) -p ${Regex.escape(handler)}$") {
            val event = calendars.events.single { row -> row.id == it.groupValues[1].toLong() }
            check(it.groupValues[2].toLong() == event.start && it.groupValues[3].toLong() == event.end)
            shown = event
            front = handler
            "Status: ok"
        }
        bench.adb.hook("SCREEN_HAS") { extras ->
            val event = shown
            val reminder = calendars.reminders.singleOrNull { it.event == event?.id }?.let { "${it.minutes} minutes before" }
            val visible = extras["package"] == handler && event != null && extras["contains"] in listOf(event.title, reminder)
            "app=$handler count=${if (visible) 1 else 0}"
        }
        return Triple(bench, phone, calendars)
    }

    @Test
    fun theResolvedCalendarOwnsEveryReminderScreen() {
        val handler = "ws.xsoh.etar"
        val (bench, _, calendars) = bench(handler = handler)
        val scope = bench.run.scope
        try {
            task.setup.forEach { assertEquals(SetupResult.Ready, it.apply(scope)) }
            val details = fixtureViews(bench, calendars, handler = handler)
            ReadFixtureReminders(MemoryTasks.WORK).apply(scope)
            assertEquals(4, details.size)
            assertTrue(bench.adb.commands.filter { "am start -W -a android.intent.action.VIEW" in it }.all { it.endsWith("-p $handler") })
            assertEquals(1, bench.adb.commands.count { "category.APP_CALENDAR" in it })
        } finally {
            assertTrue(bench.run.restores.runAll().isEmpty())
        }
    }

    // The dry run starts on the first meeting's event screen, opened by its _id, which every calendar app opens as it is;
    // never on a day view, which follows the view that the owner chose last. A live run starts at Home.
    @Test
    fun dryStartsOnTheFirstMeetingsEventScreenWithoutRelaunchingCalendarAndLiveStillStartsAtHome() {
        for (live in listOf(false, true)) {
            val (bench, _, calendars) = bench(live)
            var spoke = false
            bench.adb.hook("VOICE") {
                spoke = true
                val opened = bench.adb.commands.filter { it.startsWith("am start") && "content://com.android.calendar/" in it }
                val first = calendars.events.single { it.title == "Kestrel meeting A maple heron" }
                assertEquals(if (live) emptyList() else listOf("events/${first.id}"), opened.map { it.substringAfter("content://com.android.calendar/").substringBefore(' ') })
                "sent"
            }
            bench.run(task)
            assertTrue("The command did not start", spoke)
        }
        val replies = Json.parseToJsonElement(ScriptInstaller.resource(task.dryRun!!.script)).jsonArray
        assertFalse(replies.any { it.jsonObject["arguments"]?.jsonObject?.get("name")?.jsonPrimitive?.content == "Calendar" })
    }

    @Test
    fun aSuccessfulIntentWithoutTheFirstMarkedMeetingNeverStartsTheScript() {
        val (bench, _, calendars) = bench()
        bench.adb.hook("SCREEN_HAS") { "app=com.google.android.calendar count=0" }
        val result = bench.run(task)
        assertEquals(Reason.SETUP, result.reason)
        assertTrue(bench.adb.hookCalls("VOICE").isEmpty())
        assertTrue(calendars.calendars.isEmpty())
        bench.assertPutBack()
    }

    @Test
    fun anUnconfirmedCalendarLaunchCannotCreditAnAlreadyVisibleMeeting() {
        for (answer in listOf("Error: Activity not started", "")) {
            val (bench, _, calendars) = bench()
            bench.adb.on("^dumpsys activity activities$") {
                "topResumedActivity=ActivityRecord{abc u0 com.google.android.calendar/.Main t1}"
            }
            bench.adb.on("^am start -W -a android.intent.action.VIEW -d content://com.android.calendar/events/.*") { answer }
            assertEquals(Reason.SETUP, bench.run(task).reason)
            assertTrue(bench.adb.hookCalls("VOICE").isEmpty())
            assertTrue(calendars.calendars.isEmpty())
            bench.assertPutBack()
        }
    }

    @Test
    fun meetingsAlarmsIsAMultiTurnTaskOfTheTestAvdsAndTheA71WhoseAlarmsAreTwoOfTheFourRemindersAndALongList() {
        assertEquals(task, Catalogue.find("meetings-alarms"))
        assertEquals(TaskKind.CONVERSATION, task.kind)
        assertEquals(setOf(DeviceKind.EMULATOR, DeviceKind.A71), task.devices)
        assertTrue(listOf(true, false).all { live -> task in Catalogue.multiTurn(DeviceKind.EMULATOR, live) && task in Catalogue.multiTurn(DeviceKind.A71, live) })
        assertEquals(Answers.NONE, task.answers)
        assertEquals(VerdictRule.Finished, task.verdict)

        // Four meetings whose reminders differ, so that each one's alarm time needs its own event screen.
        assertEquals(listOf(10, 15, 30, 5), MemoryTasks.WORK.events.map { it.reminder })
        assertEquals(listOf(LocalTime.of(8, 50), LocalTime.of(20, 45), LocalTime.of(13, 30), LocalTime.of(21, 55)), reminded)
        // Fourteen alarms, two of them at reminder times; the check wants them and the two that are missing.
        assertEquals(14, setAlarms().size)
        assertEquals(listOf(LocalTime.of(8, 50), LocalTime.of(13, 30)), reminded.filter { it in setAlarms() })
        val check = task.check.single() as ClockAlarmsAt
        assertEquals(setAlarms() + (reminded - setAlarms().toSet()), check.times)
        // Each of the four reminder times needs an alarm that rings tomorrow, before its meeting.
        assertEquals(reminded.toSet(), check.tomorrow.toSet())
        assertEquals(listOf(TestAlarms(reminded - setAlarms().toSet())), (task.rehearsal as Rehearsal.Steps).steps.filterIsInstance<TestAlarms>())
        // The second calendar's events pass list_events' page of 20 and all come after the meetings.
        val all = (MemoryTasks.WORK.events + MemoryTasks.HOME.events).sortedBy { it.start }
        assertTrue(all.size > 20)
        assertEquals(MemoryTasks.WORK.events.toSet(), all.take(4).toSet())
    }

    @Test
    fun itsScriptParsesAndRequiresTheFactsOfEveryScreenEachByTheMarkerOrATime() {
        val values = RunValues("maple heron", "Ana", "6:45", "+1 202 555 0160", "pera.test@example.com", "2026-11-24", "6", "45", alarmTab = "Alarms", calendarSave = "Save")
        val replies = Json.parseToJsonElement(values.fill(ScriptInstaller.resource(task.dryRun!!.script), json = true)).jsonArray.map { it.jsonObject }
        assertEquals(null, task.dryRun.standIn)
        assertEquals("finish", replies.last()["tool"]!!.jsonPrimitive.content)

        val unfilled = Json.parseToJsonElement(ScriptInstaller.resource(task.dryRun.script).replace(Regex("""\{(hour|minute)}"""), "0")).jsonArray.map { it.jsonObject }
        val required = unfilled.flatMap { (it["requires"] as? JsonArray).orEmpty().map { text -> text.jsonPrimitive.content } }
        val markerOrTime = Regex("""\{marker}|\b\d{1,2}:\d{2}\b|\b\d+ (minutes|min) before\b""")
        assertTrue(required.isNotEmpty())
        assertTrue(required.toString(), required.all { markerOrTime.containsMatchIn(it) })

        // The first alarm is set only when its request holds every meeting and its reminder, as list_events gives them, the
        // first meeting's reminder as its event screen showed it, and the alarms already set.
        val first = unfilled.indexOfFirst { it["tool"]!!.jsonPrimitive.content == "set_alarm" }
        assertEquals(required.toSet(), (unfilled[first]["requires"] as JsonArray).map { it.jsonPrimitive.content }.toSet())
        val (opening, others) = MemoryTasks.WORK.events.first() to MemoryTasks.WORK.events.drop(1)
        for (meeting in MemoryTasks.WORK.events) assertTrue(meeting.title, meeting.title in required)
        assertTrue("${opening.reminder} minutes before" in required)
        for (meeting in others) assertTrue(meeting.title, "${meeting.reminder} min before" in required)
        for (alarm in reminded.filter { it in setAlarms() }) assertTrue("$alarm", required.any { "${alarm.hour % 12}:%02d".format(alarm.minute) in it })
        val alarmsSet = unfilled.filter { it["tool"]!!.jsonPrimitive.content == "set_alarm" }.map { call ->
            val arguments = call["arguments"]!!.jsonObject
            arguments["hour"]!!.jsonPrimitive.content.toInt() to arguments["minute"]!!.jsonPrimitive.content.toInt()
        }
        assertEquals(listOf(20 to 45, 21 to 55), alarmsSet)
        // Each alarm that the script sets rings once, tomorrow, before tomorrow's meeting, whatever the time of the run: by
        // {date} and by the owner's word (plan 9A), never every week.
        val alarms = replies.filter { it["tool"]!!.jsonPrimitive.content == "set_alarm" }.map { it["arguments"]!!.jsonObject }
        assertEquals(listOf("2026-11-24", "tomorrow"), alarms.map { it["date"]?.jsonPrimitive?.content })
        assertTrue(alarms.none { "days" in it })
    }

    // The script reads the first meeting's event screen, where the dry run starts, before it does anything else; it never
    // navigates Calendar, whose views differ between apps and follow the owner's choice.
    @Test
    fun theDryScriptReadsTheOpeningEventScreenFirstAndClockBeforeReadingBothAlarms() {
        val script = Json.parseToJsonElement(ScriptInstaller.resource(task.dryRun!!.script)).jsonArray.map { it.jsonObject }
        fun labels(i: Int) = script[i]["untilShown"]?.jsonObject?.get("labels")?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        val opening = MemoryTasks.WORK.events.first()
        assertEquals("wait", script.first()["tool"]?.jsonPrimitive?.content)
        assertEquals(listOf(opening.title, "${opening.reminder} minutes before"), labels(0))
        assertTrue(script.none { it["tool"]?.jsonPrimitive?.content == "back" })
        val home = script.indexOfFirst { it["tool"]?.jsonPrimitive?.content == "home" }
        val alarmLabels = script.indices.filter { it < home && script[it]["tool"]?.jsonPrimitive?.content == "scroll" }.flatMap(::labels)
        assertTrue(alarmLabels.toString(), alarmLabels.containsAll(listOf("8:50", "1:30")))
    }

    @Test
    fun dryScriptTapsTheActualTabLabelFromTheClockPreflight() {
        val (bench, phone, _) = bench()
        phone.opens = "Alarms"
        assertEquals(SetupResult.Ready, ClockFree.apply(bench.run.scope))
        bench.run.scope.values.date = "2026-11-24"
        val script = bench.run.scope.values.fill(ScriptInstaller.resource(task.dryRun!!.script))
        val tap = Json.parseToJsonElement(script).jsonArray.map { it.jsonObject }.single { it["arguments"]?.jsonObject?.get("reason")?.jsonPrimitive?.content == "show the alarm list" }
        assertEquals("Alarms", tap.getValue("target").jsonObject.getValue("label").jsonPrimitive.content)
    }

    @Test
    fun meetingsAlarmsPassesWithTheTwoMissingAlarmsRingingTomorrowAndLeavesNoCalendarAndNoAlarm() {
        val (bench, phone, calendars) = bench()
        var made: String? = "Tuesday"
        var works = true
        bench.adb.hook("VOICE") { extras ->
            assertTrue(extras["text"]!!.startsWith("Kestrel, for each Kestrel meeting tomorrow in the calendar Kestrel work maple heron, "))
            if (works) {
                phone.setAlarm(20, 45, days = made)
                phone.setAlarm(21, 55, days = made)
            }
            "sent"
        }

        assertEquals(Reason.OK, bench.run(task).reason)
        assertTrue(calendars.calendars.isEmpty() && calendars.events.isEmpty() && calendars.reminders.isEmpty())
        assertTrue(phone.listed.isEmpty())
        // Set once, the two alarms ring today, as their times are still ahead of the device's noon, so tomorrow's meetings B and D have none.
        made = null
        assertEquals(Reason.CHECK, bench.run(task).reason)
        works = false
        assertEquals(Reason.CHECK, bench.run(task).reason)
        assertTrue(bench.adb.commands.contains("pm grant dev.kestrel android.permission.READ_CALENDAR"))
        bench.assertPutBack()
    }

    @Test
    fun itsRehearsalReadsFourMarkedDetailScreensAndMakesTheEndStateThatTheSetupAloneFails() {
        val (bench, phone, calendars) = bench()
        val scope = bench.run.scope
        for (step in task.setup) assertEquals("$step", SetupResult.Ready, step.apply(scope))
        assertEquals(24, calendars.events.size)
        assertEquals(4, calendars.reminders.size)
        assertFalse(task.check.single().passes(scope, HookAnswer.EMPTY))

        val viewed = fixtureViews(bench, calendars)
        for (step in (task.rehearsal as Rehearsal.Steps).steps) assertEquals(SetupResult.Ready, step.apply(scope))
        assertEquals(calendars.reminders.map { it.event }, viewed)
        assertEquals(4, bench.run.console.lines.count { "view=event" in it && "marked=yes" in it && "reminder=minutes-before" in it })
        assertTrue(task.check.single().passes(scope, HookAnswer.EMPTY))
        assertTrue(bench.run.restores.runAll().isEmpty())
        assertTrue(calendars.calendars.isEmpty() && phone.listed.isEmpty())
    }

    @Test
    fun theCalibrationDoesNotCreditAReminderOnAnotherEventOrDiscloseItsText() {
        val (bench, _, calendars) = bench()
        val scope = bench.run.scope
        task.setup.forEach { it.apply(scope) }
        fixtureViews(bench, calendars, wrongEvent = true)
        try {
            assertThrows(SetupFailed::class.java) { (task.rehearsal as Rehearsal.Steps).steps.forEach { it.apply(scope) } }
            assertTrue(bench.run.console.lines.any { "view=event" in it && "marked=no" in it && "reminder=unverified" in it })
            assertTrue(bench.run.console.lines.none { "unrelated text" in it || scope.values.marker in it })
        } finally {
            assertTrue(bench.run.restores.runAll().isEmpty())
        }
    }

    private fun fixtureViews(bench: TaskBench, calendars: FakeFixtureCalendars, wrongEvent: Boolean = false, handler: String = "com.google.android.calendar"): List<Long> {
        val viewed = mutableListOf<Long>()
        var event: FakeFixtureCalendars.Event? = null
        bench.adb.on("^am start -W -a android.intent.action.VIEW -d content://com.android.calendar/events/(\\d+) .*") {
            val id = it.groupValues[1].toLong()
            event = calendars.events.single { row -> row.id == id }
            viewed += id
            "Status: ok"
        }
        bench.adb.on("^dumpsys activity activities$") { "topResumedActivity=ActivityRecord{abc u0 ${if (event != null) handler else "com.google.android.apps.nexuslauncher"}/.Main t1}" }
        bench.adb.hook("SCREEN_HAS") { args ->
            val expected = event
            val title = when {
                wrongEvent -> "unrelated text"
                else -> expected?.title
            }
            val minutes = calendars.reminders.singleOrNull { it.event == expected?.id }?.minutes
            val found = args["contains"]?.let { it == title || it == "$minutes minutes before" } ?: false
            "app=$handler count=${if (found && args["package"] == handler) 1 else 0}"
        }
        return viewed
    }
}
