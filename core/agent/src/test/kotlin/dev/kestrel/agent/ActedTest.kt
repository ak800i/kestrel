package dev.kestrel.agent

import dev.kestrel.agent.goal.TraceEntry
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whether a run did something that can change the phone (spec 14.5), also when its ledger has no words for it. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActedTest {
    private val form = ScreenBuilder.screen("com.example.notes", "Notes") { button("Pin note", 600) }
    private val untitled = ScreenBuilder.screen("com.example.notes") { text("Pinned", 600) }
    private val tap = call("tap", "Pin note", "Button", null, "reason" to "Pinning the note", "category" to "reading")
    private val fail = call("fail", null, null, null, "reason" to "Stopped")

    private fun acted(harness: Harness) = harness.goal.traces.count { it == TraceEntry.Acted }

    @Test
    fun aTapToAScreenWithoutATitleActedAlthoughTheLedgerHasNoLine() = runTest {
        val harness = Harness(form, listOf(tap, fail))
        harness.screen.onTap("Pin note", untitled)

        val report = harness.run("Pin the note")

        assertEquals(emptyList<String>(), report.ledger)
        assertTrue(report.acted)
        assertEquals(1, acted(harness))
    }

    @Test
    fun aRunThatOnlyLookedOrWhoseTapFailedDidNotAct() = runTest {
        val looked = Harness(Screens.chats(), listOf(call("scroll", null, null, null, "direction" to "down", "reason" to "Looking", "category" to "reading"), fail))
        assertFalse(looked.run("Find it").acted)

        val failed = Harness(form, listOf(tap, fail))
        failed.screen.outcome = { ActionOutcome(done = it !is ScreenAction.Tap, method = "fake") }
        assertFalse(failed.run("Pin the note").acted)
        assertEquals(0, acted(failed))
    }

    // "Stop" while the app reacts to a press: Android has the press already, so the report must not say that nothing changed.
    @Test
    fun aStopWhileAPressWaitsForTheAppsReactionCountsAsActed() = runTest {
        val harness = Harness(form, listOf(tap, fail))
        harness.screen.beforeAct = { CompletableDeferred<Unit>().await() }
        val run = launch { harness.run("Pin the note") }
        runCurrent()

        run.cancel(TaskCancellation(EndReason.CANCELLED))
        run.join()

        assertTrue(harness.reports.single().acted)
    }
}
