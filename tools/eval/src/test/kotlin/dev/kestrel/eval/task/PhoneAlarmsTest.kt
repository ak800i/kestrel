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
    private val now = today.atTime(9, 0)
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
            first.copy(rings = today.plusDays(1)), first.copy(specificDate = true),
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
        assertEquals(today.plusDays(1).atTime(soon), PhoneAlarms.nextRing(PhoneAlarm(soon, "K123abcd", tomorrow, on = true), now))
        assertEquals(today.plusDays(7).atTime(8, 0), PhoneAlarms.nextRing(PhoneAlarm(LocalTime.of(8, 0), "K123abcd", setOf(today.dayOfWeek), on = true), now))
        assertEquals(today.plusDays(2).atTime(soon), PhoneAlarms.nextRing(first.copy(rings = today.plusDays(2)), now))
        val ring = { time: LocalTime -> today.plusDays(1).atTime(time) }
        assertEquals(listOf(soon), PhoneAlarms.reserve("run", listOf(second), 1, now, fixed = listOf(soon), ring = ring).times)
        assertThrows(IllegalArgumentException::class.java) {
            PhoneAlarms.reserve("run", listOf(second), 1, today.atTime(22, 0), fixed = listOf(LocalTime.of(0, 30)), ring = ring)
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
