package dev.kestrel.agent

import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.GlobalKind
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.FakeApps
import dev.kestrel.agent.testing.Fixtures
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import dev.kestrel.safety.SafetySettings
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.UiAutomatorDump
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plan 9A's task on fixture screens (Task 5, behaviours 11 and 12): one request that needs facts from many screens, the
 * shape of the S23+'s failure (main spec 16.5) and of the evaluation's `meetings-alarms`. The meetings come from
 * `list_events`, each meeting's reminder from its own event screen and the alarms from Clock's alarm list, which is longer
 * than one screen; the scripted model's first `set_alarm` requires what it needs, so that the run fails when the history
 * has lost it. The screens hold only what a real snapshot holds, the nodes on the screen (`SnapshotBuilder`), and Kestrel
 * quotes them as the app does by default, with datamarking on (`AdvancedSettings.DATAMARKING_DEFAULT`).
 */
class WorkingMemoryScenarioTest {
    private fun screen(name: String) = Fixtures.screen(name)

    private val homeScreen = screen("scenario-home")
    private val clockScreen = screen("memory-clock-clock")
    private val firstAlarms = screen("memory-clock-alarms-1")
    private val secondAlarms = screen("memory-clock-alarms-2")

    // The list that set_alarm reads before each alarm intent (plan 9A, the alarm's date): Google Clock 9.3's, as recorded on
    // kestrel-api37b, whose two weekly alarms are none that the intents of 10:45 and 15:55 take.
    private val clockList = UiAutomatorDump.read("/dev/kestrel/agent/clock/list-before.xml")

    private fun harness(day: Day, replies: List<JsonObject>, model: ModelInfo = ScriptedModel.INFO): Harness {
        val dayScreen = screen(day.screen)
        return Harness(homeScreen, replies, settings = AgentSettings(safety = SafetySettings(testMode = false), datamarking = true), model = model, launcher = FakeApps.DEFAULT + LauncherApp("Calendar", CALENDAR, "2026.11") + LauncherApp("Clock", CLOCK, "7.12")).apply {
            screen.on({ action, _ -> opened(action) == CALENDAR }) { dayScreen }
            screen.on({ action, _ -> opened(action) == CLOCK }) { clockScreen }
            // Android resolves the clock's intents to Google Clock.
            screen.resolver = { CLOCK }
            screen.on({ action, _ -> sent(action) == SHOW_ALARMS }) { clockList }
            for (meeting in day.meetings) screen.onTap(meeting.chip, screen("memory-calendar-event-${meeting.key}"))
            screen.on({ action, _ -> action == ScreenAction.Global(GlobalKind.BACK) }) { dayScreen }
            screen.onTap("Alarm", firstAlarms)
            screen.on({ action, current -> action is ScreenAction.Scroll && current == firstAlarms }) { secondAlarms }
            screen.on({ action, _ -> action == ScreenAction.Global(GlobalKind.HOME) }) { homeScreen }
            data.answer("list_events", DataResult.Ok(day.meetings.map { DataLine("event · ${it.time}", listOf(DataField("title", it.title), DataField("calendar", "Work"))) }))
            data.answer(
                "set_alarm",
                DataResult.Opens(IntentSpec(SET_ALARM, packageName = CLOCK), "Kestrel asked the clock app to set an alarm for 10:45.", front = false),
                DataResult.Opens(IntentSpec(SET_ALARM, packageName = CLOCK), "Kestrel asked the clock app to set an alarm for 15:55.", front = false),
            )
            // Inside meeting B's room plan (980 to 1580 on its screen), where the tree has no text.
            eyes.lines = ROOM_PLAN.mapIndexed { index, text -> OcrLine(text, IntRect(80, 1040 + index * 60, 1000, 1090 + index * 60), 0.95) }
            owner.confirms += List(2) { ConfirmEnd.YES }
        }
    }

    private fun opened(action: ScreenAction): String? = ((action as? ScreenAction.Launch)?.launch?.opens as? CheckedLaunch.Opens.App)?.packageName

    private fun sent(action: ScreenAction): String? = ((action as? ScreenAction.Launch)?.launch?.opens as? CheckedLaunch.Opens.Activity)?.intent?.action

    private fun listEvents() = call("list_events", null, null, null, "from" to "2026-11-21", "to" to "2026-11-21")

    private fun openApp(name: String) = call("open_app", null, null, null, "name" to name, "reason" to "read what it shows")

    private fun tap(meeting: Meeting) = tap(meeting.chip)

    private fun tap(label: String) = call("tap", label, null, null, "reason" to "read it", "category" to "reading")

    private fun back() = call("back", null, null, null, "reason" to "back to the meetings")

