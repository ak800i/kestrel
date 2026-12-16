package dev.kestrel.agent.tools

import dev.kestrel.agent.port.AlarmDay
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * set_alarm's plan (plan 9A, the alarm's date): Android's alarm intent sets a one-time alarm for its next time, so a date
 * on a later day than that is the clock screen's, and a day whose time has passed sets nothing.
 */
class AlarmPlanTest {
    // Wednesday 16 December 2026, 10:13:30 on the phone.
    private val now = LocalDateTime.of(2026, 12, 16, 10, 13, 30)
    private val today = now.toLocalDate()

    private fun plan(hour: Int, minute: Int, date: String? = null, days: List<DayOfWeek> = emptyList()) =
        AlarmPlan.of(AgentCall.SetAlarm(hour, minute, null, days, date), now)

    @Test
    fun tomorrowAtATimeStillAheadTodayIsTheClockScreensAndOtherwiseTheIntents() {
        assertEquals(AlarmPlan.OnDate(today.plusDays(1), next = today), plan(10, 45, "tomorrow"))
        assertEquals(AlarmPlan.Intent(today.plusDays(1)), plan(8, 50, "tomorrow"))
        // The minute that the clock shows has begun, so its next time is tomorrow.
        assertEquals(AlarmPlan.Intent(today.plusDays(1)), plan(10, 13, "tomorrow"))
        assertEquals(AlarmPlan.OnDate(LocalDate.of(2026, 12, 20), next = today), plan(10, 45, "2026-12-20"))
        assertEquals(AlarmPlan.OnDate(LocalDate.of(2026, 12, 20), next = today.plusDays(1)), plan(8, 50, "2026-12-20"))
    }

    @Test
    fun withoutADateTheAlarmRingsAtItsNextTimeAndWithDaysEveryWeek() {
        assertEquals(AlarmPlan.Intent(today), plan(10, 45))
        assertEquals(AlarmPlan.Intent(today.plusDays(1)), plan(8, 50))
        assertEquals(AlarmPlan.Intent(today), plan(10, 45, "today"))
        assertEquals(AlarmPlan.Intent(null), plan(10, 45, days = listOf(DayOfWeek.THURSDAY)))
    }

    @Test
    fun aDayWhoseTimeHasPassedSetsNothing() {
        assertEquals(AlarmPlan.Passed(today), plan(8, 50, "today"))
        assertEquals(AlarmPlan.Passed(LocalDate.of(2026, 12, 15)), plan(10, 45, "2026-12-15"))
        val call = AgentCall.SetAlarm(8, 50, null, emptyList(), "today")
        assertEquals("Kestrel set nothing: 08:50 today has passed.", AlarmPlan.passed(call, AlarmPlan.Passed(today), today))
        assertEquals(null, plan(8, 50, "someday"))
    }

    @Test
    fun aDayIsNamedFromToday() {
        assertEquals("today", AlarmDay.words(today, today))
        assertEquals("tomorrow", AlarmDay.words(today.plusDays(1), today))
        assertEquals("on Friday 18 December", AlarmDay.words(LocalDate.of(2026, 12, 18), today))
        assertEquals("on Tuesday 5 January 2027", AlarmDay.words(LocalDate.of(2027, 1, 5), today))
    }
}
