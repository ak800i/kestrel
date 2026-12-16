package dev.kestrel.agent

import dev.kestrel.agent.loop.GoogleClock
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.UiAutomatorDump
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * set_alarm with the owner's day (plan 9A, the alarm's date): Android's alarm intent has no date, so "10:45 tomorrow" at
 * 10:13 is set through the intent with Google Clock's screen shown and moved to tomorrow there, and the result says when it
 * rings. The screens are Google Clock 9.3's, as uiautomator recorded them on kestrel-api37b at that time.
 */
class AlarmDateTest {
    private val stop = call("fail", null, null, null, "reason" to "Stop.")
    private val tomorrow = call("set_alarm", null, null, null, "hour" to 10, "minute" to 45, "label" to "Probe", "date" to "tomorrow")
    private val intent = IntentSpec("android.intent.action.SET_ALARM")

    private fun screen(name: String): ScreenSnapshot = UiAutomatorDump.read("/dev/kestrel/agent/clock/$name.xml")

    private fun harness(clock: String = GoogleClock.PACKAGE): Harness = Harness(Screens.app("com.android.launcher3", "Home"), listOf(tomorrow, stop)).apply {
        this.clock.time = ZonedDateTime.of(2026, 12, 16, 10, 13, 30, 0, ZoneId.of("Europe/Belgrade"))
        screen.resolver = { clock }
        screen.installed = screen.installed + clock
        data.answer("set_alarm", DataResult.Opens(intent, "Kestrel asked the clock app to set an alarm for 10:45 that rings once, today.", front = true))
    }

    // Each press on Google Clock's screen shows the next recorded screen.
    private fun Harness.clockScreens(vararg steps: Pair<String, String>) {
        screen.onOpen(screen("list-today"))
        for ((pressed, next) in steps) {
            screen.on({ action, shown ->
                val element = (action as? ScreenAction.Tap)?.key?.let(shown::element)
                element != null && (ScreenTree.idName(element.viewId) ?: element.contentDescription) == pressed
            }) { screen(next) }
        }
    }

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
        assertEquals(1, harness.screen.launched.size)
        assertEquals(6, harness.screen.actions.size)
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("Kestrel set an alarm for 10:45 that rings once, tomorrow; the clock's alarm list shows it there."))
    }

    @Test
    fun aMoveThatStopsSaysThatTheAlarmRingsTodayAndWhy() = runTest {
        val harness = harness()
        // The calendar does not answer the date's press.
        harness.clockScreens("alarm_card" to "editor", "schedule_alarm_action" to "calendar")

        harness.run("set an alarm for 10:45 tomorrow called Probe")

        val text = harness.lastRequestText()
        assertTrue(
            text,
            text.contains(
                "Kestrel set an alarm for 10:45 that rings once, today, and could not move it to tomorrow on the clock's screen: the clock's screen did not change. " +
                    "Ask the owner whether to keep it.",
            ),
        )
    }

    @Test
    fun aClockAppWhoseScreenKestrelDoesNotKnowSetsNothingAndSaysSo() = runTest {
        val harness = harness(clock = "com.sec.android.app.clockpackage")

        harness.run("set an alarm for 10:45 tomorrow called Probe")

        assertTrue(harness.screen.launched.isEmpty())
        val text = harness.lastRequestText()
        assertTrue(
            text,
            text.contains("Kestrel set nothing: this clock app sets an alarm that rings once only for its next time, 10:45 today, not tomorrow. Ask the owner whether he wants it today instead."),
        )
    }

    @Test
    fun tomorrowAtATimeThatHasPassedTodayIsTheIntentsAlone() = runTest {
        val harness = Harness(
            Screens.app("com.android.launcher3", "Home"),
            listOf(call("set_alarm", null, null, null, "hour" to 8, "minute" to 50, "date" to "tomorrow"), stop),
        ).apply {
            clock.time = ZonedDateTime.of(2026, 12, 16, 10, 13, 30, 0, ZoneId.of("Europe/Belgrade"))
            screen.resolver = { GoogleClock.PACKAGE }
            screen.installed = screen.installed + GoogleClock.PACKAGE
            data.answer("set_alarm", DataResult.Opens(intent, "Kestrel asked the clock app to set an alarm for 08:50 that rings once, tomorrow.", front = false))
        }

        harness.run("set an alarm for 8:50 tomorrow")

        assertEquals(listOf(false), harness.data.alarmShowsClock)
        assertEquals(1, harness.screen.actions.size)
        assertTrue(harness.lastRequestText(), harness.lastRequestText().contains("Kestrel asked the clock app to set an alarm for 08:50 that rings once, tomorrow."))
    }
}
