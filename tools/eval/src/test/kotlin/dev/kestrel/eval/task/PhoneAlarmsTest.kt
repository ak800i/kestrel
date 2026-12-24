package dev.kestrel.eval.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

class PhoneAlarmsTest {
    private val today = LocalDate.of(2031, 2, 3)
    private val now = today.atTime(9, 0).atZone(BELGRADE)
    private val local = now.toLocalDateTime()
    private val first = PhoneAlarm(LocalTime.of(10, 0), "K123abcd-mine", rings = today, on = true)
    private val second = PhoneAlarm(LocalTime.NOON, "weekly", days = setOf(DayOfWeek.THURSDAY), on = false)
    private val inventory = listOf(first, second)

    @Test fun reservesAgainstEveryTimeAndEveryPartOfALabel() {
        val markers = listOf("K123abcd", "K987abcd").iterator()
        val reservation = PhoneAlarms.reserve("run", inventory, 4, now, marker = markers::next)
        assertEquals("K987abcd", reservation.marker)
        assertEquals(4, reservation.times.distinct().size)
        assertFalse(reservation.times.any { it == first.time || it == second.time })
    }

    @Test fun exactlyThreeHoursIsEnoughToday() {
        assertEquals(today, PhoneAlarms.firstRing(LocalTime.NOON, now))
        assertEquals(today.plusDays(1), PhoneAlarms.firstRing(LocalTime.of(8, 0), now))
    }

    // Review of plan 9C: the lead is three hours of elapsed time in the device's zone. Belgrade's spring change of 2031
    // makes 00:30 to 03:30 two hours, its autumn change makes 00:30 to 03:00 three and a half, and a time that a change
    // skips or repeats has no single instant, so no test alarm is set for it.
    @Test fun theLeadCountsElapsedTimeAcrossTheChangesOfTime() {
        val spring = LocalDate.of(2031, 3, 30).atTime(0, 30).atZone(BELGRADE)
        val autumn = LocalDate.of(2031, 10, 26).atTime(0, 30).atZone(BELGRADE)
        assertThrows(IllegalArgumentException::class.java) { PhoneAlarms.firstRing(LocalTime.of(3, 30), spring) }
        assertEquals(autumn.toLocalDate(), PhoneAlarms.firstRing(LocalTime.of(3, 0), autumn))
        assertThrows(IllegalArgumentException::class.java) { PhoneAlarms.firstRing(LocalTime.of(2, 30), spring.minusHours(6)) }
        assertThrows(IllegalArgumentException::class.java) { PhoneAlarms.firstRing(LocalTime.of(2, 30), autumn.minusHours(6)) }
        val free = PhoneAlarms.reserve("run", emptyList(), 10, LocalDate.of(2031, 10, 25).atTime(22, 0).atZone(BELGRADE)).times
        assertFalse(free.toString(), free.any { it.hour == 2 })
    }

    @Test fun aNearTimeIsNotMovedToTomorrow() {
        assertThrows(IllegalArgumentException::class.java) { PhoneAlarms.firstRing(LocalTime.NOON, now.plusSeconds(1)) }
    }

    @Test fun ownerComparisonIgnoresOrderButNotMultiplicityOrLeftovers() {
        assertEquals(0, PhoneAlarms.compare(inventory, inventory.reversed(), now, now))
        assertEquals(null, PhoneAlarms.compare(inventory, inventory + first, now, now))
        assertEquals(null, PhoneAlarms.compare(inventory, listOf(first, first), now, now))
    }

    @Test fun comparisonIncludesEveryField() {
        val changes = listOf(
            first.copy(on = false), first.copy(label = "different"), first.copy(time = LocalTime.MIDNIGHT),
            first.copy(rings = today.plusDays(1)),
            first.copy(days = setOf(DayOfWeek.FRIDAY), rings = null),
        )
        for (changed in changes) assertEquals(null, PhoneAlarms.compare(inventory, listOf(changed, second), now, now))
    }

    @Test fun onlyAOneTimeAlarmThatRangBetweenReadsMayTurnOff() {
        val after = listOf(first.copy(on = false), second)
        assertEquals(1, PhoneAlarms.compare(inventory, after, now, now.plusHours(1)))
        assertEquals(null, PhoneAlarms.compare(inventory, after, now.plusHours(2), now.plusHours(3)))
        assertEquals(null, PhoneAlarms.compare(listOf(second.copy(on = true)), listOf(second), now, now.plusDays(7)))
    }

    // Review of plan 9C: the window between the two reads is two instants with their zone. Belgrade's autumn change of 2031
    // repeats 02:00 to 03:00, so a later read can show an earlier local time and an unchanged list still matches.
    @Test fun anUnchangedListMatchesAcrossTheAutumnChange() {
        val first = LocalDate.of(2031, 10, 26).atTime(2, 50).atZone(BELGRADE).withEarlierOffsetAtOverlap()
        val second = first.plusMinutes(20)
        assertEquals(LocalTime.of(2, 10), second.toLocalTime())
        assertEquals(0, PhoneAlarms.compare(inventory, inventory, first, second))
    }

