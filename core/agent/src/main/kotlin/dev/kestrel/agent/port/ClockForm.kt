package dev.kestrel.agent.port

import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAccessor
import java.util.Locale

/**
 * How the owner's phone shows a time of day, by Android's 12/24-hour setting: "18:04" or "6:04 PM". Every time that Kestrel
 * shows him or says to him takes this form (spec 15); the times that only the model reads stay in the 24-hour form.
 */
enum class ClockForm(minutes: String, seconds: String) {
    TWENTY_FOUR("HH:mm", "HH:mm:ss"),
    TWELVE("h:mm a", "h:mm:ss a"),
    ;

    private val toMinutes = DateTimeFormatter.ofPattern(minutes, Locale.ENGLISH)
    private val toSeconds = DateTimeFormatter.ofPattern(seconds, Locale.ENGLISH)

    fun time(time: TemporalAccessor): String = toMinutes.format(time)

    fun timeWithSeconds(time: TemporalAccessor): String = toSeconds.format(time)
}
