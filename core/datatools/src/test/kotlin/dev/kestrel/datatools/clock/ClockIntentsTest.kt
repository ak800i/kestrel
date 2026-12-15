package dev.kestrel.datatools.clock

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime

/**
 * set_alarm's result says when the alarm rings (plan 9A, live root cause): without days, Android's clock sets it for the
 * next time that its clock reaches, so a time still ahead today rings today and not tomorrow.
 */
class ClockIntentsTest {
    // Tuesday 15 December 2026, 09:57:30 on the phone.
    private val now = LocalDateTime.of(2026, 12, 15, 9, 57, 30)

    @Test
    fun anAlarmWithoutDaysRingsOnceTodayWhileItsTimeIsAheadAndElseTomorrow() {
        assertEquals("Kestrel asked the clock app to set an alarm for 10:45 that rings once, today.", ClockIntents.alarmLine(10, 45, emptyList(), now))
        assertEquals("Kestrel asked the clock app to set an alarm for 08:50 that rings once, tomorrow.", ClockIntents.alarmLine(8, 50, emptyList(), now))
        // The minute that the clock shows has begun, so the clock sets it for tomorrow.
        assertEquals("Kestrel asked the clock app to set an alarm for 09:57 that rings once, tomorrow.", ClockIntents.alarmLine(9, 57, emptyList(), now))
    }

    @Test
    fun anAlarmWithDaysRingsEveryWeekOnThemInTheWeeksOrder() {
        assertEquals("Kestrel asked the clock app to set an alarm for 10:45 that rings every Wednesday.", ClockIntents.alarmLine(10, 45, listOf(DayOfWeek.WEDNESDAY), now))
        assertEquals(
            "Kestrel asked the clock app to set an alarm for 07:00 that rings every Monday, Wednesday and Sunday.",
            ClockIntents.alarmLine(7, 0, listOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.MONDAY), now),
        )
        assertEquals("Kestrel asked the clock app to set an alarm for 07:00 that rings every day.", ClockIntents.alarmLine(7, 0, DayOfWeek.entries.reversed(), now))
    }
}
