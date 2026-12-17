package dev.kestrel.agent.tools

import dev.kestrel.agent.port.AlarmDay
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/**
 * How `set_alarm` sets its alarm (plan 9A, the alarm's date), from its days or date and the phone's time. Android's alarm
 * intent sets an alarm that repeats on days, or one that rings once at its next time ([AlarmDay]) when the clock app gets
 * the intent; a later day needs the clock app's own screen. The date that the call names is read once, at the call's time
 * ([Asked]); its plan is made again when the intent fires (plan 9A's fix round), because reading the clock's list first
 * takes a while, during which the alarm's minute may pass.
 */
sealed interface AlarmPlan {
    /** The alarm intent sets it as asked: every week on its days, or once on [rings], its next time. */
    data class Intent(val rings: LocalDate?) : AlarmPlan

    /** Once on [date], a later day than its next time [next], which the clock app's screen sets. */
    data class OnDate(val date: LocalDate, val next: LocalDate) : AlarmPlan

    /** The alarm's time on [date] has passed, so Kestrel sets nothing. */
    data class Passed(val date: LocalDate) : AlarmPlan

    /** What a `set_alarm` call asks: its [time], its weekly [days], and the day that its date names, if any. */
    data class Asked(val time: LocalTime, val days: Set<DayOfWeek>, val date: LocalDate?) {
        /** The plan by which the clock app sets the alarm when it gets the intent at [now]. */
        fun plan(now: LocalDateTime): AlarmPlan {
            if (days.isNotEmpty()) return Intent(rings = null)
            val next = AlarmDay.next(time, now)
            return when {
                date == null || date == next -> Intent(next)
                date < next -> Passed(date)
                else -> OnDate(date, next)
            }
        }

        /** The result of the intent that ran as [plan] at [now]: when the alarm rings. */
        fun line(plan: Intent, now: LocalDateTime): String {
            val rings = plan.rings?.let { "once, " + AlarmDay.words(it, now.toLocalDate()) } ?: AlarmDay.weekly(days)
            return "Kestrel asked the clock app to set an alarm for %02d:%02d that rings %s.".format(Locale.ROOT, time.hour, time.minute, rings)
        }

        companion object {
            /** What [call] asks, its date read on [today], or null when its date is no day ([ToolArguments] refuses such a call). */
            fun of(call: AgentCall.SetAlarm, today: LocalDate): Asked? {
                val date = if (call.days.isEmpty()) call.date?.let { Dates.alarmDay(it, today) ?: return null } else null
                return Asked(LocalTime.of(call.hour, call.minute), call.days.toSet(), date)
            }
        }
    }

    companion object {
        /** The plan of [call] at [now], or null when its date is no day. */
        fun of(call: AgentCall.SetAlarm, now: LocalDateTime): AlarmPlan? = Asked.of(call, now.toLocalDate())?.plan(now)

        /** The result of a [Passed] plan, Kestrel's fixed sentence. */
        fun passed(call: AgentCall.SetAlarm, plan: Passed, today: LocalDate): String =
            "Kestrel set nothing: %02d:%02d %s has passed.".format(Locale.ROOT, call.hour, call.minute, AlarmDay.words(plan.date, today))
    }
}
