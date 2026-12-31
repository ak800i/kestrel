package dev.kestrel.agent

import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.SteerChannel
import dev.kestrel.agent.loop.AlarmSchedule
import dev.kestrel.agent.loop.change
import dev.kestrel.agent.loop.clock.ClockWords
import dev.kestrel.agent.loop.clock.GoogleClock
import dev.kestrel.agent.loop.samsung
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.AlarmIdentity
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.port.EvaluationClockPolicy
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.GlobalKind
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.OperationState
import dev.kestrel.agent.port.Press
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.Part
import dev.kestrel.screen.model.ScreenJson
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.UiAutomatorDump
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * set_alarm with the owner's day (plan 9A, the alarm's date): Android's alarm intent has no date, so "10:45 tomorrow" at
 * 10:13 is set through the intent with Google Clock's screen shown and moved to tomorrow there, and the result says when it
 * rings. Before the intent, Kestrel reads Google Clock's alarm list: the intent takes a one-time alarm of its time and label
 * as its own, so such an alarm, on or off, sets nothing. The screens are Google Clock 9.3's, as uiautomator recorded them on
 * kestrel-api37b on 16 December 2026 at 10:13 and, with the alarms at 22:45, at 17:40.
 */
class AlarmDateTest {
    private val stop = call("fail", null, null, null, "reason" to "Stop.")
    private val tomorrow = call("set_alarm", null, null, null, "hour" to 10, "minute" to 45, "label" to "Probe", "date" to "tomorrow")
    private val intent = IntentSpec("android.intent.action.SET_ALARM")

    private fun screen(name: String): ScreenSnapshot = UiAutomatorDump.read("/dev/kestrel/agent/clock/$name.xml")

    private fun evening(label: String?): JsonObject =
        call("set_alarm", null, null, null, *listOfNotNull("hour" to 22, "minute" to 45, label?.let { "label" to it }, "date" to "tomorrow").toTypedArray())

    private fun harness(clock: String = GoogleClock.PACKAGE, calls: List<JsonObject> = listOf(tomorrow, stop), at: LocalTime = LocalTime.of(10, 13, 30)): Harness =
        Harness(Screens.app("com.android.launcher3", "Home"), calls).apply {
            this.clock.time = ZonedDateTime.of(2026, 12, 16, at.hour, at.minute, at.second, 0, ZoneId.of("Europe/Belgrade"))
            screen.resolver = { clock }
            screen.installed = screen.installed + clock
            data.answer("set_alarm", DataResult.Opens(intent, "Kestrel asked the clock app to set an alarm that rings once, today.", front = true))
        }

    // Google Clock's alarm list shows [before] when Kestrel opens it to read it, and [after] once the alarm intent ran; each
    // press after it shows the next recorded screen, and Back on any of the clock's screens shows the home screen, as Back
    // from the root of the clock's task does.
    private fun Harness.clockScreens(vararg steps: Pair<String, String>, before: String = "list-before", after: String = "list-today") {
        screen.on({ action, _ -> sent(action)?.action == SHOW_ALARMS }) { screen(before) }
        screen.onOpen(screen(after))
        screen.on({ action, shown -> action == ScreenAction.Global(GlobalKind.BACK) && ScreenTree.frontWindow(shown)?.packageName == GoogleClock.PACKAGE }) { HOME }
        for ((pressed, next) in steps) {
            screen.on({ action, shown ->
                val element = (action as? ScreenAction.Tap)?.key?.let(shown::element)
                element != null && (ScreenTree.idName(element.viewId) ?: element.contentDescription) == pressed
            }) { screen(next) }
        }
    }

    private fun sent(action: ScreenAction): IntentSpec? = ((action as? ScreenAction.Launch)?.launch?.opens as? CheckedLaunch.Opens.Activity)?.intent

    private fun Harness.kinds(): List<String> = screen.actions.map { it::class.simpleName.orEmpty() }

