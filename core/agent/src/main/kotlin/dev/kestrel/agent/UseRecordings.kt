package dev.kestrel.agent

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.job

/**
 * The recordings of the runs' uses (spec 22.8.2; plan 8H, "Changes to the design" 23), one for the whole app, which every
 * [Agent] starts its run's recording on, on [dispatcher], a dispatcher of their own (`Dispatchers.IO`; a test that drives
 * its own time gives its own). A run waits for its recording at most [Agent.RECORD_BOUND_MILLIS] and then cancels it, but
 * a recording that blocks its thread, as the store's write in its transaction does, goes on until that write returns, so
 * [running] counts it until then (gate 8H-3): a check that the owner's store is no longer written, such as the device
 * tests' OwnerStoreGuard, reads it here, in the one place that knows every recording.
 */
class UseRecordings(dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    // A recording that never returns keeps only its own thread.
    private val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineName("kestrel-run-use"))

    /** Starts [record] as a recording of its own. */
    fun start(record: suspend () -> Unit): Deferred<Unit> = scope.async { record() }

    /** Whether a recording still runs, also one that its run cancelled at the bound and whose write has not returned yet. */
    val running: Boolean get() = scope.coroutineContext.job.children.any { !it.isCompleted }
}
