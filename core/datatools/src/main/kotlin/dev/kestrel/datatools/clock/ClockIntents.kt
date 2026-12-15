package dev.kestrel.datatools.clock

import android.provider.AlarmClock
import dev.kestrel.agent.port.IntentExtra
import dev.kestrel.agent.port.IntentSpec
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * `set_alarm` and `set_timer` (design D12 of sub-project 5): Android's clock intents with `EXTRA_SKIP_UI`, so that the
 * clock app sets them without showing its screen. They need the normal permission `SET_ALARM`.
 */
object ClockIntents {
    fun alarm(hour: Int, minute: Int, label: String?, days: List<DayOfWeek>): IntentSpec {
        val extras = mapOf(
            AlarmClock.EXTRA_HOUR to IntentExtra.Number(hour),
            AlarmClock.EXTRA_MINUTES to IntentExtra.Number(minute),
            AlarmClock.EXTRA_SKIP_UI to IntentExtra.Flag(true),
        ) + listOfNotNull(
            label?.let { AlarmClock.EXTRA_MESSAGE to IntentExtra.Text(it) },
            days.takeIf { it.isNotEmpty() }?.let { AlarmClock.EXTRA_DAYS to IntentExtra.Numbers(calendarDays(it)) },
        )
        return IntentSpec(AlarmClock.ACTION_SET_ALARM, extras = extras)
    }

    /**
     * set_alarm's line (plan 9A, live root cause), which says when the alarm rings, so that the model knows it: every week on
     * [days], or, without days, once at the next time that the phone's clock reaches after [now], which is today while that
     * time is still ahead and else tomorrow, as Android's clock sets it.
     */
    fun alarmLine(hour: Int, minute: Int, days: List<DayOfWeek>, now: LocalDateTime): String {
        val rings = when {
            days.isEmpty() -> "once, ${if (LocalTime.of(hour, minute) > now.toLocalTime()) "today" else "tomorrow"}"
            days.toSet().size == DayOfWeek.entries.size -> "every day"
            else -> "every " + names(days.distinct().sorted().map { it.getDisplayName(TextStyle.FULL, Locale.ENGLISH) })
        }
        return "Kestrel asked the clock app to set an alarm for %02d:%02d that rings %s.".format(Locale.ROOT, hour, minute, rings)
    }

    fun timer(seconds: Int, label: String?): IntentSpec {
        val extras = mapOf(AlarmClock.EXTRA_LENGTH to IntentExtra.Number(seconds), AlarmClock.EXTRA_SKIP_UI to IntentExtra.Flag(true)) +
            listOfNotNull(label?.let { AlarmClock.EXTRA_MESSAGE to IntentExtra.Text(it) })
        return IntentSpec(AlarmClock.ACTION_SET_TIMER, extras = extras)
    }

    /** The days as `java.util.Calendar` numbers them (Sunday 1 to Saturday 7), each once, which `EXTRA_DAYS` expects. */
    fun calendarDays(days: List<DayOfWeek>): List<Int> = days.distinct().map { it.value % 7 + 1 }

    // "Monday", "Monday and Friday", "Monday, Wednesday and Friday".
    private fun names(names: List<String>): String = if (names.size == 1) names.single() else names.dropLast(1).joinToString(", ") + " and " + names.last()
}
