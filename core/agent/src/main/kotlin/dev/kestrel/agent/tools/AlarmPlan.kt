package dev.kestrel.agent.tools

import dev.kestrel.agent.port.AlarmDay
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/**
 * How `set_alarm` sets its alarm (plan 9A, the alarm's date), from its days or date and the phone's time when the call
 * runs. Android's alarm intent sets an alarm that repeats on days, or one that rings once at its next time ([AlarmDay]);
 * a later day needs the clock app's own screen.
 */
sealed interface AlarmPlan {
    /** The alarm intent sets it as asked: every week on its days, or once on [rings], its next time. */
    data class Intent(val rings: LocalDate?) : AlarmPlan

    /** Once on [date], a later day than its next time [next], which the clock app's screen sets. */
    data class OnDate(val date: LocalDate, val next: LocalDate) : AlarmPlan

    /** The alarm's time on [date] has passed, so Kestrel sets nothing. */
    data class Passed(val date: LocalDate) : AlarmPlan

    companion object {
        /** The plan of [call] at [now], or null when its date is no day ([ToolArguments] refuses such a call). */
        fun of(call: AgentCall.SetAlarm, now: LocalDateTime): AlarmPlan? {
            val time = LocalTime.of(call.hour, call.minute)
            if (call.days.isNotEmpty()) return Intent(rings = null)
            val next = AlarmDay.next(time, now)
            val date = call.date?.let { Dates.alarmDay(it, now.toLocalDate()) ?: return null } ?: return Intent(next)
            return when {
                date < next -> Passed(date)
                date == next -> Intent(next)
                else -> OnDate(date, next)
            }
        }

        /** The result of a [Passed] plan, Kestrel's fixed sentence. */
        fun passed(call: AgentCall.SetAlarm, plan: Passed, today: LocalDate): String =
            "Kestrel set nothing: %02d:%02d %s has passed.".format(Locale.ROOT, call.hour, call.minute, AlarmDay.words(plan.date, today))
    }
}
