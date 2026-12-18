package dev.kestrel.eval.run

import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.hook.Hooks

/**
 * "The run sent no request" (main spec 22.9.2; plan 8I, change 14 and M5), the one rule that excuses the owner's scan for a
 * run ([Runner]) and that [dev.kestrel.eval.task.SentNoRequest] checks: by `requests-check` over the run's own ledger,
 * which Kestrel began before its first command (plan 8F's fix 91), the run sent none only when the ledger was [begun] and
 * its conversations, at least one, could all be read, all hold runs, saw no act of the owner's and sent no request, as a
 * routine's replay. Any other answer, none included, counts as sent, so that nothing is excused without proof.
 */
object RequestLedger {
    internal data class Counts(val conversations: Int, val requests: Int, val withoutRuns: Int, val owner: Int, val unreadable: Int) {
        val complete: Boolean get() = conversations > 0 && withoutRuns == 0 && unreadable == 0
    }

    internal fun counts(answer: HookAnswer?): Counts? {
        fun count(key: String) = answer?.get(key)?.toIntOrNull()?.takeIf { it >= 0 }
        return Counts(
            count("conversations") ?: return null, count("requests") ?: return null, count("withoutRuns") ?: return null,
            count("owner") ?: return null, count("unreadable") ?: return null,
        )
    }

    fun sentNone(answer: HookAnswer?, begun: Boolean): Boolean = begun && counts(answer)?.let { it.complete && it.requests == 0 && it.owner == 0 } == true
}

/**
 * A run's ledger of requests (plan 8F's fix 91; plan 8I, Task 5): whether Kestrel began it before the run's first command
 * ([begun]), and whether the run sent no request by [RequestLedger]'s rule, read once after the run's turns, so that the
 * run's check and the runner's excuse of the owner's scan read the same answer.
 */
class RunLedger {
    @Volatile
    var begun: Boolean = false

    private var sampled = false
    private var answer: HookAnswer? = null

    /** A trace must bracket a fresh read, never a verdict cached before the first counter sample. */
    @Synchronized
    internal fun snapshot(hooks: Hooks): HookAnswer? {
        val current = if (begun) quietly { hooks.requestsCheck() } else null
        if (!sampled) {
            answer = current
            sampled = true
        }
        return current
    }

    /** All verdicts use the first read, including a failed or absent answer. */
    @Synchronized
    fun sentNone(hooks: Hooks): Boolean = RequestLedger.sentNone(if (sampled) answer else snapshot(hooks), begun)

    override fun toString(): String = "RunLedger(begun=$begun, read=$sampled)"
}