    private fun lookCloser() = call("look_closer", null, null, null, "reason" to "read the room plan")

    // Each meeting's screen in turn, and back to the day after each; look_closer on meeting B's room plan when [lookAtB].
    private fun readEachMeeting(day: Day, lookAtB: Boolean = false): List<JsonObject> = day.meetings.flatMap { meeting ->
        listOfNotNull(tap(meeting), lookCloser().takeIf { lookAtB && meeting == B }, back())
    }

    private fun readTheAlarms(): List<JsonObject> = listOf(
        openApp("Clock"),
        tap("Alarm"),
        call("scroll", null, null, null, "direction" to "down", "reason" to "read the rest of the alarm list", "category" to "reading"),
    )

    private fun setAlarm(hour: Int, minute: Int, requires: List<String> = emptyList()): JsonObject {
        val alarm = call("set_alarm", null, null, null, "hour" to hour, "minute" to minute)
        return if (requires.isEmpty()) alarm else JsonObject(alarm + ("requires" to JsonArray(requires.map(::JsonPrimitive))))
    }

    private fun finish(vararg steps: Int) =
        call("finish", null, null, null, "summary" to "The alarms that were missing are set.", "evidence" to steps.map { mapOf("step" to it) })

    // Behaviour 11: within the budget every step stays in full, so the request that sets the first missing alarm holds the
    // meetings' lines, every meeting's reminder and both alarm screens' times, nine screens after the first of them.
    @Test
    fun theRequestThatSetsTheFirstMissingAlarmHoldsWhatEveryScreenBefore() = runTest {
        val facts = DAY.meetings.map { it.time } + DAY.meetings.map { "\"${it.reminder}\"" } + listOf("\"8:50 AM\"", "\"1:30 PM\"")
        val harness = harness(
            DAY,
            listOf(listEvents(), openApp("Calendar")) + readEachMeeting(DAY) + readTheAlarms() +
                listOf(call("home", null, null, null, "reason" to "the alarms are set without Clock's screen"), setAlarm(10, 45, facts), setAlarm(15, 55), finish(15, 16)),
        )

        val report = harness.run(TASK)

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(0, harness.model.left)
        assertEquals(listOf("list_events", "set_alarm", "set_alarm"), harness.data.calls)
    }

    // Behaviour 12: the same request on a busier day, for a model whose window just holds the task, so that the budget is
    // the floor's and the earlier screens shrink twice while the facts never do. Every request holds the meetings' lines
    // and what look_closer read in full; the script reopens the two meetings whose alarms are missing, whose first screens
    // shrank, to read their reminders again, and the first missing alarm's request holds all the facts after both
    // compactions.
    @Test
    fun aSmallBudgetShrinksTheEarlierScreensTwiceAndKeepsTheFacts() = runTest {
        val probe = harness(BUSY_DAY, listOf(finish())).also { it.run(TASK) }.model.requests.first()
        val small = floorModel(probe)
        val reopenB = tap(B)
        val reopenD = tap(D)
        val firstAlarm = setAlarm(10, 45, BUSY_DAY.meetings.map { it.time } + ROOM_PLAN)
        val script = listOf(listEvents(), openApp("Calendar")) + readEachMeeting(BUSY_DAY, lookAtB = true) + readTheAlarms() +
            listOf(openApp("Calendar"), reopenB, back(), reopenD, back(), firstAlarm, setAlarm(15, 55))
        val harness = harness(BUSY_DAY, script + finish(script.size - 1, script.size), small)

        val report = harness.run(TASK)

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(0, harness.model.left)
        assertEquals(listOf("list_events", "set_alarm", "set_alarm"), harness.data.calls)
        val requests = harness.model.requests

        // Request n gets reply n of the script, so step n + 1 is what that reply did.
        fun requestOf(reply: JsonObject) = script.lastIndexOf(reply)
        fun stepOf(reply: JsonObject) = script.indexOf(reply) + 1
        val shrunk = requests.map(::shrunkScreens)
        // A compaction is a request with more shrunk screens than the one before it: two, the first before the reopening
        // and both before the first missing alarm.
        val compactions = shrunk.zipWithNext().withIndex().filter { (_, pair) -> pair.second > pair.first }.map { it.index + 1 }
        assertEquals(shrunk.toString(), 2, compactions.size)
        assertTrue(compactions.toString(), compactions.first() <= requestOf(reopenB) && compactions.last() <= requestOf(firstAlarm))
        val lookedAt = stepOf(lookCloser())
        for ((index, request) in requests.withIndex()) {
            assertFalse(index.toString(), texts(request).any { it.contains("earlier steps left out") })
            // The facts never shrink: the meetings' lines from step 1 on, and what look_closer read from its step on.
            if (index >= 1) BUSY_DAY.meetings.forEach { assertTrue("$index", result(request, 1).contains(it.time)) }
            if (index >= lookedAt) ROOM_PLAN.forEach { assertTrue("$index", result(request, lookedAt).contains(it)) }
        }
        // When the script reopens meetings B and D, their first screens have shrunk.
        assertTrue(isShrunk(result(requests[requestOf(reopenB)], stepOf(tap(B)))))
        assertTrue(isShrunk(result(requests[requestOf(reopenD)], stepOf(tap(D)))))
    }

