package dev.kestrel.agent.loop

import dev.kestrel.agent.port.AgentClock
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * When a wait for a time of the owner's ends (spec 11.4): after a length, counted on the clock that goes on while the phone
 * sleeps, or the next time that the phone's clock shows a time of day. Every reading asks the clocks anew, so a change of
 * the phone's clock or zone during the wait counts at once; a clock that is set back never makes a wait longer than [MAX].
 */
internal class WaitTime private constructor(private val clock: AgentClock, private val length: Long, private val shown: LocalDateTime?) {
    private val started = clock.elapsedMillis()

    /** The latest end, in [AgentClock.elapsedMillis]. */
    val endsBy: Long = started + length

    fun elapsed(): Duration = Duration.ofMillis(clock.elapsedMillis() - started)

    /** How many milliseconds are left; 0 once it is due. */
    fun left(): Long {
        val counted = endsBy - clock.elapsedMillis()
        val left = if (shown == null) counted else minOf(counted, untilShown())
        return left.coerceAtLeast(0)
    }

    /** How long ago it came due; zero before. */
    fun late(): Duration {
        val over = if (shown == null) clock.elapsedMillis() - endsBy else -untilShown()
        return Duration.ofMillis(over.coerceAtLeast(0))
    }

    /** Whether the wait ended before the clock showed its time, because the clock was set back during it. */
    fun missed(): Boolean = shown != null && untilShown() > 0 && left() == 0L

    /** "at 14:33", or "in 5 minutes", as Kestrel says it. */
    fun at(): String = shown?.let { "at ${clock.form.time(it)}" } ?: "in ${words(Duration.ofMillis(length))}"

    /** "until 14:33", or for less than a minute "20 seconds", as a line shows it. */
    fun until(): String {
        val end = shown ?: clock.now().plus(length - (clock.elapsedMillis() - started), ChronoUnit.MILLIS)
        return if (shown == null && length < MINUTE) words(Duration.ofMillis(length)) else "until ${clock.form.time(end)}"
    }

    // The present day's own offset counts, also in an hour that the change of the clocks repeats.
    private fun untilShown(): Long = clock.now().let { now -> Duration.between(now, now.with(shown)).toMillis() }

    override fun toString(): String = "WaitTime(length=$length, clock=${shown != null})"

    /** What a call's time gives: a wait, or why Kestrel does not wait, for the model. */
    sealed interface Plan {
        class Waits(val time: WaitTime) : Plan

        class Refused(val reason: String) : Plan
    }

    companion object {
        const val MAX_MINUTES = 60
        private const val MINUTE = 60_000L

        /** The longest wait: a task stays open so long with nothing to do, and an alarm keeps a later time better. */
        val MAX: Duration = Duration.ofMinutes(MAX_MINUTES.toLong())

        /** From this on, Kestrel asks before it goes on: the owner no longer expects the step. */
        val MUCH_TOO_LATE: Duration = Duration.ofMinutes(5)

        fun after(seconds: Int, clock: AgentClock): Plan {
            val length = Duration.ofSeconds(seconds.toLong())
            return if (length > MAX) Plan.Refused(tooLong("${words(length)} is longer")) else Plan.Waits(WaitTime(clock, length.toMillis(), null))
        }

        /** The longest that something else is waited for: [length], at most [MAX]. */
        fun lasting(length: Duration, clock: AgentClock): WaitTime = WaitTime(clock, minOf(length, MAX).toMillis(), null)

        /**
         * The next time that the phone's clock shows [time], which it may show now. A time that has passed today is not
         * waited for until tomorrow, and a time that means the owner's other half of the day is named.
         */
        fun until(time: LocalTime, clock: AgentClock): Plan {
            val now = clock.now()
            val next = next(time, now)
            if (Duration.between(now, next) <= MAX) return Plan.Waits(WaitTime(clock, MAX.toMillis(), next.toLocalDateTime()))
            val half = time.plusHours(HALF_DAY)
            val meant = if (Duration.between(now, next(half, now)) <= MAX) " If the owner meant $half, call again with it." else ""
            if (next.toLocalDate() == now.toLocalDate()) return Plan.Refused(tooLong("$time is ${words(Duration.between(now, next))} away") + meant)
            return Plan.Refused("$time has passed today; it is ${shown(now)} now. Nothing was waited for. Do not act now: tell the owner so and ask him what he wants.$meant")
        }

        private fun next(time: LocalTime, now: ZonedDateTime): ZonedDateTime {
            val minute = now.truncatedTo(ChronoUnit.MINUTES)
            val today = minute.with(time)
            return if (today < minute) today.plusDays(1) else today
        }

        // The model reads every time in the 24-hour form.
        private fun shown(now: ZonedDateTime): String = now.toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString()

        private fun tooLong(why: String): String =
            "a task waits at most $MAX_MINUTES minutes, and $why. Nothing was waited for. Do not act now: tell the owner so, and offer an alarm, a reminder or a calendar event instead"

        /** "20 seconds", "5 minutes", "1 hour 10 minutes": the two largest units. */
        fun words(length: Duration): String {
            val parts = listOf(length.toHours() to "hour", length.toMinutesPart().toLong() to "minute", length.toSecondsPart().toLong() to "second")
            return parts.filter { it.first > 0 }.take(2).ifEmpty { parts.takeLast(1) }.joinToString(" ") { (count, unit) -> if (count == 1L) "1 $unit" else "$count ${unit}s" }
        }

        private const val HALF_DAY = 12L
    }
}
