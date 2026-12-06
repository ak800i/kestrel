package dev.kestrel.agent

import dev.kestrel.agent.loop.TaskRun
import dev.kestrel.agent.port.TaskLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Kestrel's agent (design D1; spec 11): [run] carries out one task to its end and hands its report to `report` exactly
 * once on every path (review A M14). A cancellation (a touch, "stop", a new task after "stop", the end of a long pause)
 * arrives as a CancellationException: the agent then builds its report from what it had done inside NonCancellable,
 * hides the numbers that it may have shown, calls `report`, and rethrows (D24, D32 items 1 and 4). The task's vault is
 * cleared in every case (spec 12.6).
 *
 * Before the report, on every path, the run's use goes to the context's recorder (spec 22.8.2; plan 8H, "Changes to the
 * design" 23): in a coroutine of the agent's own scope on [recording], a dispatcher of its own (`Dispatchers.IO`; a test
 * that drives its own time gives its own), awaited in the run's own coroutine at most [RECORD_BOUND_MILLIS], so that a
 * recording that blocks its thread never holds back the report. A recording that fails or passes the bound is logged by
 * its class and changes neither the report nor the end.
 */
class Agent(
    private val ports: AgentPorts,
    private val settings: AgentSettings,
    recording: CoroutineDispatcher = Dispatchers.IO,
) {
    // The recordings of this agent's runs; a recording that never returns keeps only its own thread.
    private val recordings = CoroutineScope(SupervisorJob() + recording + CoroutineName("kestrel-run-use"))

    suspend fun run(task: TaskRequest, report: (TaskReport) -> Unit) {
        val run = TaskRun(ports, settings, task)
        var reported = false
        val once: (TaskReport) -> Unit = {
            if (!reported) {
                reported = true
                report(it)
            }
        }
        try {
            val result = run.run()
            withContext(NonCancellable) { end(run, result, once) }
        } catch (e: CancellationException) {
            val cancellation = e as? TaskCancellation
            withContext(NonCancellable) { end(run, run.cancelled(cancellation?.reason ?: EndReason.CANCELLED, cancellation?.interruption), once) }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable) { end(run, run.cancelled(EndReason.KESTREL_ERROR), once) }
            throw e
        } finally {
            run.close()
        }
    }

    private suspend fun end(run: TaskRun, result: TaskReport, report: (TaskReport) -> Unit) {
        try {
            ports.screen.hideBadges()
        } catch (e: Exception) {
            // The report matters more than the numbers' overlay, which the screen layer removes with the task anyway.
        }
        run.recordEnd(result)
        recordUse(run, result)
        run.logEnd(result)
        report(result)
    }

    // The run's use, built here from the run's own state and recorded on the agent's scope within the bound.
    private suspend fun recordUse(run: TaskRun, result: TaskReport) {
        val failure = try {
            val use = run.use(result)
            val recording = recordings.async { ports.guidance.uses.record(use) }
            val done = withTimeoutOrNull(RECORD_BOUND_MILLIS) { recording.await() }
            if (done == null) {
                recording.cancel()
                TIMED_OUT
            } else {
                null
            }
        } catch (e: Exception) {
            e.javaClass.name
        }
        failure?.let { run.log(TaskLog.Kind.ERROR, "uses: $it") }
    }

    override fun toString(): String = "Agent"

    companion object {
        /** How long the end of a run waits at most for its use to be recorded (plan 8H, "Changes to the design" 23). */
        const val RECORD_BOUND_MILLIS = 5_000L

        /** The activity log's word for a recording that passed the bound. */
        const val TIMED_OUT = "timed out"
    }
}
