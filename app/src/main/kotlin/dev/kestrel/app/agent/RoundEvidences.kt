package dev.kestrel.app.agent

import dev.kestrel.screen.act.Touch
import dev.kestrel.screen.act.TouchOrigin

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
         * Each touch that the watcher classified, Kestrel's own too, as what made it: for the owner's touches `o` (a finger),
         * `i` (an injected touch), `a` or `g` (a click or a gesture of another accessibility service) or `s` (a signal
         * without an input event), for Kestrel's own `c` (its click) or `k` (its gesture). Then the time since Kestrel's last node action returned, the
         * time from the touch's own event until the watcher got it, and for Kestrel's click after `@` the time from its return
         * to Android's note of it, in ms (`-` when unknown or still running): the newest [MAX_TIMES] only, times and kinds
         * only.
         */
        @Synchronized
        fun classified(touch: Touch) {
            val kind = when (touch.origin) {
                TouchOrigin.FINGER -> "o"
                TouchOrigin.GESTURE -> if (touch.owner) "g" else "k"
                TouchOrigin.INJECTED -> "i"
                TouchOrigin.CLICK_NOTE -> if (touch.owner) "a" else "c"
                TouchOrigin.SIGNAL -> "s"
            }
            val afterReturn = if (kind == "c") "@${touch.afterReturnMillis ?: "-"}" else ""
            times.addLast("$kind${touch.sinceNodeActionMillis ?: "-"}/${touch.lagMillis ?: "-"}$afterReturn")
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
