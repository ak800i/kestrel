package dev.kestrel.agent.loop

import dev.kestrel.agent.port.ClockForm
import dev.kestrel.agent.testing.FakeClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Spec 11.4: when a wait for a time of the owner's ends, and which times Kestrel does not wait for. */
class WaitTimeTest {
    private val belgrade = ZoneId.of("Europe/Belgrade")
    private val clock = FakeClock()

    private fun at(hour: Int, minute: Int, second: Int = 0, day: Int = 20) {
        clock.time = ZonedDateTime.of(2026, 11, day, hour, minute, second, 0, belgrade)
    }

    private fun waits(plan: WaitTime.Plan): WaitTime = (plan as WaitTime.Plan.Waits).time

    private fun until(time: String): WaitTime.Plan = WaitTime.until(LocalTime.parse(time), clock)

    private fun refused(plan: WaitTime.Plan): String = (plan as WaitTime.Plan.Refused).reason

    // Both clocks go on together, as on a phone whose clock nobody changes.
    private fun pass(millis: Long) {
        clock.elapsed += millis
        clock.time = clock.time.plusNanos(millis * 1_000_000)
    }

    @Test
    fun aLengthIsKeptToTheMillisecondWhateverTheClockShows() {
        val wait = waits(WaitTime.after(20, clock))
        pass(19_999)
        assertEquals(1, wait.left())
        clock.time = clock.time.plusHours(3)
        assertEquals(1, wait.left())
        pass(1)
        assertEquals(0, wait.left())
        assertEquals(Duration.ZERO, wait.late())
        pass(90_000)
        assertEquals(Duration.ofSeconds(90), wait.late())
    }

    @Test
    fun aTimeOfDayIsTheNextTimeThatTheClockShowsIt() {
        at(14, 32, 30)
        assertEquals(30_000, waits(until("14:33")).left())
        at(14, 33, 20)
        assertEquals("the clock shows it now", 0, waits(until("14:33")).left())
        at(23, 50)
        assertEquals("after midnight", Duration.ofMinutes(20).toMillis(), waits(until("00:10")).left())
    }

    @Test
    fun aTimeThatHasPassedTodayIsNotWaitedForUntilTomorrow() {
        at(14, 40)
        val reason = refused(until("14:33"))
        assertTrue(reason, "14:33 has passed today; it is 14:40 now" in reason && "ask him" in reason)
    }

    @Test
    fun aWaitOfMoreThanAnHourIsRefusedAndNamesTheBetterWay() {
        at(14, 0)
        assertEquals(Duration.ofHours(1).toMillis(), waits(until("15:00")).left())
        assertTrue("alarm" in refused(until("15:01")))
        assertTrue(refused(until("17:20")), "17:20 is 3 hours 20 minutes away" in refused(until("17:20")))
        assertEquals(Duration.ofHours(1).toMillis(), waits(WaitTime.after(3_600, clock)).left())
        assertTrue("1 hour 1 second" in refused(WaitTime.after(3_601, clock)))
    }

    // "At 2:33" in the afternoon can reach Kestrel as 02:33.
    @Test
    fun theOtherHalfOfTheDayIsNamedWhenItIsNear() {
        at(14, 10)
        assertTrue(refused(until("02:33")), "If the owner meant 14:33, call again" in refused(until("02:33")))
        assertFalse("If the owner meant" in refused(until("09:00")))
    }

    @Test
    fun aChangeOfThePhonesClockOrZoneDuringTheWaitCounts() {
        at(14, 0)
        val wait = waits(until("14:33"))
        at(14, 30)
        assertEquals("set forward", Duration.ofMinutes(3).toMillis(), wait.left())
        clock.time = ZonedDateTime.of(2026, 11, 20, 14, 31, 0, 0, ZoneId.of("Europe/London"))
        assertEquals("another zone", Duration.ofMinutes(2).toMillis(), wait.left())
        at(14, 40)
        assertEquals("set past it", Duration.ofMinutes(7), wait.late())
    }

    @Test
    fun aClockThatIsSetBackNeverMakesAWaitLongerThanAnHour() {
        at(14, 0)
        val wait = waits(until("14:33"))
        pass(600_000)
        at(9, 0)
        assertEquals(Duration.ofMinutes(50).toMillis(), wait.left())
        assertFalse(wait.missed())
        pass(3_000_000)
        assertEquals(0, wait.left())
        assertTrue(wait.missed())
    }

    // The clocks go back at 03:00 on 25 October 2026, so 02:30 comes twice; the wait keeps the half that it began in.
    @Test
    fun aWaitInTheHourThatTheClocksRepeatIsNoHourLonger() {
        clock.time = ZonedDateTime.ofStrict(java.time.LocalDateTime.of(2026, 10, 25, 2, 10), java.time.ZoneOffset.ofHours(1), belgrade)
        assertEquals(Duration.ofMinutes(20).toMillis(), waits(until("02:30")).left())
    }

    @Test
    fun theWordsFollowThePhonesFormAndNameShortLengthsAsLengths() {
        at(14, 30)
        assertEquals("at 14:33" to "until 14:33", waits(until("14:33")).let { it.at() to it.until() })
        clock.form = ClockForm.TWELVE
        assertEquals("at 2:33 PM" to "until 2:33 PM", waits(until("14:33")).let { it.at() to it.until() })
        assertEquals("in 20 seconds" to "20 seconds", waits(WaitTime.after(20, clock)).let { it.at() to it.until() })
        assertEquals("in 5 minutes" to "until 2:35 PM", waits(WaitTime.after(300, clock)).let { it.at() to it.until() })
        assertEquals("1 minute 1 second", WaitTime.words(Duration.ofSeconds(61)))
    }
}
