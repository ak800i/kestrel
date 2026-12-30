package dev.kestrel.app

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.conversation.InputIds
import dev.kestrel.app.debug.CustomizationHookAnswers
import dev.kestrel.app.debug.OwnerStoreSnapshots
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.conversation.model.OwnerInput
import dev.kestrel.devicetest.GuardedOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Keeps the owner's store of customizations as stored around a device test (plan 8H, "Changes to the design" 19; spec
 * 22.9.1; AGENTS.md: no device test changes the owner's memory, skills or routines). [OwnerStoreRunnerBuilder] makes it
 * the outermost rule of every `:app` device test, so no class can leave it out.
 *
 * Before the test, once Kestrel's start has converted the owner's old memory and restored the conversation, it writes
 * every row of the owner's four customization tables, still encrypted, to [OwnerStoreSnapshots]' file with the run's id
 * (the instrumentation argument `kestrelRunId`, which `scripts\connected-test.ps1` passes), through the process's one
 * `KestrelDatabase`, so that Room's invalidation reaches the graph's flows; it builds no graph of its own. It fails the
 * test before its body when there is no run id, when a snapshot is there already, or when the rows cannot be read or
 * written. After the test, once the graph's conversation has no running goal round and no command whose end still writes
 * the store, its pin's release and the learning loop's upkeep after the goal's end, and no run's use is still being
 * recorded (within [ROUND_DEADLINE_MILLIS]; a
 * round that still runs then is stopped as the owner's stop does, and the test fails), it puts the rows back in one
 * transaction, reads them again, and deletes the file only after that check. A round that runs on after the stop leaves
 * the snapshot for the script, which puts it back once the test's process has ended.
 *
 * Its failures name fixed words, run ids and classes only, never a row; a failure after the test is added to the test's
 * own failure as suppressed, never in its place, except after a skipped test, whose skip it replaces, with the skip
 * suppressed, so that JUnit reports it ([GuardedOutcome]).
 */
class OwnerStoreGuard internal constructor(
    private val snapshots: () -> OwnerStoreSnapshots,
    private val run: () -> String?,
    private val rounds: GoalRounds,
    private val roundDeadlineMillis: Long = ROUND_DEADLINE_MILLIS,
) : TestRule {
    /** The owner's store, the run's id and the goal rounds of the instrumentation's process. */
    constructor() : this(
        { OwnerStoreSnapshots.of(InstrumentationRegistry.getInstrumentation().targetContext) },
        { InstrumentationRegistry.getArguments().getString(RUN_ARGUMENT) },
        GraphRounds,
    )

    /**
     * Kestrel's goal work in the graph's conversation, which may write the owner's store while it runs: the goal rounds,
     * the ends of the commands whose goals ended (gate 8H-2), whose pins' release and learning upkeep write the store
     * after the goal has left the conversation's view, and the recordings of the runs' uses, which a run stops waiting for
     * at its bound while their write in the store's transaction goes on (gate 8H-3).
     */
    interface GoalRounds {
        /** Returns once Kestrel's start has converted the owner's old memory and restored the conversation. */
        suspend fun settled()

        /** Whether a goal round runs, a command whose goal ended has not finished ending, or a run's use is still being recorded. */
        fun running(): Boolean

        /** Stops the running goal as the owner's "stop" does. */
        fun stop()
    }

    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val id = run()?.takeIf(OwnerStoreSnapshots.RUN::matches) ?: throw AssertionError(NO_RUN)
            val snapshot = snapshots()
            keep(snapshot, id)
            val failure = try {
                base.evaluate()
                null
            } catch (e: Throwable) {
                e
            }
            val after = try {
                putBack(snapshot, id)
            } catch (e: Throwable) {
                listOf(e)
            }
            GuardedOutcome.of(failure, after)?.let { throw it }
        }
    }

    private fun keep(snapshot: OwnerStoreSnapshots, run: String) {
        try {
            val settled = runBlocking { withTimeoutOrNull(SETTLE_MILLIS) { rounds.settled() } }
            if (settled == null) throw AssertionError("Kestrel's start did not restore the conversation within ${SETTLE_MILLIS / 1000} s, so the test did not run")
            snapshot.take(run)
        } catch (e: OwnerStoreSnapshots.Leftover) {
            throw AssertionError(e.message)
        } catch (e: AssertionError) {
            throw e
        } catch (e: Exception) {
            throw byClass("The owner's store could not be kept before the test, so the test did not run", e)
        }
    }

    // After the test: Kestrel's goal work ends first, so that none of it writes the owner's store after its rows went back.
    private fun putBack(snapshot: OwnerStoreSnapshots, run: String): List<Throwable> {
        val failures = mutableListOf<Throwable>()
        if (!endedWithin(roundDeadlineMillis)) {
            rounds.stop()
            if (!endedWithin(STOP_MILLIS)) {
                return listOf(AssertionError("Kestrel's goal work still ran after Kestrel stopped it, so the owner's store was not put back. ${OwnerStoreSnapshots.leftover(run)}"))
            }
            failures += AssertionError("Kestrel's goal work still ran $roundDeadlineMillis ms after the test, so Kestrel stopped it as the owner's stop does")
        }
        val restored = snapshot.restore(run)
        if (restored !is OwnerStoreSnapshots.Restore.Restored) {
            failures += AssertionError("The owner's store was not put back after the test (${CustomizationHookAnswers.ownerStoreRestored(restored)}). ${OwnerStoreSnapshots.leftover(run)}")
        }
        return failures
    }

    // Whether Kestrel's goal work ended within [millis], polled as a condition.
    private fun endedWithin(millis: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + millis
        while (rounds.running()) {
            if (SystemClock.elapsedRealtime() >= deadline) return false
            Thread.sleep(POLL_MILLIS)
        }
        return true
    }

    // A failure by its class and stack, without its message, which could name what it read.
    private fun byClass(text: String, cause: Exception): AssertionError =
        AssertionError("$text (${cause.javaClass.simpleName})").apply { stackTrace = cause.stackTrace }

    // The graph's conversation in the instrumentation's process, which is Kestrel's: a goal round runs while the goal is in
    // a round's phase, a command's end runs from the goal's end until the conversation has handed it to the round's
    // customizations and their release of its pin and upkeep have ended (gate 8H-2), and a run's use is recorded until its
    // write has returned, also after the run stopped waiting for it at its bound (gate 8H-3).
    private object GraphRounds : GoalRounds {
        private val graph: AppGraph get() = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KestrelApplication).graph

        override suspend fun settled() = graph.conversations.awaitRestored()

        override fun running(): Boolean =
            graph.conversations.view.value.goal in ROUND_PHASES ||
                graph.conversations.commandsEnding ||
                graph.roundCustomizations.ending ||
                graph.useRecordings.running

        override fun stop() = graph.conversations.submit(OwnerInput(InputIds.next(), InputChannel.VOICE, InputIntent.Stop, System.currentTimeMillis()))
    }

    companion object {
        /** How long a goal round may still run after the test before the guard stops it. */
        const val ROUND_DEADLINE_MILLIS = 30_000L

        /** The instrumentation argument that holds the run's id. */
        const val RUN_ARGUMENT = "kestrelRunId"

        private const val STOP_MILLIS = 10_000L
        private const val SETTLE_MILLIS = 60_000L
        private const val POLL_MILLIS = 100L

        // The goal's phases in which its round runs: a lock or a call pauses the round, which waits at its gate, while a
        // limit, a touch or a restart ended it (GoalHold).
        private val ROUND_PHASES = setOf(GoalPhase.ACTING, GoalPhase.ASKING, GoalPhase.HANDED_OVER, GoalPhase.WAITING, GoalPhase.PAUSED)

        private const val NO_RUN = "The device tests run only through scripts\\connected-test.ps1, which passes the run's id as the instrumentation " +
            "argument $RUN_ARGUMENT, under which OwnerStoreGuard keeps the owner's store"
    }
}
