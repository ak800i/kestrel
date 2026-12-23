package dev.kestrel.app.debug

import android.content.Context
import android.provider.Settings
import dev.kestrel.agent.port.AgentClock
import dev.kestrel.app.agent.AndroidAgentClock
import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime

/**
 * One reading of [PolicyClock]: the device's time [wall] in its zone, and [elapsedMillis] since the boot [boot], which a
 * change of the device's clock does not move. [boot] is null when the boot cannot be named.
 */
internal data class PolicyTime(val wall: ZonedDateTime, val boot: String?, val elapsedMillis: Long)

/**
 * The evaluation clock policy's own clock (the review of 23cca8b1..3f03015e), which [SessionClockPolicy] reads inside its
 * lock right before each decision, never a time that its caller read earlier.
 */
internal fun interface PolicyClock {
    fun now(): PolicyTime

    companion object {
        /** [clock]'s time and elapsed time, with the boot that [boot] names. */
        fun of(clock: AgentClock, boot: () -> String?) = PolicyClock { PolicyTime(clock.now(), boot(), clock.elapsedMillis()) }

        /** The device's clock: its boot is Android's count of boots, which every boot raises. */
        fun ofDevice(context: Context): PolicyClock = of(AndroidAgentClock) {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).takeIf { it >= 0 }?.toString()
        }
    }
}

/**
 * When a grant ends, by both clocks (the review of 23cca8b1..3f03015e): the evaluation's instant [until], and the same
 * moment as [elapsedUntil] of the boot [boot]. Moving the device's clock back cannot reopen a grant, because its elapsed
 * time still passes its end; a reboot ends it, because the elapsed time starts again.
 */
@Serializable
internal data class Deadline(val until: String, val boot: String, val elapsedUntil: Long) {
    fun open(now: PolicyTime): Boolean =
        now.boot == boot && now.elapsedMillis <= elapsedUntil && !now.wall.toInstant().isAfter(Instant.parse(until))

    companion object {
        /**
         * The deadline [until] of a grant given at [now]: it must end after [now] and at most [longest] later, and the boot
         * must be known, because without its origin the elapsed time proves nothing.
         */
        fun of(until: Instant, now: PolicyTime, longest: Duration): Deadline {
            val wall = now.wall.toInstant()
            require(until > wall && !until.isAfter(wall.plus(longest)))
            val boot = requireNotNull(now.boot) { "The boot cannot be named." }
            return Deadline(until.toString(), boot, now.elapsedMillis + Duration.between(wall, until).toMillis())
        }
    }
}
