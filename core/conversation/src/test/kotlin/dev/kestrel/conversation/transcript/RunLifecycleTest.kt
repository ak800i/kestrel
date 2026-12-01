package dev.kestrel.conversation.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.testing.MemoryTranscript
import dev.kestrel.providers.chat.ImageType
import dev.kestrel.providers.chat.Part
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The runs of Kestrel's process as the transcript follows them (spec 22.2.1 and 22.2.4; plan 8B). */
class RunLifecycleTest {
    private val open = ConversationId("0123456789abcdef0123456789abcdef")
    private val other = ConversationId("fedcba9876543210fedcba9876543210")
    private val image = Part.Image(ImageType.PNG, byteArrayOf(1, 2, 3))
    private val archive = MemoryTranscript { setOf(open.value, other.value) }
    private val store = TranscriptStore(archive)
    private val reported = mutableListOf<String>()
    private val runs = RunLifecycle(store, { 9_000 }, { what, _ -> reported += what })

    private fun started(run: String) = TranscriptEvent.Run(TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.COMMAND, "copilot", "light", "versatile"))

    private fun ended(run: String) = TranscriptEvent.Run(TurnEvent.RunEnded(run, EndReason.FINISHED, false, 0, 0, 0, 0, 0.0, TokenUsage.NONE))

    private fun result(run: String, call: String) =
        TranscriptEvent.Run(TurnEvent.ResultSent(run, call, 1, 1, "look_closer", CallStatus.DONE, "Result (step 1): look_closer sent a screenshot.", null, true, 10, image))

    // A run lives from its start to its end, and its screenshots go with its end.
    @Test
    fun aRunLivesFromItsStartToItsEndAndItsScreenshotsGoWithIt() {
        runs.event(open, open = true, started("r1"))
        runs.event(open, open = true, result("r1", "c1"))

        assertEquals(setOf("r1"), runs.running())
        assertSame(image, runs.image("r1", "c1"))
        runs.event(open, open = true, ended("r1"))
        assertTrue(runs.running().isEmpty())
        assertNull(runs.image("r1", "c1"))
    }

    // Only the open conversation's runs keep their screenshots, and a close lets go of its runs' screenshots, while the
    // run itself still lives until its end comes.
    @Test
    fun onlyTheOpenConversationsRunsKeepScreenshotsAndACloseLetsGoOfThem() {
        runs.event(other, open = false, started("r2"))
        runs.event(other, open = false, result("r2", "c1"))
        runs.event(open, open = true, started("r1"))
        runs.event(open, open = true, result("r1", "c1"))

        assertNull(runs.image("r2", "c1"))
        runs.closed(open)
        assertNull(runs.image("r1", "c1"))
        assertEquals(setOf("r1", "r2"), runs.running())
    }

    // A run that the end of an earlier process cut gets its interrupted end; a run that this process runs keeps going.
    @Test
    fun closeCutEndsTheCutRunsButNotTheLiveOnes() = runTest {
        store.append(open, listOf(PendingEvent(open, 1, started("cut"), 1_000), PendingEvent(open, 1, started("live"), 2_000)))
        runs.event(open, open = true, started("live"))

        runs.closeCut(open, runs.running())

        val end = store.runs(open).single { it.kind == EventKind.RUN_ENDED }
        assertEquals("cut" to 9_000L, end.runId to end.atWall)
        assertTrue(reported.isEmpty())
    }

    // A store that fails leaves the runs as they are and is reported by its class.
    @Test
    fun aFailedCloseIsReportedAndStoresNothing() = runTest {
        store.append(open, listOf(PendingEvent(open, 1, started("cut"), 1_000)))
        archive.failingConversations += open.value

        runs.closeCut(open, emptySet())

        assertEquals(listOf("Ending the runs that a restart cut"), reported)
        assertTrue(store.runs(open).none { it.kind == EventKind.RUN_ENDED })
    }

    // Spec 13.5: its text form gives only counts.
    @Test
    fun itsTextFormGivesOnlyCounts() {
        runs.event(open, open = true, started("r1"))
        runs.event(open, open = true, result("r1", "c1"))

        assertEquals("RunLifecycle(running=1, LiveScreenshots(images=1))", runs.toString())
    }
}
