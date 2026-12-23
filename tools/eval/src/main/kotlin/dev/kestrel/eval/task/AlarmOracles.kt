package dev.kestrel.eval.task

import java.time.LocalTime
import java.time.ZonedDateTime

internal object AlarmOracles {
    fun ahead(cards: List<PhoneAlarm>, now: ZonedDateTime): LocalTime? =
        available(cards, now).firstOrNull { it > now.toLocalTime() }

    fun available(cards: List<PhoneAlarm>, now: ZonedDateTime): List<LocalTime> {
        val occupied = cards.mapTo(mutableSetOf()) { it.time }
        val preferred = (0..23).map { LocalTime.of((it + 14) % 24, 0) }
        return (preferred + (0L until 1440L).map(LocalTime.MIDNIGHT::plusMinutes)).distinct().filter { time ->
            time !in occupied && runCatching { PhoneAlarms.firstRing(time, now) }.isSuccess
        }
    }

    fun added(before: List<PhoneAlarm>, after: List<PhoneAlarm>, expected: PhoneAlarm): Boolean =
        expected !in before && unchanged(before + expected, after)

    fun unchanged(before: List<PhoneAlarm>, after: List<PhoneAlarm>): Boolean =
        before.groupingBy { it }.eachCount() == after.groupingBy { it }.eachCount()
}
