package dev.kestrel.agent.loop

import dev.kestrel.agent.Screens
import dev.kestrel.agent.loop.clock.ClockAlarm
import dev.kestrel.agent.loop.clock.ClockCard
import dev.kestrel.agent.loop.clock.ClockStep
import dev.kestrel.agent.loop.clock.ClockText
import dev.kestrel.agent.loop.clock.ClockWords
import dev.kestrel.agent.loop.clock.GoogleClock
import dev.kestrel.agent.port.Direction
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.UiAutomatorDump
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/**
 * Google Clock 9.3's screens for an alarm's date (plan 9A), as uiautomator recorded them on kestrel-api37b on Wednesday 16
 * December 2026 at 10:13, with a one-time alarm "Probe" at 10:45 that its intent set for today.
 */
class GoogleClockTest {
    private val today = LocalDate.of(2026, 12, 16)
    private val tomorrow = ClockAlarm(LocalTime.of(10, 45), "Probe", today.plusDays(1), next = today, today = today)

    private fun screen(name: String): ScreenSnapshot = UiAutomatorDump.read("/dev/kestrel/agent/clock/$name.xml")

    private fun pressed(step: ClockStep): String {
        assertTrue("$step", step is ClockStep.Press)
        val element = (step as ClockStep.Press).element
        return ScreenTree.idName(element.viewId) ?: element.contentDescription.orEmpty()
    }

    @Test
    fun theMoveGoesFromTheAlarmsCardThroughScheduleAlarmAndItsCalendarToSave() {
        assertEquals("alarm_card", pressed(GoogleClock.step(screen("list-today"), tomorrow)))
        assertEquals("schedule_alarm_action", pressed(GoogleClock.step(screen("editor"), tomorrow)))
        assertEquals("Thursday, December 17", pressed(GoogleClock.step(screen("calendar"), tomorrow)))
        assertEquals("confirm_button", pressed(GoogleClock.step(screen("calendar-picked"), tomorrow)))
        assertEquals("save_button", pressed(GoogleClock.step(screen("editor-scheduled"), tomorrow)))
        assertTrue(GoogleClock.step(screen("list-tomorrow"), tomorrow) is ClockStep.Moved)
    }

    @Test
    fun theCardThatIsPressedIsTheAlarmOfTheIntentByItsTimeLabelAndNextDay() {
        val card = GoogleClock.step(screen("list-today"), tomorrow) as ClockStep.Press
        assertTrue(card.element.contentDescription.orEmpty().startsWith("Alarm Probe. Today 10:45"))
        // Another label, or an alarm that does not ring today, is no card of this alarm, and the list shows the alarm's time.
        assertEquals(ClockStep.Lost(ClockWords.NOT_LISTED), GoogleClock.step(screen("list-today"), tomorrow.copy(label = "Gym")))
        assertEquals(ClockStep.Lost(ClockWords.NOT_LISTED), GoogleClock.step(screen("list-today"), tomorrow.copy(label = null)))
        assertEquals(ClockStep.Lost(ClockWords.NOT_LISTED), GoogleClock.step(screen("list-today"), tomorrow.copy(next = today.plusDays(1), date = today.plusDays(2))))
    }

    @Test
    fun aCardScheduledForTheDateEndsTheMoveAndOneForAnotherDateIsNotTheAlarm() {
        val eighteenth = tomorrow.copy(date = LocalDate.of(2026, 12, 18))
        assertTrue(GoogleClock.step(screen("list-december-18"), eighteenth) is ClockStep.Moved)
        assertEquals(ClockStep.Lost(ClockWords.NOT_LISTED), GoogleClock.step(screen("list-december-18"), tomorrow))
        assertEquals(ClockStep.Lost(ClockWords.NOT_LISTED), GoogleClock.step(screen("list-tomorrow"), eighteenth))
    }

    @Test
    fun anEditorScheduledForAnotherDateIsEditedAndOneOfAnotherAlarmStopsTheMove() {
        assertEquals("schedule_alarm_details", pressed(GoogleClock.step(screen("editor-december-18"), tomorrow)))
        assertEquals("save_button", pressed(GoogleClock.step(screen("editor-december-18"), tomorrow.copy(date = LocalDate.of(2026, 12, 18)))))
        assertEquals(ClockStep.Lost(GoogleClock.OTHER_ALARM), GoogleClock.step(screen("editor"), tomorrow.copy(time = LocalTime.of(11, 0))))
        assertEquals(ClockStep.Lost(GoogleClock.OTHER_ALARM), GoogleClock.step(screen("editor"), tomorrow.copy(label = "Gym")))
    }

