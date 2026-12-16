package dev.kestrel.agent.port

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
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

    /** [date] as a result line names it from [today]: "today", "tomorrow", "on Friday 18 December", with its year when not [today]'s. */
    fun words(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "today"
        today.plusDays(1) -> "tomorrow"
        else -> "on " + date.format(if (date.year == today.year) DAY else DAY_OF_YEAR)
    }

    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
    private val DAY_OF_YEAR = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH)
}
