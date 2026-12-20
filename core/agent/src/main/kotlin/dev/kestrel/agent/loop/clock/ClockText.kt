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

/**
 * Why Kestrel could not read a clock's whole alarm list: the [words] that the model reads after "the list is incomplete:",
 * and the fixed [wire] word that the evaluation's record names for the step (StepNote's cause).
 */
internal enum class ClockUnread(val words: String, val wire: String) {
    NO_LIST("the clock app did not show its alarm list", "no-list"),
    OTHER_APP("a different clock app handles the alarm list", "other-app"),
    UNPLACED(ClockWords.UNPLACED, "unplaced"),
    UNANCHORED(ClockWords.UNPLACED, "no-anchor"),
    TOO_FAR(ClockWords.UNPLACED, "too-far"),
    AMBIGUOUS(ClockWords.UNPLACED, "ambiguous"),
    UNSEEN("a card that the screen hid showed in no other window", "unseen"),
    ENDS("the list was not read to both ends", "ends"),
    HIDDEN_END("the screen hid a card at the list's end", "hidden-end"),
    UNREAD_CARD("a card's time or switch was not visible", "unread-card"),
    SCROLL("Kestrel could not scroll the alarm list", "scroll"),
    TOO_MANY("it took too many steps", "too-many"),
}
