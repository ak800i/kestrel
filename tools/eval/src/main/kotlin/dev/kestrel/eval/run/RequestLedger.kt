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
    /** requests-check's counts, in the order in which [sentNone] reads them. */
    private val COUNTS = listOf("conversations", "requests", "withoutRuns", "owner", "unreadable")

    fun sentNone(answer: HookAnswer?, begun: Boolean): Boolean {
        if (!begun || answer == null) return false
        val counts = COUNTS.map { answer[it]?.toIntOrNull() ?: return false }
        return counts.first() >= 1 && counts.drop(1).all { it == 0 }
    }
}

/**
 * A run's ledger of requests (plan 8F's fix 91; plan 8I, Task 5): whether Kestrel began it before the run's first command
 * ([begun]), and whether the run sent no request by [RequestLedger]'s rule, read once after the run's turns, so that the
 * run's check and the runner's excuse of the owner's scan read the same answer.
 */
class RunLedger {
    @Volatile
    var begun: Boolean = false

    private var sentNone: Boolean? = null

    /** Whether the run sent no request: `requests-check` read through [hooks] once, and only when the ledger was [begun]. */
    @Synchronized
    fun sentNone(hooks: Hooks): Boolean = sentNone ?: RequestLedger.sentNone(if (begun) quietly { hooks.requestsCheck() } else null, begun).also { sentNone = it }

    override fun toString(): String = "RunLedger(begun=$begun, read=${sentNone != null})"
}
