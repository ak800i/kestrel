package dev.kestrel.agent

import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppErrorDialogTest {
    private val replies = listOf(call("fail", null, null, null, "reason" to "Done testing."))

    private fun dialog(id: Int = 1, wait: Boolean = true) = ScreenBuilder("android", "Fixtures isn't responding", id).apply {
        button("Close app", 300, "aerr_close")
        if (wait) button("Wait", 450, "aerr_wait")
    }.build()

    @Test
    fun waitPassesThePauseGateAndTheTaskContinuesOnTheRecoveredScreen() = runTest {
        val harness = Harness(dialog(), replies)
        harness.owner.gates += Gate.RESUMED
        harness.screen.onTap("Wait", Screens.chats())
        var paused = false
        harness.screen.beforeAct = { paused = harness.owner.gates.isNotEmpty() }

        val report = harness.run("Read the chat")

        assertEquals(EndReason.FAILED_BY_MODEL, report.end)
        assertFalse(paused)
        val tap = harness.screen.actions.single() as ScreenAction.Tap
        assertEquals("Wait", tap.expect.label)
        assertFalse(tap.guard!!(dialog(wait = false)))
    }

    @Test
    fun aThirdDialogEndsTheTaskWithoutPressingCloseOrBack() = runTest {
        val harness = Harness(dialog(), replies)
        var id = 1
        harness.screen.on({ _, _ -> true }) { dialog(++id) }

        val report = harness.run("Read the chat")

        assertEquals(EndReason.NOT_RESPONDING, report.end)
        assertEquals(listOf("Wait", "Wait"), harness.screen.actions.map { (it as ScreenAction.Tap).expect.label })
        assertTrue(harness.model.requests.isEmpty())
    }

    @Test
    fun noWaitButtonMeansNoPressAndNoModelChoice() = runTest {
        val harness = Harness(dialog(wait = false), replies)

        val report = harness.run("Read the chat")

        assertEquals(EndReason.NOT_RESPONDING, report.end)
        assertTrue(harness.screen.actions.isEmpty())
        assertTrue(harness.model.requests.isEmpty())
    }
}
