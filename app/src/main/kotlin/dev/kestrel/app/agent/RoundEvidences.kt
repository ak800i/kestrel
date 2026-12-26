package dev.kestrel.app.agent

import dev.kestrel.screen.act.OwnActions
import dev.kestrel.screen.act.Touch

/**
 * What the debug hooks read of the newest [MAX] rounds, by the command that started each (plan 6B-basefix; design 14.4
 * of sub-project 7): the owner's touches that the watcher reported during the round, how many of them were signals
 * without a finger (branch B's, or a gesture of Kestrel's that a touch cancelled), and what the round's witness
 * observed. Only the debug hooks install it (`AppGoalEnvironment.evidences`), so a release build records none of it.
 * toString prints only counts.
 */
internal class RoundEvidences {
    /** Command [command]'s round as the hooks read it. */
    data class Evidence(val touches: Int = 0, val signals: Int = 0, val witness: TaskEvidence = TaskEvidence(), val touchTimes: String? = null)

    /** One round while it runs: its touch collector counts, and its witness observes. */
    class Round internal constructor(private val witness: TaskWitness) {
        @Volatile
        var touches = 0
            private set

        @Volatile
        var signals = 0
            private set

        fun touched(signal: Boolean) {
            touches++
            if (signal) signals++
        }

        private val times = ArrayDeque<String>()

        /**
         * Each touch that the watcher classified, Kestrel's own too, as its decision (`o` the owner's, `c` a credit's, `k`
         * Kestrel's by another rule, `s` a signal without an input event), the time since Kestrel's last node action
         * returned, the time from the touch's own event until the watcher got it, and for a credited touch after `@` the
         * time from its click's return to the touch, in ms (`-` when unknown or still running): the newest [MAX_TIMES]
         * only, times and kinds only.
         */
        @Synchronized
        fun classified(touch: Touch) {
            val decision = when {
                touch.deviceId == OwnActions.SIGNAL_DEVICE -> "s"
                touch.owner -> "o"
                touch.credited -> "c"
                else -> "k"
            }
            val afterReturn = if (touch.credited) "@${touch.afterReturnMillis ?: "-"}" else ""
            times.addLast("$decision${touch.sinceNodeActionMillis ?: "-"}/${touch.lagMillis ?: "-"}$afterReturn")
            while (times.size > MAX_TIMES) times.removeFirst()
        }

        @Synchronized
        fun evidence(): Evidence = Evidence(touches, signals, witness.evidence, times.joinToString(",").ifEmpty { "none" })
    }

    private val rounds = LinkedHashMap<Int, Round>()

    /** Command [command]'s round starts with [witness]; a resumed goal's next round has its own command. */
    @Synchronized
    fun start(command: Int, witness: TaskWitness): Round {
        val round = Round(witness)
        rounds.remove(command)
        rounds[command] = round
        while (rounds.size > MAX) rounds.remove(rounds.keys.first())
        return round
    }

    /** Command [command]'s round, among the newest [MAX], or null. */
    @Synchronized
    fun of(command: Int): Evidence? = rounds[command]?.evidence()

    override fun toString(): String = "RoundEvidences(${rounds.size})"

    companion object {
        const val MAX = 16
        const val MAX_TIMES = 32
    }
}
