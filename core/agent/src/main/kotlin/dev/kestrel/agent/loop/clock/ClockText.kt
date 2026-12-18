package dev.kestrel.agent.loop.clock

import java.time.LocalDate
import java.time.LocalTime
import java.time.MonthDay
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

internal object ClockText {
    private val SPACE = Regex("""[\s\p{Z}\p{Cf}]+""")
    private val TIME = Regex("""(\d{1,2}):(\d{2})(?:\s*([AaPp])\.?\s*[Mm]\.?)?""")

    fun time(text: String): LocalTime? {
        val match = TIME.matchEntire(text) ?: return null
        val hour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].toInt()
        val meridiem = match.groupValues[3]
        if (minute !in 0..59) return null
        if (meridiem.isEmpty()) return if (hour in 0..23) LocalTime.of(hour, minute) else null
        if (hour !in 1..12) return null
        return LocalTime.of(hour % 12 + if (meridiem.equals("p", ignoreCase = true)) 12 else 0, minute)
    }

    fun words(text: String?): String = text.orEmpty().replace(SPACE, " ").trim()

    fun parse(text: String, format: DateTimeFormatter): LocalDate? = try {
        LocalDate.parse(text, format)
    } catch (_: DateTimeParseException) {
        null
    }

    fun monthDay(text: String, format: DateTimeFormatter): MonthDay? = try {
        MonthDay.from(format.parse(text))
    } catch (_: DateTimeParseException) {
        null
    }
}

internal object ClockWords {
    const val NOT_LISTED = "the clock's list does not show the alarm"
    const val ALIKE = "two alarms in the clock's list look alike"
    const val INVENTORY = "the clock's alarm inventory does not show exactly the requested change"
    const val UNPLACED = "Kestrel could not tell which of the alarms that the scrolled list shows it had read already"
    const val NO_CHECK = "Kestrel set nothing: it cannot yet check this clock app's alarms"
}