    @Test
    fun anAlarmForTomorrowAtATimeStillAheadTodayIsMovedToTomorrowOnTheClocksScreen() = runTest {
        val harness = harness()
        harness.clockScreens(
            "alarm_card" to "editor",
            "schedule_alarm_action" to "calendar",
            "Thursday, December 17" to "calendar-picked",
            "confirm_button" to "editor-scheduled",
            "save_button" to "list-tomorrow",
        )

        harness.run("set an alarm for 10:45 tomorrow called Probe")

        assertEquals(listOf(true), harness.data.alarmShowsClock)
        // The list is read before the intent; its two cards fit on the screen, which does not scroll. Back afterwards shows
        // the home screen, which was in front before set_alarm (plan 9A's release candidate).
        assertEquals(listOf(SHOW_ALARMS, intent.action), harness.screen.sent.map { it.action })
        assertEquals(listOf("Launch", "Launch", "Tap", "Tap", "Tap", "Tap", "Tap", "Global"), harness.kinds())
        assertEquals(HOME, harness.screen.current)
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("Kestrel set an alarm for 10:45 that rings once, tomorrow; the clock's alarm list shows it there."))
    }

    @Test
    fun aMoveThatStopsSaysThatTheAlarmRingsTodayAndWhy() = runTest {
        val harness = harness()
        // The calendar does not answer the date's press.
        harness.clockScreens("alarm_card" to "editor", "schedule_alarm_action" to "calendar")

        val report = harness.run("set an alarm for 10:45 tomorrow called Probe")

        // The step's record names where the move stopped, by a fixed word (plan 9C, Task 16).
        assertEquals("set_alarm#unchanged", report.path.first().wire)

        val text = harness.lastRequestText()
        assertTrue(
            text,
            text.contains(
                "Kestrel set an alarm for 10:45 that rings once, today, and could not move it to tomorrow on the clock's screen: the clock's screen did not change. " +
                    "Ask the owner whether to keep it.",
            ),
        )
    }

    // Review of plan 9A: Android's alarm intent turns on a one-time alarm of its time and label and moves its next ring, so
    // the move would have moved the owner's own alarm to the new day.
    @Test
    fun aOneTimeAlarmOfTheSameTimeAndLabelOnOrOffSetsNothingAndSaysSo() = runTest {
        val cases = listOf(
            Triple("list-evening", "Probe", "a one-time alarm at 22:45 with this label that is on"),
            Triple("list-probe-off", "Probe", "a one-time alarm at 22:45 with this label that is off"),
            // Without a label, the intent takes a one-time alarm of its time whatever its label.
            Triple("list-two-labels", null, "one-time alarms at 22:45 that are on and off"),
        )
        for ((list, label, existing) in cases) {
            val harness = harness(calls = listOf(evening(label), stop), at = LocalTime.of(17, 40))
            harness.clockScreens(before = list)

            harness.run("set an alarm for 22:45 tomorrow")

            assertEquals(list, listOf(SHOW_ALARMS), harness.screen.sent.map { it.action })
            assertTrue(harness.kinds().toString(), "Tap" !in harness.kinds())
            // An alarm that sets nothing does not leave the list that Kestrel read in front either.
            assertEquals(list, HOME, harness.screen.current)
            val text = harness.lastRequestText()
            assertTrue(
                text,
                text.contains(
                    "Kestrel set nothing: the clock app already has $existing, and Android's alarm intent would change it instead of adding a new alarm. " +
                        "Ask the owner whether to change it.",
                ),
            )
        }
    }

    @Test
    fun anAlarmWithAnotherLabelAtTheSameTimeIsNoReasonToSetNothing() = runTest {
        val harness = harness(calls = listOf(evening("Gym"), stop), at = LocalTime.of(17, 40))
        harness.clockScreens(before = "list-two-labels", after = "list-two-labels")

        harness.run("set an alarm for 22:45 tomorrow called Gym")

        assertEquals(listOf(SHOW_ALARMS, intent.action), harness.screen.sent.map { it.action })
        // A read of only the last part would miss a change to an earlier card.
        assertEquals(listOf("Launch", "Slide", "Slide", "Launch"), harness.kinds().take(4))
        assertTrue(harness.lastRequestText(), !harness.lastRequestText().contains("Kestrel set nothing"))
    }

    // A71 dry run 12: Samsung Clock shows its list after the intent where Kestrel's read left it, at its end, where the new
    // card higher up does not show. A window that shows no change after the intent is read whole, and the read decides.
    @Test
    fun aWindowThatShowsNoChangeAfterTheIntentIsReadWholeBeforeTheMoveStops() = runTest {
        val harness = harness(calls = listOf(evening("Probe"), stop), at = LocalTime.of(17, 40))
        harness.clockScreens(after = "list-before")

        val report = harness.run("set an alarm for 22:45 tomorrow called Probe")

        assertTrue(harness.kinds().toString(), "Tap" !in harness.kinds())
        assertEquals("set_alarm#inventory", report.path.first().wire)
    }

    @Test
    fun cardsOfTheAlarmThatLookAlikeAfterTheIntentStopTheMoveWithoutAPress() = runTest {
        val harness = harness(calls = listOf(evening("Probe"), stop), at = LocalTime.of(17, 40))
        harness.clockScreens(after = "list-alike")

        val report = harness.run("set an alarm for 22:45 tomorrow called Probe")

        assertTrue(harness.kinds().toString(), "Tap" !in harness.kinds())
        val text = harness.lastRequestText()
        assertTrue(text, text.contains("and could not move it to tomorrow on the clock's screen: ${ClockWords.ALIKE}."))
        assertEquals("set_alarm#alike", report.path.first().wire)
    }

    @Test
    fun aClockAppWhoseScreenKestrelDoesNotKnowSetsNothingAndSaysSo() = runTest {
        val harness = harness(clock = "com.example.clock")

        harness.run("set an alarm for 10:45 tomorrow called Probe")

        assertTrue(harness.screen.launched.isEmpty())
        val text = harness.lastRequestText()
        assertTrue(
            text,
            text.contains("Kestrel set nothing: this clock app sets an alarm that rings once only for its next time, 10:45 today, not tomorrow. Ask the owner whether he wants it today instead."),
        )
    }

    // An alarm at its next time, or weekly, is set by the intent alone, which takes the clock's alarm of its time, days and
    // label just as on a date: Kestrel reads the clock's list before it too.
    private fun Harness.intentAlone(clock: String = GoogleClock.PACKAGE) = apply {
        screen.resolver = { clock }
        screen.installed = screen.installed + clock
        data.answer("set_alarm", DataResult.Opens(intent, "Kestrel asked the clock app to set an alarm.", front = false))
    }

    private fun alone(vararg arguments: Pair<String, Any>, at: LocalTime = LocalTime.of(17, 40), then: List<JsonObject> = listOf(stop)): Harness =
        Harness(Screens.app("com.android.launcher3", "Home"), listOf(call("set_alarm", null, null, null, *arguments)) + then).apply {
            clock.time = ZonedDateTime.of(2026, 12, 16, at.hour, at.minute, at.second, 0, ZoneId.of("Europe/Belgrade"))
        }

    @Test
    fun tomorrowAtATimeThatHasPassedTodayIsTheIntentsAloneAfterTheClocksList() = runTest {
        val harness = alone("hour" to 8, "minute" to 50, "date" to "tomorrow", at = LocalTime.of(10, 13, 30)).intentAlone()
        harness.clockScreens()

        harness.run("set an alarm for 8:50 tomorrow")

        assertEquals(listOf(false), harness.data.alarmShowsClock)
        assertEquals(listOf(SHOW_ALARMS, intent.action), harness.screen.sent.map { it.action })
        // The list that Kestrel read does not stay in front: Back shows the home screen, which was there before.
        assertEquals(listOf("Launch", "Launch", "Global"), harness.kinds())
        assertEquals(HOME, harness.screen.current)
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("Kestrel asked the clock app to set an alarm for 08:50 that rings once, tomorrow."))
    }

    // Review of plan 9A: the existing alarm's check ran only before a date's move, while the intent alone took the owner's
    // one-time alarm of the same time and label, and turned it on, just the same.
    @Test
    fun anAlarmAtItsNextTimeOfAOneTimeAlarmOfTheSameTimeAndLabelSetsNothingAndSaysSo() = runTest {
        for (arguments in listOf(arrayOf<Pair<String, Any>>("label" to "Probe"), arrayOf<Pair<String, Any>>("label" to "Probe", "date" to "today"))) {
            val harness = alone("hour" to 22, "minute" to 45, *arguments).intentAlone()
            harness.clockScreens(before = "list-probe-off")

            harness.run("set an alarm for 22:45 called Probe")

            assertEquals(arguments.toList().toString(), listOf(SHOW_ALARMS), harness.screen.sent.map { it.action })
            assertTrue(
                harness.lastRequestText(),
                harness.lastRequestText().contains("Kestrel set nothing: the clock app already has a one-time alarm at 22:45 with this label that is off"),
            )
        }
    }

    // Plan 9A's fix round: the alarm's minute may pass while Kestrel reads the clock's list, and the clock app sets the
    // intent's one-time alarm for its next time when the intent fires. The result says when it rings from that moment.
    private fun Harness.minutePassesDuringTheRead() {
        screen.on({ action, _ -> sent(action)?.action == SHOW_ALARMS }) {
            clock.time = clock.time.withHour(10).withMinute(45).withSecond(10)
            screen("list-before")
        }
        clockScreens()
    }

    @Test
    fun anAlarmWhoseMinutePassesWhileTheListIsReadRingsTomorrowAndSaysSo() = runTest {
        val harness = alone("hour" to 10, "minute" to 45, at = LocalTime.of(10, 44, 50)).intentAlone()
        harness.minutePassesDuringTheRead()

        harness.run("set an alarm for 10:45")

        assertEquals(listOf(SHOW_ALARMS, intent.action), harness.screen.sent.map { it.action })
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("Kestrel asked the clock app to set an alarm for 10:45 that rings once, tomorrow."))
    }

    @Test
    fun anAlarmForTodayWhoseMinutePassesWhileTheListIsReadSetsNothing() = runTest {
        val harness = alone("hour" to 10, "minute" to 45, "date" to "today", at = LocalTime.of(10, 44, 50)).intentAlone()
        harness.minutePassesDuringTheRead()

        harness.run("set an alarm for 10:45 today")

        assertEquals(listOf(SHOW_ALARMS), harness.screen.sent.map { it.action })
        assertEquals(HOME, harness.screen.current)
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("Kestrel set nothing: 10:45 today has passed."))
    }

    @Test
    fun aWeeklyAlarmOfTheSameTimeAndDaysSetsNothingAndOneOfOtherDaysIsSet() = runTest {
        val weekdays = listOf("monday", "tuesday", "wednesday", "thursday", "friday")
        val same = alone("hour" to 8, "minute" to 30, "days" to weekdays).intentAlone()
        same.clockScreens()

        same.run("set an alarm for 8:30 on weekdays")

        assertEquals(listOf(SHOW_ALARMS), same.screen.sent.map { it.action })
        assertTrue(same.lastRequestText(), same.lastRequestText().contains("Kestrel set nothing: the clock app already has a weekly alarm at 08:30 on these days that is off"))

        val other = alone("hour" to 8, "minute" to 30, "days" to weekdays.dropLast(1)).intentAlone()
        other.clockScreens()

        other.run("set an alarm for 8:30 from Monday to Thursday")

        assertEquals(listOf(SHOW_ALARMS, intent.action), other.screen.sent.map { it.action })
    }

    // Kestrel cannot read the list of a clock app whose screens it does not know: the intent alone runs as Android gives it.
    @Test
    fun aClockAppWhoseScreenKestrelDoesNotKnowTakesTheIntentAlone() = runTest {
        val harness = alone("hour" to 22, "minute" to 45).intentAlone(clock = "com.example.clock")

        harness.run("set an alarm for 22:45")

        assertEquals(listOf(intent.action), harness.screen.sent.map { it.action })
    }

    // Review of plan 9A: Google Clock's "Add alarm" is an ordinary press, which the safety layer judges as any other: the
    // system prompt's rule that alarms are set with set_alarm is the model's, and no app's button is refused by its name.
    @Test
    fun aPressOfGoogleClocksAddAlarmIsAnOrdinaryPress() = runTest {
        val add = call("tap", "Add alarm", null, null, "reason" to "create the missing alarm", "category" to "ordinary_settings")
        val harness = Harness(screen("list-today"), listOf(add, stop))

        harness.run("create the missing alarm for 15:55 tomorrow")

        assertEquals(listOf("Tap"), harness.kinds())
    }

    // Plan 9A's release candidate: the move does not leave the clock's list in front, so a finish cites set_alarm's step,
    // whose result says that the clock's list shows the alarm on its date.
    @Test
    fun theStepOfTheMovedAlarmIsTheFinishsEvidence() = runTest {
        val finish = call("finish", null, null, null, "summary" to "Set for tomorrow.", "evidence" to listOf(mapOf("step" to 1)))
        val harness = harness(calls = listOf(tomorrow, finish, stop))
        harness.clockScreens(
            "alarm_card" to "editor",
            "schedule_alarm_action" to "calendar",
            "Thursday, December 17" to "calendar-picked",
            "confirm_button" to "editor-scheduled",
            "save_button" to "list-tomorrow",
        )

        val report = harness.run("set an alarm for 10:45 tomorrow called Probe")

        assertEquals(EndReason.FINISHED, report.end)
    }

    // The live alarm-date runs of 26 and 27 December 2026: the completion audit rejected every first claim of a correct
    // alarm, because nothing in its evidence named the alarm's label ("no evidence shows that it was labelled …", 5 of 5
    // replayed samples). set_alarm's result names the label that the clock's list shows, so the audit reads it.
    @Test
    fun theMovedAlarmsResultNamesItsLabelForTheAudit() = runTest {
        val finish = call("finish", null, null, null, "summary" to "Set for tomorrow, labelled Probe.", "evidence" to listOf(mapOf("step" to 1)))
        val harness = harness(calls = listOf(tomorrow, finish, stop))
        harness.clockScreens(
            "alarm_card" to "editor",
            "schedule_alarm_action" to "calendar",
            "Thursday, December 17" to "calendar-picked",
            "confirm_button" to "editor-scheduled",
            "save_button" to "list-tomorrow",
        )

        harness.run("Set an alarm for 10:45 on 2026-12-17, labelled Probe.")

        val audit = harness.model.audits.single().messages.filterIsInstance<ChatMessage.User>().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(audit, "Kestrel set an alarm for 10:45 that rings once, tomorrow; the clock's alarm list shows it there. · label: \"Probe\"" in audit)
    }

    private fun listing(clock: String = GoogleClock.PACKAGE): Harness =
        Harness(HOME, listOf(call("list_alarms", null, null, null), stop)).apply {
            this.clock.time = ZonedDateTime.of(2026, 12, 16, 17, 40, 0, 0, ZoneId.of("Europe/Belgrade"))
            screen.resolver = { clock }
            screen.installed = screen.installed + clock
        }

    // Plan 9A's release candidate (live run of 17 December 2026): the model read Clock's list on Clock's screen, and with its
    // "Add alarm" in front it created an alarm there. list_alarms gives the list as data and shows the home screen again.
    @Test
    fun listAlarmsGivesEveryAlarmOfTheClocksListAndShowsTheScreenThatWasInFront() = runTest {
        val harness = listing()
        harness.clockScreens(before = "list-two-labels")

        harness.run("which alarms do I have")

        assertEquals(listOf(SHOW_ALARMS), harness.screen.sent.map { it.action })
        // The list slides: up to its top, which does not move, then down to its end, which does not move either.
        assertEquals(listOf("Launch", "Slide", "Slide", "Global"), harness.kinds())
        assertEquals(listOf(Direction.UP, Direction.DOWN), harness.screen.actions.filterIsInstance<ScreenAction.Slide>().map { it.direction })
        assertEquals(HOME, harness.screen.current)
        val text = harness.lastRequestText()
        for (line in listOf(
            "alarm · 08:30 · off · every Monday, Tuesday, Wednesday, Thursday and Friday",
            "alarm · 09:00 · off · every Saturday and Sunday",
            "alarm · 22:45 · off · once · label: ",
            "alarm · 22:45 · on · once, today · label: ",
            "4 alarms. Set a missing alarm with set_alarm.",
        )) {
            assertTrue(line, text.contains(line))
        }
    }

    // The live list-alarms runs of 26 and 27 December 2026: the step's result line counted list_alarms' closing sentence as
    // an item ("5 items" over 4 alarms), and the completion audit rejected correct answers for a "missing" alarm (7 of 10
    // replayed samples). The closing sentence is the list's footer, which counts no item.
    @Test
    fun listAlarmsCountsItsAlarmsAndNotItsClosingSentence() = runTest {
        val harness = listing()
        harness.clockScreens(before = "list-two-labels")

        harness.run("which alarms do I have")

        val text = harness.lastRequestText()
        assertTrue(text, "list_alarms → ok (4 items)" in text)
        assertTrue(text, "4 alarms. Set a missing alarm with set_alarm." in text)
    }

    // Review of plan 9B's settle fix: Back from the clock's list shows the window that was in front before the tool, with
    // its window ID, and the step does not wait for it as if a launch had opened it.
    @Test
    fun theWindowThatListAlarmsShowsAgainIsNoLaunchToWaitFor() = runTest {
        val harness = listing()
        harness.clockScreens(before = "list-two-labels")

        harness.run("which alarms do I have")

        assertEquals(HOME, harness.screen.current)
        assertEquals(0L, harness.screen.launchWaitMillis)
    }

    // Review of plan 9A's release candidate: the list's windows overlap as it slides, and a card read in two windows is one
    // alarm, but two alike alarms, unlabelled one-time alarms at 07:00 that are both off, are two. The list's two windows,
    // drawn from list-two-labels' cards at its top and slid by 604 pixels to its end, both show the second one.
    @Test
    fun twoAlikeAlarmsAreTwoAlarmsByTheirPlaceInTheListAcrossItsOverlappingWindows() = runTest {
        val harness = listing()
        harness.clockScreens(before = "list-sevens-top")
        var scrolled = false
        harness.screen.on({ action, _ -> action is ScreenAction.Slide && action.direction == Direction.DOWN && !scrolled }) {
            scrolled = true
            screen("list-sevens-bottom")
        }

        harness.run("which alarms do I have")

        assertTrue(scrolled)
        val text = harness.lastRequestText()
        assertEquals(text, 2, Regex("alarm · 07:00 · off · once").findAll(text).count())
        for (line in listOf("alarm · 08:30 · off", "alarm · 09:00 · off", "alarm · 22:45 · on · once, today", "alarm · 22:45 · off · once", "6 alarms.")) {
            assertTrue(line, text.contains(line))
        }
    }

    // Release 1.2.3's dry meetings-alarms failed 3 of 3 on kestrel-api37 (set_alarm#unread-unplaced): Google Clock's own scroll
    // moves its list by a whole window, so that two windows share no whole card, and by less where it stops at the list's
    // end, so that the window's height, the distance that the read took then, misplaced the window. Kestrel's own snapshots
    // of Google Clock on kestrel-api37b on Friday 25 December 2026, with fourteen weekly alarms "Probe" on Saturdays, its
    // two weekly alarms and a one-time alarm at 20:45 scheduled for tomorrow, the list at its end: each move of the list
    // shows the next window that Google Clock showed after that move, a scroll (page-*) or a slide of half the list
    // (slide-*), up to the list's top and then down to its end, where the list stays as it is.
    @Test
    fun listAlarmsReadsGoogleClocksLongListFromItsEndBySlidesOfHalfTheList() = runTest {
        val harness = listing()
        harness.clock.time = ZonedDateTime.of(2026, 12, 25, 8, 40, 0, 0, ZoneId.of("Europe/Belgrade"))
        fun recorded(name: String) = ScreenJson.decode(checkNotNull(javaClass.getResource("/dev/kestrel/agent/clock/long-list/$name.json")).readText())
        harness.screen.on({ action, _ -> sent(action)?.action == SHOW_ALARMS }) { recorded("end") }
        harness.screen.on({ action, shown -> action == ScreenAction.Global(GlobalKind.BACK) && ScreenTree.frontWindow(shown)?.packageName == GoogleClock.PACKAGE }) { HOME }
        for ((kind, count) in listOf("page" to 3, "slide" to 7)) {
            for (direction in listOf(Direction.UP, Direction.DOWN)) {
                val windows = ArrayDeque((1..count).map { "$kind-${direction.name.lowercase()}-$it" })
                harness.screen.on({ action, _ ->
                    val moved = (action as? ScreenAction.Scroll)?.direction ?: (action as? ScreenAction.Slide)?.direction
                    moved == direction && (if (kind == "page") action is ScreenAction.Scroll else action is ScreenAction.Slide)
                }) { shown -> windows.removeFirstOrNull()?.let(::recorded) ?: shown }
            }
        }

        harness.run("which alarms do I have")

        val text = harness.lastRequestText()
        assertTrue(text, text.contains("17 alarms."))
        assertEquals(text, 14, Regex("alarm · \\d\\d:\\d\\d · on · every Saturday · label: \"Probe\"").findAll(text).count())
        assertTrue(text, text.contains("alarm · 20:45 · on · once, tomorrow\n"))
        assertEquals(HOME, harness.screen.current)
    }

    // Review of plan 9A's release candidate: a pause lets the owner use the phone, so a tool that stopped at the gate leaves
    // the screen as it is, neither Back nor the task's app again, and the next turn observes it.
    @Test
    fun aPauseWhileListAlarmsReadsTheListLeavesTheScreenToTheNextTurn() = runTest {
        val harness = listing()
        harness.clockScreens(before = "list-two-labels")
        // The turn's gate, set_alarm's own, then the list's first read.
        harness.owner.gates += listOf(Gate.GO, Gate.GO, Gate.RESUMED)

        harness.run("which alarms do I have")

        assertEquals(listOf("Launch"), harness.kinds())
        assertEquals(GoogleClock.PACKAGE, ScreenTree.frontWindow(harness.screen.current!!)?.packageName)
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("Kestrel could not read the clock's alarms: the task was paused"))
    }

    @Test
    fun aPauseWhileSetAlarmReadsTheListOrMovesTheAlarmLeavesTheScreenToTheNextTurn() = runTest {
        val read = harness()
        read.clockScreens()
        read.owner.gates += listOf(Gate.GO, Gate.GO, Gate.RESUMED)

        read.run("set an alarm for 10:45 tomorrow called Probe")

        assertEquals(listOf("Launch"), read.kinds())
        assertEquals(GoogleClock.PACKAGE, ScreenTree.frontWindow(read.screen.current!!)?.packageName)
        assertTrue(read.lastRequestText(), read.lastRequestText().contains("Kestrel set nothing: it could not read the clock's alarms first: the task was paused."))

        val moving = harness()
        moving.clockScreens("alarm_card" to "editor")
        // The list's read passes its gate; the move's first step stops at its own.
        moving.owner.gates += listOf(Gate.GO, Gate.GO, Gate.GO, Gate.RESUMED)

        moving.run("set an alarm for 10:45 tomorrow called Probe")

        assertEquals(listOf("Launch", "Launch"), moving.kinds())
        assertEquals(GoogleClock.PACKAGE, ScreenTree.frontWindow(moving.screen.current!!)?.packageName)
        assertTrue(moving.lastRequestText(), moving.lastRequestText().contains("and could not move it to tomorrow on the clock's screen: the task was paused."))
    }

    // An app that Kestrel did not open, in front when the tool would show the task's app again, stays in front.
    @Test
    fun anOwnersAppInFrontAtThePutBackStaysInFront() = runTest {
        val harness = listing()
        harness.clockScreens(before = "list-two-labels")
        val owners = Screens.app("org.telegram.messenger", "Telegram")
        harness.screen.on({ action, _ -> action is ScreenAction.Slide }) { owners }
        harness.screen.inFront = { wanted -> harness.screen.current?.let { ScreenTree.frontWindow(it)?.packageName } == wanted }

        harness.run("which alarms do I have")

        assertEquals(listOf("Launch", "Slide"), harness.kinds())
        assertEquals(owners, harness.screen.current)
    }

    @Test
    fun listAlarmsOfAClockAppWhoseScreenKestrelDoesNotKnowReadsNothingAndSaysSo() = runTest {
        val harness = listing(clock = "com.example.clock")

        harness.run("which alarms do I have")

        assertTrue(harness.screen.launched.isEmpty())
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains(AlarmSchedule.NOT_READABLE))
    }

    @Test
    fun samsungRefusesAnUnreadableListBeforeSendingTheAlarm() = runTest {
        for (h in listOf(
            alone("hour" to 11, "minute" to 0).intentAlone(SAMSUNG),
            alone("hour" to 11, "minute" to 0, "days" to listOf("monday")).intentAlone(SAMSUNG),
        )) {
            h.screen.on({ action, _ -> sent(action)?.action == SHOW_ALARMS }) { samsung("bootstrap-selected") }
            val report = h.run("set the alarm")
            assertEquals(listOf(SHOW_ALARMS), h.screen.sent.map { it.action })
            assertTrue(h.lastRequestText().contains("could not read"))
            // The evaluation's record names why by a fixed word (plan 9C, Task 16).
            assertTrue(dev.kestrel.agent.StepNote.wire(report.path), dev.kestrel.agent.StepNote.wire(report.path).startsWith("set_alarm~failed#no-list"))
        }
    }

    private fun Harness.samsungList(before: ScreenSnapshot, after: ScreenSnapshot = before) {
        var first = true
        screen.on({ action, _ -> sent(action)?.action == SHOW_ALARMS }) {
            if (first) before.also { first = false } else after
        }
        screen.on({ action, _ -> action == ScreenAction.Global(GlobalKind.BACK) }) { HOME }
    }

    // Samsung's list scrolls by its whole height, more than shows below its app bar, so Kestrel slides it by half its height,
    // which leaves whole cards in two windows; Google Clock's list keeps its own scroll (plan 9C, Task 16).
    @Test fun samsungsListIsReadBySlidesOfTheListAndGooglesByItsScroll() = runTest {
        val h = listing(clock = SAMSUNG)
        h.samsungList(UiAutomatorDump.snapshot(samsung("bootstrap-on").change("alarm_list") { it.copy(scrollable = true) }))
        h.run("which alarms do I have")
        val moves = h.screen.actions.filter { it is ScreenAction.Slide || it is ScreenAction.Scroll }
        assertEquals(listOf(Direction.UP, Direction.DOWN), moves.map { (it as ScreenAction.Slide).direction })
        val list = (moves.first() as ScreenAction.Slide).key
        assertTrue(list.contains("alarm_list"))
        assertTrue(h.lastRequestText(), h.lastRequestText().contains("1 alarm."))
    }

    // Release 1.2.3's A71 run: at the list's top, One UI's expanded app bar went on changing after a slide, as its count of
    // the time to the next alarm does each minute, while the list stayed where it was. The list's own window, not the whole
    // screen, says whether a slide moved the list, so the unchanged list is its end and the read is complete.
    @Test fun aSlideThatChangesOnlyTheAppBarHasReachedTheListsEnd() = runTest {
        val h = listing(clock = SAMSUNG)
        val list = UiAutomatorDump.snapshot(samsung("bootstrap-on").change("alarm_list") { it.copy(scrollable = true) })
        val title = list.elements.single { it.viewId == null && it.label == "Alarm" }.key
        h.samsungList(list)
        var slides = 0
        h.screen.on({ action, _ -> action is ScreenAction.Slide }) { shown ->
            slides++
            shown.copy(elements = shown.elements.map { if (it.key == title) it.copy(text = "Alarm in $slides minutes") else it })
        }
        h.run("which alarms do I have")
        assertTrue(h.lastRequestText(), h.lastRequestText().contains("1 alarm."))
        assertEquals(2, slides)
    }

    @Test fun aClippedConflictStopsTheIntentThroughTheProductionReader() = runTest {
        val dump = samsung("list-clipped")
        val hidden = dump.elements.single { it.bounds.isEmpty && ScreenTree.idName(it.viewId) == "alarm_list_item" }
        val label = checkNotNull(hidden.contentDescription).substringBefore(',')
        val h = alone("hour" to 8, "minute" to 0, "label" to label).intentAlone(SAMSUNG)
        h.samsungList(UiAutomatorDump.snapshot(dump))
        h.run("set an alarm")
        assertEquals(listOf(SHOW_ALARMS), h.screen.sent.map { it.action })
        assertTrue(h.lastRequestText(), "incomplete" in h.lastRequestText())
    }

    @Test fun samsungConflictStopsAtTheListAndPutsTheAppBack() = runTest {
        val h = alone("hour" to 8, "minute" to 0, "label" to "Probe").intentAlone(SAMSUNG)
        h.samsungList(samsung("bootstrap-off").change("alarm_list_alarm_name") { it.copy(text = "Probe") })
        h.run("set an alarm")
        assertEquals(listOf(SHOW_ALARMS), h.screen.sent.map { it.action })
        assertTrue(h.lastRequestText().contains("would change it"))
        assertEquals(HOME, h.screen.current)
    }

    @Test fun steeringWhileVerifyingAnAlarmPreservesTheDispatchedIntent() = runTest {
        val h = alone("hour" to 8, "minute" to 0, "label" to "Probe").intentAlone(SAMSUNG)
        val after = UiAutomatorDump.snapshot(samsung("bootstrap-on").change("alarm_list") { it.copy(scrollable = true) })
        h.samsungList(samsung("bootstrap-off"), after)
        h.screen.beforeAct = { if (it is ScreenAction.Slide) h.goal.steering += Steer("No more changes", SteerChannel.SPOKEN) }

        val report = h.run("Set an alarm")

        assertEquals(1, h.screen.sent.count { it.action == intent.action })
        assertEquals(listOf("tried to set an alarm for 08:00, but I couldn't check it"), report.ledger)
        assertEquals(AlarmSchedule.UNVERIFIED, report.path.first().cause)
        assertTrue("after the intent" in h.lastRequestText() && "No more changes" in h.lastRequestText())
    }

    @Test fun steeringWhileCheckingASavedDateCannotClaimThatTheMoveFailed() = runTest {
        val h = samsungMove()
        val after = UiAutomatorDump.snapshot(samsung("bootstrap-on").change("alarm_list") { it.copy(scrollable = true) })
        var saved = false
        h.screen.beforeAct = { action ->
            if (isSave(action, h.screen.current)) saved = true
            if (saved && action is ScreenAction.Slide) h.goal.steering += Steer("Leave it", SteerChannel.TYPED)
        }
        h.screen.onSnapshot = { if (saved) h.screen.current = after }

        val report = h.run("Set an alarm for January 5")

        assertTrue(saved && "Leave it" in h.lastRequestText())
        assertEquals(AlarmSchedule.UNVERIFIED, report.path.first().cause)
        assertTrue("after Save" in h.lastRequestText() && "could not move" !in h.lastRequestText())
        assertEquals(listOf("tried to set an alarm for 08:00, but I couldn't check it"), report.ledger)
    }

    @Test fun samsungVerifiesAnIntentByReadingTheResultAndRejectsAnUnchangedInventory() = runTest {
        val before = samsung("bootstrap-off")
        val after = samsung("same-time")
        for (unchanged in listOf(true, false)) {
            val finish = call("finish", null, null, null, "summary" to "Set.", "evidence" to listOf(mapOf("step" to 1)))
            val h = alone("hour" to 8, "minute" to 0, "label" to "Probe", then = listOf(finish, stop)).intentAlone(SAMSUNG)
            var first = true
            val added = after.change("alarm_list_alarm_name") {
                it.copy(text = if (first) "Other".also { first = false } else "Probe")
            }
            val existing = samsung("bootstrap-on").change("alarm_list_alarm_name") { it.copy(text = "Other") }
            h.samsungList(if (unchanged) before else existing, if (unchanged) before else added)
            val report = h.run("set an alarm")
            assertEquals(listOf(SHOW_ALARMS, intent.action, SHOW_ALARMS), h.screen.sent.map { it.action })
            assertEquals(unchanged, h.lastRequestText().contains("could not verify"))
            // Only an alarm that the clock's list shows is evidence and stands in the report as set (spec 11.8 and 14.5).
            assertEquals(if (unchanged) EndReason.FAILED_BY_MODEL else EndReason.FINISHED, report.end)
            assertEquals(listOf(if (unchanged) "tried to set an alarm for 08:00, but I couldn't check it" else "set an alarm for 08:00"), report.ledger)
            assertEquals(HOME, h.screen.current)
        }
    }

    @Test fun aSamsungClockWithFiftyCardsDoesNotReceiveTheIntent() = runTest {
        val source = samsung("bootstrap-on")
        val row = source.elements.indexOfFirst { ScreenTree.idName(it.viewId) == "alarm_list_cardView" }
        val children = source.elements.indices.filter { it == row || row in ScreenTree.ancestors(source, it) }
        val list = source.elements.toMutableList()
        repeat(49) { number ->
            val shift = list.size - row
            for (index in children) {
                val node = source.elements[index]
                val bounds = node.bounds.copy(top = 1600 + number * 10, bottom = 1605 + number * 10)
                list += node.copy(key = "row-$number-$index", parent = node.parent?.let { if (it in children) it + shift else it }, bounds = bounds)
            }
        }
        val h = alone("hour" to 9, "minute" to 0).intentAlone(SAMSUNG)
        h.samsungList(source.copy(elements = list))
        h.run("set an alarm")
        assertEquals(listOf(SHOW_ALARMS), h.screen.sent.map { it.action })
        assertTrue(h.lastRequestText().contains("already holds 50 alarms"))
    }

    @Test
    fun aClockThatCannotReadDoesNotOpenTheList() = runTest {
        val h = listing("com.example.clock")
        h.run("list my alarms")
        assertTrue(h.screen.sent.isEmpty())
        assertTrue(h.lastRequestText().contains(AlarmSchedule.NOT_READABLE))
    }

    @Test fun samsungListsEachAlarmAndReturnsToTheOriginalApp() = runTest {
        val h = listing(SAMSUNG)
        h.screen.on({ action, _ -> sent(action)?.action == SHOW_ALARMS }) { samsung("same-time") }
        h.screen.on({ action, _ -> action == ScreenAction.Global(GlobalKind.BACK) }) { HOME }
        h.run("list alarms")
        assertEquals(listOf(SHOW_ALARMS), h.screen.sent.map { it.action })
        assertEquals(HOME, h.screen.current)
        assertEquals(2, Regex("alarm · 08:00 · on").findAll(h.lastRequestText()).count())
        assertTrue(h.lastRequestText().contains("2 alarms. Set a missing alarm with set_alarm."))
    }

    @Test fun aPauseOnTheSamsungListMakesNoFurtherPress() = runTest {
        val h = listing(SAMSUNG)
        h.screen.on({ action, _ -> sent(action)?.action == SHOW_ALARMS }) { samsung("weekly") }
        h.owner.gates += listOf(Gate.GO, Gate.GO, Gate.RESUMED)
        h.run("list alarms")
        assertEquals(listOf("Launch"), h.kinds())
        assertTrue(h.lastRequestText().contains("the task was paused"))
    }

    @Test
    fun anUnregisteredClockStillReceivesAWeeklyIntent() = runTest {
        val h = alone("hour" to 11, "minute" to 0, "days" to listOf("monday")).intentAlone("com.example.clock")
        h.run("set an alarm every Monday")
        assertEquals(listOf(intent.action), h.screen.sent.map { it.action })
    }

    @Test
    fun anotherListHandlerIsNotEvidenceForTheAlarmIntent() = runTest {
        val h = harness()
        h.screen.installed += "com.example.clock"
        h.screen.resolver = { if (it.action == SHOW_ALARMS) "com.example.clock" else GoogleClock.PACKAGE }
        h.run("set the alarm")
        assertTrue(h.screen.sent.isEmpty())
        assertTrue(h.lastRequestText(), h.lastRequestText().contains("different clock"))
    }

    private fun cutList(): ScreenSnapshot = screen("list-before").let { list ->
        list.copy(elements = list.elements.map { if (ScreenTree.idName(it.viewId) == "onoff") it.copy(viewId = null) else it })
    }

    @Test
    fun anUnreadSwitchMakesTheListIncompleteRatherThanEmpty() = runTest {
        val h = listing()
        h.screen.onOpen(cutList())
        h.run("list alarms")
        assertTrue(h.lastRequestText(), h.lastRequestText().contains("incomplete") && h.lastRequestText().contains("switch"))
    }

    @Test
    fun anUnreadCardStopsTheIntent() = runTest {
        val h = harness()
        h.screen.onOpen(cutList())
        h.run("set an alarm")
        assertEquals(listOf(SHOW_ALARMS), h.screen.sent.map { it.action })
        assertTrue(h.lastRequestText().contains("incomplete"))
    }

    @Test
    fun anUnknownScreenExplainsWhyTheListIsIncomplete() = runTest {
        val h = listing()
        h.clockScreens(before = "editor")
        h.run("list alarms")
        assertTrue(h.lastRequestText(), h.lastRequestText().contains("incomplete") && h.lastRequestText().contains("did not show"))
    }

    @Test
    fun aFailedSlideCannotProveAnEndOfTheList() = runTest {
        val h = listing()
        h.clockScreens(before = "list-two-labels")
        h.screen.outcome = { ActionOutcome(done = it !is ScreenAction.Slide, method = "fake") }
        h.run("list alarms")
        assertTrue(h.lastRequestText(), h.lastRequestText().contains("incomplete") && h.lastRequestText().contains("alarm list"))
    }

    @Test
    fun aNewCardWithAnotherCardChangedIsNotPressed() = runTest {
        val h = harness()
        h.clockScreens(before = "list-evening", after = "list-today")
        h.run("set an alarm")
        assertTrue("Tap" !in h.kinds())
        assertTrue(h.lastRequestText(), h.lastRequestText().contains("inventory"))
    }

    @Test
    fun noNewCardStopsBeforeAnyPress() = runTest {
        val h = harness()
        h.clockScreens(after = "list-before")
        h.run("set an alarm")
        assertTrue("Tap" !in h.kinds())
        assertTrue(h.lastRequestText(), h.lastRequestText().contains("inventory"))
    }

    @Test
    fun anAlarmAlreadyOnTheRequestedDayPreventsTheIntent() = runTest {
        val h = harness()
        h.clockScreens(before = "list-tomorrow")
        h.run("set an alarm")
        assertEquals(listOf(SHOW_ALARMS), h.screen.sent.map { it.action })
        assertTrue(h.lastRequestText().contains("Kestrel set nothing"))
    }

    private fun Harness.afterSave(next: ScreenSnapshot) {
        screen.on({ action, shown ->
            val key = (action as? ScreenAction.Tap)?.key
            key != null && ScreenTree.idName(shown.element(key)?.viewId) == "save_button"
        }) { next }
        clockScreens("alarm_card" to "editor-scheduled")
    }

    @Test
    fun aChangedOtherCardAfterSaveIsNeverSuccess() = runTest {
        val h = harness()
        val saved = screen("list-tomorrow")
        val other = saved.elements.first { ScreenTree.idName(it.viewId) == "onoff" }
        h.afterSave(saved.copy(elements = saved.elements.map { if (it === other) it.copy(checked = !it.checked) else it }))
        h.run("set an alarm")
        assertTrue(h.lastRequestText(), h.lastRequestText().contains("inventory"))
        assertTrue(!h.lastRequestText().contains("the clock's alarm list shows it there"))
        assertTrue(h.lastRequestText().contains("could not verify"))
        assertTrue(!h.lastRequestText().contains("rings once, today"))
    }

    @Test
    fun aSaveWithoutTheRequestedAlarmDoesNotPressTheCardAgain() = runTest {
        val h = harness()
        h.afterSave(screen("list-today"))
        h.run("set an alarm")
        assertEquals(2, h.kinds().count { it == "Tap" })
        assertTrue(h.lastRequestText(), h.lastRequestText().contains("inventory"))
    }

    @Test fun pauseAfterBackLeavesTheDiscardDialogUntouched() = runTest {
        val h = samsungMove(repeatEditor = true, pauseAfterBack = true)
        h.run("set an alarm for January 5")
        assertEquals(listOf(ScreenAction.Global(GlobalKind.BACK)), h.screen.actions.dropWhile { it !is ScreenAction.Global })
        assertTrue(h.lastRequestText(), "the task was paused" in h.lastRequestText())
    }

    @Test fun pauseBeforeReturnLeavesTheOwnersNewAppInFront() = runTest {
        val h = listing(SAMSUNG)
        h.screen.installed += "com.android.launcher3"
        h.screen.on({ action, _ -> sent(action)?.action == SHOW_ALARMS }) { samsung("weekly") }
        h.screen.on({ action, _ -> action == ScreenAction.Global(GlobalKind.BACK) }) {
            h.owner.gates += Gate.RESUMED
            Screens.app("other.app", "Other")
        }
        h.run("list my alarms")
        assertEquals(listOf("Launch", "Global"), h.kinds())
        assertTrue(h.lastRequestText(), "the task was paused" in h.lastRequestText())
    }

    private fun samsungMove(repeatEditor: Boolean = false, pauseAfterBack: Boolean = false): Harness {
        val request = call("set_alarm", null, null, null, "hour" to 8, "minute" to 0, "label" to "Probe", "date" to "2055-01-05")
        val h = harness(clock = SAMSUNG, calls = listOf(request, stop))
        h.clock.time = ZonedDateTime.of(2054, 12, 19, 7, 0, 0, 0, ZoneId.of("Europe/Belgrade"))
        fun shown(name: String) = samsung(name)
            .change("alarm_list_alarm_name") { it.copy(text = "Probe") }.change("alarm_name") { it.copy(text = "Probe") }
        val first = shown("launched-today")
        val empty = first.copy(elements = first.elements.takeWhile { ScreenTree.idName(it.viewId) != "alarm_list_cardView" })
            .change("menu_alarm_add") { it.copy(text = "No alarms") }
        h.screen.on({ action, _ -> sent(action)?.action == SHOW_ALARMS }) { empty }
        h.screen.onOpen(first)
        h.screen.on({ action, _ -> action == ScreenAction.Global(GlobalKind.BACK) }) {
            if (pauseAfterBack) {
                h.owner.gates += Gate.RESUMED
                samsung("discard")
            } else {
                HOME
            }
        }
        for ((id, next) in listOf(
            "alarm_list_cardView" to "editor", "alarm_datepicker" to "picker",
            "sesl_date_picker_calendar_header_next_button" to "picker-next", "Tuesday, January 5, 2055" to "picker-chosen",
            "button1" to if (repeatEditor) "editor" else "dated-editor", "menu_done" to "dated",
        )) {
            h.screen.on({ action, current ->
                val key = (action as? ScreenAction.Tap)?.key ?: (action as? ScreenAction.TapCell)?.key
                val element = key?.let(current::element)
                // A node click on the virtual day goes to the whole clickable calendar grid instead; only a cell's tap presses it.
                element != null && (element.clickable || action is ScreenAction.TapCell) &&
                    (ScreenTree.idName(element.viewId) ?: element.contentDescription) == id
            }) { shown(next) }
        }
        return h
    }

    @Test fun aSamsungMoveUsesOnlyVerifiedPressesAndReturnsHomeAfterSave() = runTest {
        val h = samsungMove()
        h.run("set an alarm for January 5")
        assertEquals(listOf(SHOW_ALARMS, intent.action), h.screen.sent.map { it.action })
        val taps = h.screen.actions.filterIsInstance<ScreenAction.Tap>()
        assertEquals(5, taps.size)
        assertTrue(taps.all { it.press == Press.VERIFIED })
        assertEquals(1, h.screen.actions.filterIsInstance<ScreenAction.TapCell>().size)
        assertEquals(HOME, h.screen.current)
        assertTrue(h.lastRequestText(), h.lastRequestText().contains("the clock's alarm list shows it there"))
    }

    @Test fun aPausedSamsungMoveNeverPressesSaveOrBack() = runTest {
        val h = samsungMove()
        h.owner.gates += listOf(Gate.GO, Gate.GO, Gate.GO, Gate.RESUMED)
        h.run("set an alarm for January 5")
        assertEquals(listOf("Launch", "Launch"), h.kinds())
        assertTrue(h.lastRequestText().contains("the task was paused"))
    }

    @Test fun anEditorThatKeepsItsOldDateDoesNotReopenThePickerInALoop() = runTest {
        val h = samsungMove(repeatEditor = true)
        h.run("set an alarm for January 5")
        assertEquals(4, h.screen.actions.filterIsInstance<ScreenAction.Tap>().size)
        assertEquals(1, h.screen.actions.filterIsInstance<ScreenAction.TapCell>().size)
        assertTrue(h.lastRequestText().contains("did not change"))
    }

    // An evaluation's clock policy that lets the move run until [ended] says that its run was revoked or its grant ended.
    private class MovePolicy : EvaluationClockPolicy {
        var ended = false

        override suspend fun authorize(plan: AlarmIdentity): String? = "id".takeUnless { ended }
        override suspend fun activeRun() = "test"
        override suspend fun dispatch(run: String, operation: String?, intent: IntentSpec, send: suspend () -> ActionOutcome): ActionOutcome? =
            if (ended) null else send()
        override suspend fun advance(id: String, state: OperationState) = !ended
        override suspend fun moving(id: String) = !ended
        override suspend fun press(id: String, act: suspend (allows: () -> Boolean) -> ActionOutcome): ActionOutcome? =
            if (ended) null else act { !ended }
    }

    private fun isSave(action: ScreenAction, shown: ScreenSnapshot?): Boolean {
        val element = (action as? ScreenAction.Tap)?.key?.let { shown?.element(it) } ?: return false
        return ScreenTree.idName(element.viewId) == "menu_done"
    }

    // The review of round 5: the policy decides an editor's press at the press itself, after the screen's waits, such as
    // the wait for the confirmation card to close. A revocation or the end of the grant while Save waits there leaves
    // Save unpressed, so that the restore that follows the revocation reads the clock as no later press changes it.
    @Test fun aGrantThatEndsWhileSaveWaitsLeavesSaveUnpressed() = runTest {
        val h = samsungMove()
        val policy = MovePolicy()
        h.clockPolicy = policy
        val saves = mutableListOf<ScreenAction>()
        h.screen.beforeAct = { action ->
            if (isSave(action, h.screen.current)) {
                policy.ended = true
                saves += action
            }
        }
        h.run("set an alarm for January 5")
        assertEquals(1, saves.size)
        assertTrue(h.screen.actions.toString(), saves.none { it in h.screen.actions })
        assertTrue(h.lastRequestText(), "the clock's alarm list shows it there" !in h.lastRequestText())
    }

    private companion object {
        const val SAMSUNG = "com.sec.android.app.clockpackage"
        const val SHOW_ALARMS = "android.intent.action.SHOW_ALARMS"
        val HOME: ScreenSnapshot = Screens.app("com.android.launcher3", "Home")
    }
}
