package dev.kestrel.eval.task

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.UUID

internal object PhoneAlarms {
    fun longProbeLabel(marker: String) = marker + "12345678901234567"
    fun marker() = "K" + UUID.randomUUID().toString().take(7)

    private const val LIMIT = 50

    fun firstRing(time: LocalTime, now: ZonedDateTime): LocalDate {
        require(time.second == 0 && time.nano == 0)
        val local = now.toLocalDateTime()
        val today = local.toLocalDate().atTime(time)
        val next = if (today < local) today.plusDays(1) else today
        requireLead(next, now)
        return next.toLocalDate()
    }

    /** When [alarm] rings next: a one-time alarm on its day, a weekly one on the first of its days whose time is still ahead. */
    fun nextRing(alarm: PhoneAlarm, now: LocalDateTime): LocalDateTime =
        alarm.rings?.atTime(alarm.time) ?: (0L..7L).map { now.toLocalDate().plusDays(it).atTime(alarm.time) }.first { it.dayOfWeek in alarm.days && it > now }

    /**
     * A test alarm rings at least three hours of elapsed time after [now], in the device's zone (decision 8); a ring at a
     * local time that the zone's change of time skips or repeats has no single instant and is refused.
     */
    fun requireLead(ring: LocalDateTime, now: ZonedDateTime) {
        val offset = now.zone.rules.getValidOffsets(ring).singleOrNull()
        require(offset != null) { "The ring's local time does not exist or happens twice." }
        require(!Duration.between(now.toInstant(), ring.toInstant(offset)).minus(LEAD).isNegative) { "The next ring is less than three hours away." }
    }

    private val LEAD: Duration = Duration.ofHours(3)

    /**
     * Reserves a marker and [count] times against [inventory]: [fixed] first, each of which must be free and ring by [ring]
     * at least three hours after [now], then free times of one-time alarms.
     */
    fun reserve(
        run: String,
        inventory: List<PhoneAlarm>,
        count: Int,
        now: ZonedDateTime,
        fixed: List<LocalTime> = emptyList(),
        marker: () -> String = ::marker,
        ring: (LocalTime) -> LocalDateTime = { firstRing(it, now).atTime(it) },
    ): PhoneAlarmRecord {
        require(count in 1..(LIMIT - inventory.size))
        require(fixed.size <= count && fixed.distinct().size == fixed.size)
        val occupied = inventory.mapTo(mutableSetOf()) { it.time }
        for (time in fixed) {
            require(time !in occupied && time.second == 0 && time.nano == 0)
            requireLead(ring(time), now)
        }
        val prefix = generateSequence(marker).take(100).firstOrNull { candidate -> inventory.none { candidate in it.label } }
            ?: error("No unique alarm marker.")
        val start = now.toLocalDateTime().plusHours(4).toLocalTime().withSecond(0).withNano(0)
        val free = (0L until 24 * 60).asSequence().map { start.plusMinutes(it) }
            .filter { it !in occupied && it !in fixed && runCatching { firstRing(it, now) }.isSuccess }.take(count - fixed.size).toList()
        val times = fixed + free
        check(times.size == count)
        return PhoneAlarmRecord(run, inventory, prefix, times, emptyList(), now.toString())
    }

    /**
     * Whether [after] is the owner's inventory [before], read at [start] and [end] (decision 8): the same cards as a
     * multiset, except one-time alarms that were on, rang between the two reads and turned themselves off; their number,
     * or null. A ring is excused only between two instants of one zone: [start] must be known and in [end]'s zone, and
     * each instant that the alarm's local time has in that zone must fall between them, so a local time that the zone's
     * change skips, a change of the zone and a clock set back excuse nothing.
     */
    fun compare(before: List<PhoneAlarm>, after: List<PhoneAlarm>, start: ZonedDateTime?, end: ZonedDateTime): Int? {
        if (before.size != after.size) return null
        val remaining = after.toMutableList()
        val missing = before.filterNot(remaining::remove)
        if (missing.isEmpty()) return 0
        if (start == null || start.zone != end.zone) return null
        for (alarm in missing) {
            val ring = alarm.rings?.atTime(alarm.time) ?: return null
            val instants = end.zone.rules.getValidOffsets(ring).map { ring.toInstant(it) }
            val between = instants.isNotEmpty() && instants.all { it > start.toInstant() && it <= end.toInstant() }
            if (!alarm.on || !between || !remaining.remove(alarm.copy(on = false))) return null
        }
        return missing.size
    }

    fun <T> join(windows: List<List<T>>): List<T>? {
        val joined = windows.firstOrNull()?.toMutableList() ?: return null
        if (windows.distinct().size != windows.size) return null
        for (window in windows.drop(1)) {
            val overlap = (1..minOf(joined.size, window.size)).singleOrNull { size ->
                joined.takeLast(size) == window.take(size)
            } ?: return null
            joined.addAll(window.drop(overlap))
        }
        return joined.takeIf { it.size <= LIMIT }
    }
}