    @Test
    fun theCalendarTurnsToTheDatesMonthAndRefusesADayThatItDoesNotOffer() {
        val january = tomorrow.copy(date = LocalDate.of(2027, 1, 5))
        assertEquals("month_navigation_next", pressed(GoogleClock.step(screen("calendar"), january)))
        // Its days before today are not enabled.
        assertEquals(ClockStep.Lost(GoogleClock.NO_DAY), GoogleClock.step(screen("calendar"), tomorrow.copy(date = LocalDate.of(2026, 12, 15))))
        // A picked date that is not the alarm's is picked again.
        assertEquals("Friday, December 18", pressed(GoogleClock.step(screen("calendar-picked"), tomorrow.copy(date = LocalDate.of(2026, 12, 18)))))
    }

    @Test
    fun theListScrollsTowardsTheAlarmsTimeWhileItsCardIsNotShown() {
        val evening = tomorrow.copy(time = LocalTime.of(15, 55))
        val scroll = GoogleClock.step(screen("list-long"), evening)
        assertTrue("$scroll", scroll is ClockStep.Scroll && scroll.direction == Direction.DOWN && scroll.list.scrollable)
        val early = GoogleClock.step(screen("list-long"), tomorrow.copy(time = LocalTime.of(4, 30)))
        assertTrue("$early", early is ClockStep.Scroll && early.direction == Direction.UP)
    }

    // The lists below were recorded at 17:40 on the same day, with one-time alarms at 22:45 beside Google Clock's two weekly
    // alarms: "list-evening" with "Probe" on, "list-probe-off" with it off, "list-two-labels" with "ProbeB" on and "Probe"
    // off, and "list-alike" with two alarms "Probe" on.
    private val evening = tomorrow.copy(time = LocalTime.of(22, 45))

    @Test
    fun theAlarmListReadsEachCardsTimeLabelDaysAndSwitch() {
        assertEquals(
            listOf(
                ClockCard(LocalTime.of(8, 30), label = null, days = WEEKDAYS, on = false),
                ClockCard(LocalTime.of(9, 0), label = null, days = setOf(DayOfWeek.SUNDAY, DayOfWeek.SATURDAY), on = false),
                ClockCard(LocalTime.of(22, 45), label = "ProbeB", days = emptySet(), on = true, rings = TODAY),
                ClockCard(LocalTime.of(22, 45), label = "Probe", days = emptySet(), on = false),
            ),
            GoogleClock.alarms(screen("list-two-labels"), TODAY),
        )
        assertEquals(null, GoogleClock.alarms(screen("editor"), TODAY))
        assertEquals(null, GoogleClock.alarms(Screens.app("com.android.launcher3", "Home"), TODAY))
    }

    // Android's alarm intent takes the first alarm of its time and its days, and of its label when it has one, as its own
    // (AOSP DeskClock's HandleApiCalls.setSelectionFromIntent): without days, it means a one-time alarm.
    @Test
    fun theAlarmsThatTheIntentWouldTakeAreThoseOfItsTimeDaysAndLabelOnOrOff() {
        fun alike(name: String, time: LocalTime, label: String?, days: Set<DayOfWeek> = emptySet()) =
            GoogleClock.alike(GoogleClock.alarms(screen(name), TODAY)!!, time, label, days)
        val evening = LocalTime.of(22, 45)
        val morning = LocalTime.of(8, 30)

        assertEquals(listOf(ClockCard(evening, "Probe", days = emptySet(), on = true, rings = TODAY)), alike("list-evening", evening, "Probe"))
        assertEquals(listOf(ClockCard(evening, "Probe", days = emptySet(), on = false)), alike("list-probe-off", evening, "Probe"))
        assertEquals(emptyList<ClockCard>(), alike("list-two-labels", evening, "Gym"))
        assertEquals(2, alike("list-two-labels", evening, null).size)
        assertEquals(emptyList<ClockCard>(), alike("list-two-labels", morning, null))
        assertEquals(emptyList<ClockCard>(), alike("list-before", evening, "Probe"))
        // A weekly alarm is taken by an intent of its very days only, and a one-time intent takes no weekly alarm.
        assertEquals(listOf(ClockCard(morning, null, days = WEEKDAYS, on = false)), alike("list-before", morning, null, WEEKDAYS))
        assertEquals(emptyList<ClockCard>(), alike("list-before", morning, null, WEEKDAYS - DayOfWeek.FRIDAY))
        assertEquals(emptyList<ClockCard>(), alike("list-before", morning, "Gym", WEEKDAYS))
        assertEquals(1, alike("list-long", LocalTime.of(5, 0), "Fx", setOf(DayOfWeek.THURSDAY)).size)
    }

