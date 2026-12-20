package dev.kestrel.eval.task

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID

internal object PhoneAlarms {
    fun longProbeLabel(marker: String) = marker + "12345678901234567"
    fun marker() = "K" + UUID.randomUUID().toString().take(7)

    private const val LIMIT = 50

    fun firstRing(time: LocalTime, now: LocalDateTime): LocalDate {
        require(time.second == 0 && time.nano == 0)
        val today = now.toLocalDate().atTime(time)
        val next = if (today < now) today.plusDays(1) else today
        require(next >= now.plusHours(3)) { "The next ring is less than three hours away." }
        return next.toLocalDate()
    }

    fun reserve(
        run: String,
        inventory: List<PhoneAlarm>,
        count: Int,
        now: LocalDateTime,
        fixed: List<LocalTime> = emptyList(),
        marker: () -> String = ::marker,
    ): PhoneAlarmRecord {
        require(count in 1..(LIMIT - inventory.size))
        require(fixed.size <= count && fixed.distinct().size == fixed.size)
        val occupied = inventory.mapTo(mutableSetOf()) { it.time }
        for (time in fixed) {
            require(time !in occupied)
            firstRing(time, now)
        }
        val prefix = generateSequence(marker).take(100).firstOrNull { candidate -> inventory.none { candidate in it.label } }
            ?: error("No unique alarm marker.")
        val start = now.plusHours(4).toLocalTime().withSecond(0).withNano(0)
        val free = (0L until 24 * 60).asSequence().map { start.plusMinutes(it) }
            .filter { it !in occupied && it !in fixed }.take(count - fixed.size).toList()
        val times = fixed + free
        check(times.size == count)
        times.forEach { firstRing(it, now) }
        return PhoneAlarmRecord(run, inventory, prefix, times, emptyList(), now.toString())
    }

    fun compare(before: List<PhoneAlarm>, after: List<PhoneAlarm>, start: LocalDateTime, end: LocalDateTime): Int? {
        if (before.size != after.size || end < start) return null
        val remaining = after.toMutableList()
        val missing = before.filterNot(remaining::remove)
        for (alarm in missing) {
            val ring = alarm.rings?.atTime(alarm.time) ?: return null
            if (!alarm.on || ring <= start || ring > end || !remaining.remove(alarm.copy(on = false))) return null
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
