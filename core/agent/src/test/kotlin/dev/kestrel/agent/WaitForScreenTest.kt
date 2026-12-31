package dev.kestrel.agent

import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.WaitEnd
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaitForScreenTest {
    private val stop = call("fail", null, null, null, "reason" to "Stop.")
    private val finish = call("finish", null, null, null, "summary" to "It changed.", "evidence" to listOf(mapOf("step" to 1)))

    private fun watch(condition: String = "appears", text: String = "Done", minutes: Int = 5) =
        call("wait_for_screen", null, null, null, "condition" to condition, "text" to text, "minutes" to minutes)

    private fun page(text: String) = Screens.app(Screens.MESSENGER, text)

    private fun Harness.observe() {
        owner.onWait = {
            it.comes()
            WaitEnd.CAME
        }
    }

    @Test
    fun aBurstOfEventsWakesOneCheckAndAStopReleasesTheDisplay() = runTest {
        val h = Harness(page("Working"), listOf(watch(), finish))
        h.observe()
        var reads = 0
        h.screen.onSnapshot = { if (h.screen.watching) reads++ }
        launch {
            delay(1_000)
            h.screen.current = page("Done")
            repeat(100) { h.screen.changes.value++ }
        }
        assertEquals(EndReason.FINISHED, h.run("Wait for it.").end)
        assertEquals(1_500, currentTime)
        assertEquals(3, reads)
        assertFalse(h.screen.watching)

        val cancelled = Harness(page("Working"), listOf(watch(), stop))
        cancelled.observe()
        val task = launch { cancelled.run("Wait for it.") }
        runCurrent()
        assertTrue(cancelled.screen.watching)
        task.cancelAndJoin()
        assertFalse(cancelled.screen.watching)
    }

    @Test
    fun redactedAndSensitiveLinesCannotTriggerTheWait() = runTest {
        for (label in listOf("Your verification code is 482913", "Personal")) {
            val page = page(label).let { it.copy(elements = it.elements.map { e -> e.copy(dataSensitive = label == "Personal") }) }
            val h = Harness(page, listOf(watch(text = label, minutes = 1), stop))
            h.observe()
            assertTrue("timed out" in h.runAndRead())
        }
    }

    @Test
    fun aSilentChangeIsReadPastTheCacheAndOnlyAStableWholeLabelCounts() = runTest {
        val h = Harness(page("Not Done"), listOf(watch(), finish))
        h.observe()
        launch {
            delay(1_000)
            h.screen.unreported = page("DONE")
        }
        val report = h.run("Wait for it.")
        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(5_500, currentTime)
        assertEquals(2, h.model.requests.size)
        assertTrue("DONE" in h.lastRequestText())
        assertEquals(1, h.owner.taken)
        assertNull(report.recording)
    }

    @Test
    fun addingOrRemovingTheWatchedNodeIsNotByItselfNavigation() = runTest {
        val before = page("Export")
        val after = Screens.app(Screens.MESSENGER, "Export", "Done")
        for ((start, changed, condition) in listOf(Triple(before, after, "appears"), Triple(after, before, "disappears"))) {
            val h = Harness(start, listOf(watch(condition), finish))
            h.owner.onWait = {
                h.screen.current = changed
                it.comes()
                WaitEnd.CAME
            }
            assertEquals(EndReason.FINISHED, h.run("Wait for it.").end)
        }
    }

    @Test
    fun disappearanceNeedsAStartingLabelAndANewReadablePage() = runTest {
        val h = Harness(page("Processing"), listOf(watch("disappears", "processing"), finish))
        h.owner.onWait = {
            h.screen.current = page("Ready")
            it.comes()
            WaitEnd.CAME
        }
        assertEquals(EndReason.FINISHED, h.run("Wait for it.").end)
        val absent = Harness(page("Ready"), listOf(watch("disappears", "processing"), stop))
        assertEquals("wait_for_screen~failed,fail", StepNote.wire(absent.run("Wait for it.").path))
        assertTrue(absent.owner.waits.isEmpty())
    }

    @Test
    fun onlyOneControlOfTheRightStateCounts() = runTest {
        fun buttons(enabled: Boolean, copies: Int) = ScreenBuilder.screen(Screens.MESSENGER) {
            text("Next", 100)
            repeat(copies) { button("Next", 350 + 120 * it) }
        }.let { s -> s.copy(elements = s.elements.map { if (it.clickable) it.copy(enabled = enabled) else it }) }
        for (enabled in listOf(true, false)) {
            val h = Harness(buttons(!enabled, 1), listOf(watch(if (enabled) "enabled" else "disabled", "Next"), finish))
            h.observe()
            val start = currentTime
            launch {
                delay(1_000)
                h.screen.current = buttons(enabled, 1)
            }
            assertEquals(EndReason.FINISHED, h.run("Wait for the control.").end)
            assertEquals(5_500, currentTime - start)
        }
        val two = Harness(buttons(true, 2), listOf(watch("enabled", "Next"), stop))
        two.observe()
        assertTrue("timed out" in two.runAndRead())
    }

    private suspend fun Harness.runAndRead(): String {
        run("Wait for it.")
        return lastRequestText()
    }

    @Test
    fun aDifferentWindowOrPageInterruptsWithoutShowingItOrReopeningAnything() = runTest {
        val start = page("Processing")
        val another = page("Done")
        val differentWindow = another.copy(windows = another.windows.map { it.copy(id = it.id + 7) })
        for (changed in listOf(Screens.app("example.other", "Done"), differentWindow, Screens.chats(), null)) {
            val h = Harness(start, listOf(watch(), stop))
            h.owner.onWait = {
                h.screen.current = changed
                it.comes()
                WaitEnd.CAME
            }
            assertEquals(EndReason.INTERRUPTED, h.run("Wait for it.").end)
            assertEquals(1, h.model.requests.size)
            assertTrue(h.screen.actions.isEmpty())
        }
    }

    @Test
    fun neitherATimeoutNorAnEarlyEndNorAStaleMatchProvesTheStep() = runTest {
        for (end in listOf(WaitEnd.TIME, WaitEnd.GO_ON, WaitEnd.CAME)) {
            val h = Harness(page("Done"), listOf(watch(), finish, stop))
            h.owner.onWait = {
                if (end == WaitEnd.CAME) it.comes()
                h.screen.current = page("Working")
                end
            }
            assertEquals(EndReason.FAILED_BY_MODEL, h.run("Wait for it.").end)
            assertEquals(1, h.owner.taken)
            assertTrue("Working" in h.requestText(1))
            assertTrue("finish failed" in h.lastRequestText())
        }
    }

    @Test
    fun theSecondGateInvalidatesAMatchWhenACallCameAtHandback() = runTest {
        val h = Harness(page("Done"), listOf(watch(), stop))
        h.owner.onWait = {
            it.comes()
            h.owner.gates += listOf(Gate.GO, Gate.RESUMED)
            WaitEnd.CAME
        }
        assertEquals(EndReason.INTERRUPTED, h.run("Wait for it.").end)
        assertEquals(1, h.owner.taken)
        assertTrue(h.screen.actions.isEmpty())
    }

    @Test
    fun aWaitCannotReadTheOwnersAppWhenHeSpokeDuringAnotherWait() = runTest {
        val time = call("wait_for_time", null, null, null, "seconds" to 30)
        val h = Harness(page("Working"), listOf(time, watch(), stop))
        h.owner.onWait = {
            h.screen.current = Screens.app("example.other", "Nothing here")
            WaitEnd.SPOKE
        }
        assertTrue("wait_for_screen~refused" in StepNote.wire(h.run("Wait first.").path))
        assertEquals(1, h.owner.waits.size)
        assertTrue(h.screen.actions.isEmpty())
        assertFalse("Nothing here" in h.lastRequestText())
    }

    @Test
    fun aRefusedLongWaitDoesNotLogTheRequestedLabel() = runTest {
        val h = Harness(page("Working"), listOf(watch(text = "PrivateLabel", minutes = 61), stop))
        assertTrue("at most 60" in h.runAndRead())
        assertTrue(h.owner.waits.isEmpty())
        assertFalse(h.log.entries.any { "PrivateLabel" in it.second })
    }
}