    private fun texts(request: ChatRequest): List<String> = request.messages.mapNotNull {
        when (it) {
            is ChatMessage.ToolResult -> it.text
            is ChatMessage.User -> it.parts.filterIsInstance<Part.Text>().joinToString("\n") { part -> part.text }
            is ChatMessage.Assistant -> null
        }
    }

    // The result of step [step] in [request], with what it brought, its datamarking's marks read as spaces.
    private fun result(request: ChatRequest, step: Int): String =
        request.messages.filterIsInstance<ChatMessage.ToolResult>().single { it.text.startsWith("Result (step $step)") }.text.replace(Quoting.MARK, ' ')

    // A screen's step without its observation, full or relabelled: its result line and its summary only.
    private fun isShrunk(result: String): Boolean = "\nObservation " !in result && "\nEarlier screen (step " !in result

    private fun shrunkScreens(request: ChatRequest): Int = request.messages.filterIsInstance<ChatMessage.ToolResult>()
        .count { it.name in SCREEN_TOOLS && isShrunk(it.text) }

    private class Meeting(val key: String, val title: String, val chip: String, val time: String, val reminder: String)

    // A day in the calendar: its day view's screen and its Work meetings, in the order of the day.
    private class Day(val screen: String, val meetings: List<Meeting>)

    private companion object {
        const val CALENDAR = "com.google.android.calendar"
        const val CLOCK = "com.google.android.deskclock"
        const val SET_ALARM = "android.intent.action.SET_ALARM"
        const val SHOW_ALARMS = "android.intent.action.SHOW_ALARMS"
        const val TASK = "For each meeting tomorrow in my Work calendar, there should be a Clock alarm at the time of the meeting's reminder. " +
            "Create the alarms that are missing."

        val SCREEN_TOOLS = setOf("open_app", "tap", "back", "scroll", "home")

        val A = Meeting("a", "Design review", "Design review, 9:00 – 10:00 AM, Work", "2026-11-21 09:00 to 10:00", "10 minutes before")
        val B = Meeting("b", "Budget planning", "Budget planning, 11:00 AM – 12:00 PM, Work", "2026-11-21 11:00 to 12:00", "15 minutes before")
        val C = Meeting("c", "Customer demo", "Customer demo, 2:00 – 3:00 PM, Work", "2026-11-21 14:00 to 15:00", "30 minutes before")
        val D = Meeting("d", "Team retro", "Team retro, 4:00 – 5:00 PM, Work", "2026-11-21 16:00 to 17:00", "5 minutes before")

        // The evaluation's day: four meetings whose reminders differ, two of whose alarms are missing (B's and D's).
        val DAY = Day("memory-calendar-day", listOf(A, B, C, D))

        // A busier day: four more meetings, whose reminders fall on alarms that exist, so that the same alarms are missing.
        // A day view's or a meeting's screen holds only what is on the screen, about 700 tokens with datamarking, so that
        // the evaluation's day fits in the floor's room after one compaction; this one's eight meetings need two.
        val BUSY_DAY = Day(
            "memory-calendar-busy-day",
            listOf(
                Meeting("e", "Stand-up", "Stand-up, 8:00 – 8:15 AM, Work", "2026-11-21 08:00 to 08:15", "15 minutes before"),
                A,
                Meeting("f", "Hiring sync", "Hiring sync, 10:00 – 10:30 AM, Work", "2026-11-21 10:00 to 10:30", "10 minutes before"),
                B,
                Meeting("g", "Vendor review", "Vendor review, 12:00 – 12:30 PM, Work", "2026-11-21 12:00 to 12:30", "10 minutes before"),
                C,
                D,
                Meeting("h", "Release planning", "Release planning, 5:00 – 5:30 PM, Work", "2026-11-21 17:00 to 17:30", "15 minutes before"),
            ),
        )

        // What OCR reads in meeting B's attached room plan, which the tree does not hold.
        val ROOM_PLAN = listOf("Room 2.4 · second floor, east wing", "Projector: ask at the front desk")
    }
}
