package dev.kestrel.app.debug

import dev.kestrel.privacy.settings.SettingKey
import kotlinx.serialization.Serializable

/**
 * A benchmark session's own record of its commands (plan 9B, R2-1 and R3-2), a JSON setting in the session's database, so
 * that the database stays at version 6: the attempts that it accepted, each with its command's tag, in the order of their
 * acceptance, the number of commands that it took, the attempts that were fenced, and the screen actions of its rounds by
 * kind and time only ([MAX_ACTIONS] at most, the newest). Every change is a new value of this record, which one write of
 * the setting stores; a command is queued only after the write of its acceptance ended.
 */
@Serializable
internal data class BenchmarkRecord(
    val accepted: List<Accepted> = emptyList(),
    val commands: Int = 0,
    val fenced: List<String> = emptyList(),
    val actions: List<Action> = emptyList(),
) {
    /** An accepted attempt: its id, its command's [tag], when on the wall clock, and the session's command number [command]. */
    @Serializable
    data class Accepted(val attempt: String, val tag: String, val atMillis: Long, val command: Int)

    /** A screen action of an attempt's round: its kind, Android's uptime and [outcome], [PERFORMED] or [DROPPED]. */
    @Serializable
    data class Action(val attempt: String, val kind: String, val uptimeMillis: Long, val outcome: String)

    /** Why [attempt] may not be delivered: [DUPLICATE] when it was accepted before, [FENCED] when it was fenced; null otherwise. */
    fun refusal(attempt: String): String? = when {
        attempt in fenced -> FENCED
        accepted.any { it.attempt == attempt } -> DUPLICATE
        else -> null
    }

    /** This record with [attempt] accepted for the command [tag] at [atMillis]; the caller checked [refusal] first. */
    fun accept(attempt: String, tag: String, atMillis: Long): BenchmarkRecord {
        check(refusal(attempt) == null) { "An attempt is accepted once, and never once fenced" }
        return copy(accepted = accepted + Accepted(attempt, tag, atMillis, commands + 1), commands = commands + 1)
    }

    /** This record with [attempt] fenced. */
    fun fence(attempt: String): BenchmarkRecord = if (attempt in fenced) this else copy(fenced = fenced + attempt)

    /** This record with [action] added, the oldest dropped past [MAX_ACTIONS]. */
    fun acted(action: Action): BenchmarkRecord = copy(actions = (actions + action).takeLast(MAX_ACTIONS))

    /** The accepted attempt [attempt], or null. */
    fun of(attempt: String): Accepted? = accepted.firstOrNull { it.attempt == attempt }

    /**
     * `benchmark-attempt`'s answer for [attempt]: `accepted tag=<t>`, or `not-accepted commands-since=<n>`, the commands
     * that the session took after its newest acceptance.
     */
    fun state(attempt: String): String {
        of(attempt)?.let { return "accepted tag=${it.tag}" }
        val newest = accepted.lastOrNull()?.command ?: 0
        return "not-accepted commands-since=${commands - newest}"
    }

    /** `benchmark-actions`' answer: the actions from [since] on, each as `<attempt>:<kind>:<uptime>:<outcome>`, by kinds and times only. */
    fun actionsText(since: Long?): String {
        val shown = actions.filter { since == null || it.uptimeMillis >= since }
        return "actions=${shown.size} " + shown.joinToString(",") { "${it.attempt}:${it.kind}:${it.uptimeMillis}:${it.outcome}" }.ifEmpty { "none" }
    }

    override fun toString(): String = "BenchmarkRecord(accepted=${accepted.size}, commands=$commands, fenced=${fenced.size}, actions=${actions.size})"

    companion object {
        const val DUPLICATE = "duplicate-attempt"
        const val FENCED = "fenced"
        const val PERFORMED = "performed"
        const val DROPPED = "dropped=fenced"
        const val MAX_ACTIONS = 2_000

        /** The record in the session's own settings. */
        val KEY = SettingKey("benchmark-record", serializer(), BenchmarkRecord())
    }
}
