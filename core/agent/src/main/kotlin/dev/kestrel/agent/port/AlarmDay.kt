package dev.kestrel.agent.port

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * When a one-time alarm rings (plan 9A, the alarm's date). Android's `ACTION_SET_ALARM` has no date: the clock app sets a
 * one-time alarm for the next time that its clock reaches, which is today while that time is still ahead and else
 * tomorrow. The minute that the clock shows has begun, so an alarm for this minute rings tomorrow. A later day needs the
 * clock app's own screen, which only some clock apps have (`AlarmSchedule`).
 */
object AlarmDay {
    /** The day on which the clock app rings a one-time alarm at [time] that it sets at [now]. */
    fun next(time: LocalTime, now: LocalDateTime): LocalDate =
        if (time > now.toLocalTime()) now.toLocalDate() else now.toLocalDate().plusDays(1)

    /** The day on which the clock app first rings an alarm at [time] on [days], or once when they are empty, that it sets at [now]. */
    fun first(time: LocalTime, days: Set<DayOfWeek>, now: LocalDateTime): LocalDate {
        val next = next(time, now)
        return if (days.isEmpty()) next else (0L..6L).map(next::plusDays).first { it.dayOfWeek in days }
    }

    /** [date] as a result line names it from [today]: "today", "tomorrow", "on Friday 18 December", with its year when not [today]'s. */
    fun words(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "today"
        today.plusDays(1) -> "tomorrow"
        else -> "on " + date.format(if (date.year == today.year) DAY else DAY_OF_YEAR)
    }

    /** A weekly alarm's [days] as a result line names them: "every day", or "every Monday, Wednesday and Friday" in the week's order. */
    fun weekly(days: Collection<DayOfWeek>): String {
        val distinct = days.distinct().sorted()
        if (distinct.size == DayOfWeek.entries.size) return "every day"
        val names = distinct.map { it.getDisplayName(TextStyle.FULL, Locale.ENGLISH) }
        return "every " + if (names.size == 1) names.single() else names.dropLast(1).joinToString(", ") + " and " + names.last()
    }

    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
    private val DAY_OF_YEAR = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH)
}
