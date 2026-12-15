package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.waitUntil
import dev.kestrel.eval.hook.HookError
import dev.kestrel.eval.hook.HookLost
import dev.kestrel.eval.hook.HookSilent
import dev.kestrel.eval.hook.Hooks
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Decision 24's quiescence before an attempt is evaluated (plan 9B, R3-2): it fences the attempt first, so that no stale
 * delivery or delayed action of it can act any more, stops its run when it has not ended, ends the attempt's bridge job
 * and checks that none of its processes is left, and reads `benchmark-quiesce` until `quiet=yes`, all within [BOUND].
 * [quiesce] answers the quiet time, the device's uptime; any fact that it cannot establish ends it with [BenchmarkAbort].
 */
class BenchmarkQuiesce(private val hooks: Hooks, private val clock: Clock, private val jobs: BridgeJobs) {
    fun quiesce(session: String, attempt: String, bridgeJob: Long?): Long {
        guarded("the fence of $attempt could not be written") {
            if (hooks.benchmarkFence(session, attempt)["fenced"] != attempt) throw HookError("not fenced")
        }
        val first = guarded("the run of $attempt could not be read") { hooks.benchmarkQuiesce(session, attempt) }
        if (first["run"] != ENDED) guarded("the run of $attempt could not be stopped") { hooks.goalControl(STOP) }
        if (bridgeJob != null) {
            jobs.end(bridgeJob)
            val left = jobs.left(bridgeJob)
            if (left.isNotEmpty()) throw BenchmarkAbort("process(es) ${left.joinToString(",")} of the bridge job $bridgeJob are left (plan 9B, R3-2).")
        }
        var uptime: Long? = first.takeIf { it["quiet"] == YES }?.get("uptimeMs")?.toLongOrNull()
        if (uptime == null) {
            clock.waitUntil(BOUND, EVERY) {
                val answer = guarded("the run of $attempt could not be read") { hooks.benchmarkQuiesce(session, attempt) }
                uptime = answer.takeIf { it["quiet"] == YES }?.get("uptimeMs")?.toLongOrNull()
                uptime != null
            }
        }
        return uptime ?: throw BenchmarkAbort("the run of $attempt did not become quiet within ${BOUND.inWholeSeconds} s (plan 9B, R3-2).")
    }

    private fun <T> guarded(fact: String, read: () -> T): T = try {
        read()
    } catch (e: HookError) {
        throw BenchmarkAbort("$fact: ${e.message} (plan 9B, R3-2).")
    } catch (e: HookLost) {
        throw BenchmarkAbort("$fact: ${e.message} (plan 9B, R3-2).")
    } catch (e: HookSilent) {
        throw BenchmarkAbort("$fact: ${e.message} (plan 9B, R3-2).")
    }

    companion object {
        val BOUND: Duration = 90.seconds
        private val EVERY: Duration = 2.seconds
        private const val YES = "yes"
        private const val ENDED = "ended"
        private const val STOP = "stop-typed"
    }
}
