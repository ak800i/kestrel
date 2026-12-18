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

    // set_alarm's result says when the alarm rings (plan 9A, live root cause): without days, Android's clock sets it for the
    // next time that its clock reaches when the intent fires, so a time still ahead then rings today and not tomorrow.
    private fun line(hour: Int, minute: Int, days: List<DayOfWeek> = emptyList(), at: LocalDateTime = now): String {
        val asked = checkNotNull(AlarmPlan.Asked.of(AgentCall.SetAlarm(hour, minute, null, days, null), at.toLocalDate()))
        return asked.line(asked.plan(at) as AlarmPlan.Intent, at)
    }

    @Test
    fun anAlarmWithoutDaysRingsOnceTodayWhileItsTimeIsAheadAndElseTomorrow() {
        assertEquals("Kestrel asked the clock app to set an alarm for 10:45 that rings once, today.", line(10, 45))
        assertEquals("Kestrel asked the clock app to set an alarm for 08:50 that rings once, tomorrow.", line(8, 50))
        // The minute that the clock shows has begun, so the clock sets it for tomorrow.
        assertEquals("Kestrel asked the clock app to set an alarm for 10:13 that rings once, tomorrow.", line(10, 13))
    }

    @Test
    fun anAlarmWithDaysRingsEveryWeekOnThemInTheWeeksOrder() {
        assertEquals("Kestrel asked the clock app to set an alarm for 10:45 that rings every Wednesday.", line(10, 45, listOf(DayOfWeek.WEDNESDAY)))
        assertEquals(
            "Kestrel asked the clock app to set an alarm for 07:00 that rings every Monday, Wednesday and Sunday.",
            line(7, 0, listOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.MONDAY)),
        )
        assertEquals("Kestrel asked the clock app to set an alarm for 07:00 that rings every day.", line(7, 0, DayOfWeek.entries.reversed()))
    }

    // Plan 9A's fix round: the date that the call names is read at the call's time, and the plan again when the intent fires.
    @Test
    fun theAskedDateStaysAndThePlanFollowsTheTimeOfTheIntent() {
        val asked = checkNotNull(AlarmPlan.Asked.of(AgentCall.SetAlarm(10, 45, null, emptyList(), "today"), today))
        val later = LocalDateTime.of(2026, 12, 16, 10, 45, 10)

        assertEquals(AlarmPlan.Intent(today), asked.plan(now))
        assertEquals(AlarmPlan.Passed(today), asked.plan(later))
        val tomorrow = checkNotNull(AlarmPlan.Asked.of(AgentCall.SetAlarm(10, 45, null, emptyList(), "tomorrow"), today))
        assertEquals(AlarmPlan.OnDate(today.plusDays(1), next = today), tomorrow.plan(now))
        assertEquals(AlarmPlan.Intent(today.plusDays(1)), tomorrow.plan(later))
    }
}