    // A weekly card whose days Kestrel cannot read may be the one that the intent of any days takes.
    @Test
    fun aWeeklyCardWhoseDaysCannotBeReadIsAlikeForAWeeklyIntentOfItsTimeOnly() {
        val unread = ClockCard(LocalTime.of(8, 30), null, days = null, on = false)

        assertEquals(listOf(unread), GoogleClock.alike(listOf(unread), LocalTime.of(8, 30), null, setOf(DayOfWeek.MONDAY)))
        assertEquals(emptyList<ClockCard>(), GoogleClock.alike(listOf(unread), LocalTime.of(8, 30), null, emptySet()))
    }

    @Test
    fun theMoveNeverPressesACardThatWasInTheListBeforeTheIntent() {
        assertEquals("alarm_card", pressed(GoogleClock.step(screen("list-evening"), evening)))
        val before = ClockCard(LocalTime.of(22, 45), "Probe", days = emptySet(), on = false)
        assertEquals(ClockStep.Lost(GoogleClock.EXISTED), GoogleClock.step(screen("list-evening"), evening.copy(existed = listOf(before))))
        // A weekly alarm of that time and label is no card that the intent takes.
        assertEquals("alarm_card", pressed(GoogleClock.step(screen("list-evening"), evening.copy(existed = listOf(before.copy(days = setOf(DayOfWeek.MONDAY)))))))
    }

    @Test
    fun twoCardsOfTheAlarmThatLookAlikeStopTheMove() {
        assertEquals(ClockStep.Lost(ClockWords.ALIKE), GoogleClock.step(screen("list-alike"), evening))
    }

    @Test
    fun anotherAppInFrontStopsTheMove() {
        assertEquals(ClockStep.Lost(GoogleClock.NOT_IN_FRONT), GoogleClock.step(Screens.app("com.android.launcher3", "Home"), tomorrow))
    }

    @Test
    fun aScheduledDayIsReadAsTheEditorAndTheCardWriteIt() {
        assertEquals(today.plusDays(1), GoogleClock.scheduledFor("Scheduled for tomorrow", today))
        assertEquals(LocalDate.of(2026, 12, 18), GoogleClock.scheduledFor("Scheduled for Fri, Dec 18", today))
        assertEquals(LocalDate.of(2026, 12, 18), GoogleClock.scheduledFor("Scheduled for December 18", today))
        // Without its year, a day before today is next year's.
        assertEquals(LocalDate.of(2027, 1, 5), GoogleClock.scheduledFor("Scheduled for January 5", today))
        assertEquals(LocalDate.of(2027, 12, 18), GoogleClock.scheduledFor("Scheduled for December 18, 2027", today))
        assertEquals(null, GoogleClock.scheduledFor("Upcoming alarm", today))
        assertEquals(LocalTime.of(15, 55), ClockText.time("3:55 PM"))
        assertEquals(LocalTime.of(15, 55), ClockText.time("15:55"))
        assertEquals(LocalTime.of(0, 5), ClockText.time("12:05 AM"))
    }

    // A weekly card names its days for TalkBack as Google Clock 9.3 says them; any other words are days that Kestrel cannot read.
    @Test
    fun aWeeklyCardsDaysAreReadFromTheirSpokenNames() {
        assertEquals(WEEKDAYS, GoogleClock.days("Monday to Friday"))
        assertEquals(setOf(DayOfWeek.SUNDAY, DayOfWeek.SATURDAY), GoogleClock.days("Sunday, Saturday"))
        assertEquals(setOf(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY, DayOfWeek.WEDNESDAY), GoogleClock.days("Wednesday, Friday to Sunday"))
        assertEquals(setOf(DayOfWeek.THURSDAY), GoogleClock.days("Thursday"))
        assertEquals(null, GoogleClock.days("Mon-Fri"))
        assertEquals(null, GoogleClock.days(""))
    }

    private companion object {
        // The day on which the list screens were recorded, at 17:40 for the alarms at 22:45.
        val TODAY: LocalDate = LocalDate.of(2026, 12, 16)
        val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
    }
}
