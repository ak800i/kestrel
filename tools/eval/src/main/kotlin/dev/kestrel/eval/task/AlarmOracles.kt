package dev.kestrel.eval.task

import java.time.LocalTime
import java.time.ZonedDateTime

internal object AlarmOracles {
    /**
     * The first free time of a one-time test alarm whose first ring is later today, [now]'s day, and keeps the lead until
     * [until], the end of the run's grant, up to which the run may still send it (the A71 alarm run of 26 December 2026:
     * a time with a bare three-hour lead at the setup had less at the send, and Kestrel's policy rightly refused it).
     */
    fun ahead(cards: List<PhoneAlarm>, now: ZonedDateTime, until: ZonedDateTime): LocalTime? =
        available(cards, until).firstOrNull { it > now.toLocalTime() && PhoneAlarms.firstRing(it, until) == now.toLocalDate() }

    /** The free times of a test alarm whose first ring after [at] keeps the lead from [at]. */
    fun available(cards: List<PhoneAlarm>, at: ZonedDateTime): List<LocalTime> {
        val occupied = cards.mapTo(mutableSetOf()) { it.time }
        val preferred = (0..23).map { LocalTime.of((it + 14) % 24, 0) }
        return (preferred + (0L until 1440L).map(LocalTime.MIDNIGHT::plusMinutes)).distinct().filter { time ->
            time !in occupied && runCatching { PhoneAlarms.firstRing(time, at) }.isSuccess
        }
    }

    fun added(before: List<PhoneAlarm>, after: List<PhoneAlarm>, expected: PhoneAlarm): Boolean =
        expected !in before && unchanged(before + expected, after)

    fun unchanged(before: List<PhoneAlarm>, after: List<PhoneAlarm>): Boolean =
        before.groupingBy { it }.eachCount() == after.groupingBy { it }.eachCount()
}