    // A ring is excused only when its one instant, or each instant of a repeated local time, fell between the reads in the
    // zone of both reads: never a local time that the spring change skips, and never across a change of the zone.
    @Test fun anOwnersAlarmIsExcusedAsRungOnlyWhenItsInstantFellBetweenTheReads() {
        val spring = LocalDate.of(2031, 3, 30)
        val skipped = PhoneAlarm(LocalTime.of(2, 30), "synthetic", rings = spring, on = true)
        val start = spring.atTime(1, 50).atZone(BELGRADE)
        assertEquals(null, PhoneAlarms.compare(listOf(skipped), listOf(skipped.copy(on = false)), start, start.plusMinutes(20)))

        val autumn = LocalDate.of(2031, 10, 26)
        val repeated = PhoneAlarm(LocalTime.of(2, 30), "synthetic", rings = autumn, on = true)
        val before = autumn.atTime(1, 50).atZone(BELGRADE)
        assertEquals(1, PhoneAlarms.compare(listOf(repeated), listOf(repeated.copy(on = false)), before, before.plusHours(2)))

        val london = today.atTime(10, 0).atZone(java.time.ZoneId.of("Europe/London"))
        val moved = london.plusMinutes(5).withZoneSameInstant(BELGRADE)
        val ringing = PhoneAlarm(LocalTime.of(10, 30), "synthetic", rings = today, on = true)
        assertEquals(null, PhoneAlarms.compare(listOf(ringing), listOf(ringing.copy(on = false)), london, moved))
        // Back across a change of the zone, a local time that both zones' clocks passed is still no proof that it rang.
        val belgrade = today.atTime(11, 0).atZone(BELGRADE)
        val back = belgrade.plusMinutes(5).withZoneSameInstant(java.time.ZoneId.of("Europe/London"))
        val passed = PhoneAlarm(LocalTime.of(10, 3), "synthetic", rings = today, on = true)
        assertEquals(null, PhoneAlarms.compare(listOf(passed), listOf(passed.copy(on = false)), belgrade, back))

        // A record of the old form does not know its start: an unchanged list still matches, and no ring is excused.
        assertEquals(0, PhoneAlarms.compare(inventory, inventory, null, now))
        assertEquals(null, PhoneAlarms.compare(inventory, listOf(first.copy(on = false), second), null, now.plusHours(1)))
    }

    @Test fun ambiguousOrInterruptedWindowsDoNotProveAnInventory() {
        assertEquals(null, PhoneAlarms.join(listOf(inventory, listOf(first))))
        assertEquals(null, PhoneAlarms.join(listOf(inventory, inventory.reversed(), inventory)))
        assertEquals(null, PhoneAlarms.join(listOf(inventory, emptyList())))
    }

    @Test fun overlappingWindowsCountEachOccurrenceOnce() {
        val third = first.copy(label = "third")
        assertEquals(inventory + third, PhoneAlarms.join(listOf(inventory, listOf(second, third))))
    }

    @Test fun cannotReserveAnOccupiedOrNearFixedTime() {
        for (time in listOf(second.time, LocalTime.of(10, 30))) {
            assertThrows(IllegalArgumentException::class.java) {
                PhoneAlarms.reserve("run", inventory, 1, now, fixed = listOf(time))
            }
        }
    }

    // Plan 9C, Task 16: a weekly test alarm on tomorrow's day first rings tomorrow, so a time an hour ahead today is far.
    @Test fun aWeeklyAlarmRingsOnItsNextDayAndOnlyThatRingCountsForTheLeadTime() {
        val soon = LocalTime.of(10, 0)
        val tomorrow = setOf(today.plusDays(1).dayOfWeek)
        assertEquals(today.plusDays(1).atTime(soon), PhoneAlarms.nextRing(PhoneAlarm(soon, "K123abcd", tomorrow, on = true), local))
        assertEquals(today.plusDays(7).atTime(8, 0), PhoneAlarms.nextRing(PhoneAlarm(LocalTime.of(8, 0), "K123abcd", setOf(today.dayOfWeek), on = true), local))
        assertEquals(today.plusDays(2).atTime(soon), PhoneAlarms.nextRing(first.copy(rings = today.plusDays(2)), local))
        val ring = { time: LocalTime -> today.plusDays(1).atTime(time) }
        assertEquals(listOf(soon), PhoneAlarms.reserve("run", listOf(second), 1, now, fixed = listOf(soon), ring = ring).times)
        assertThrows(IllegalArgumentException::class.java) {
            PhoneAlarms.reserve("run", listOf(second), 1, today.atTime(22, 0).atZone(BELGRADE), fixed = listOf(LocalTime.of(0, 30)), ring = ring)
        }
    }

    @Test fun noUnmarkedOrUnreservedOperationCanBeRecorded() {
        val record = PhoneAlarms.reserve("run", inventory, 1, now)
        val planned = first.copy(time = record.times.single(), label = record.marker)
        assertTrue(record.copy(operations = listOf(PhoneOperation(planned, AlarmState.PLANNED))).operations.isNotEmpty())
        for (invalid in listOf(planned.copy(time = second.time), planned.copy(label = "not-marked"))) {
            assertThrows(IllegalArgumentException::class.java) {
                record.copy(operations = listOf(PhoneOperation(invalid, AlarmState.CREATING)))
            }
        }
    }
}
