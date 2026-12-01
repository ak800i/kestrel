package dev.kestrel.conversation.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.providers.chat.ImageType
import dev.kestrel.providers.chat.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The running runs' screenshots, in memory only (spec 22.2.1; plan 8B). */
class LiveScreenshotsTest {
    private val image = Part.Image(ImageType.PNG, byteArrayOf(1, 2, 3))

    private fun result(run: String, call: String, image: Part.Image?) =
        TurnEvent.ResultSent(run, call, 1, 1, "look_closer", CallStatus.DONE, "Result (step 1): look_closer sent a screenshot.", null, image != null, 10, image)

    private fun ended(run: String) = TurnEvent.RunEnded(run, EndReason.FINISHED, false, 1, 1, 0, 0, 0.0, TokenUsage.NONE)

    @Test
    fun aRunsScreenshotsStayUntilTheRunEnds() {
        val shots = LiveScreenshots()

        shots.seen(result("r1", "c1", image))
        shots.seen(result("r2", "c1", image))
        shots.seen(result("r1", "c2", null))

        assertSame(image, shots.image("r1", "c1"))
        assertNull(shots.image("r1", "c2"))
        shots.seen(ended("r1"))
        assertNull(shots.image("r1", "c1"))
        assertSame(image, shots.image("r2", "c1"))
    }

    // Spec 13.5: its text form gives only a count.
    @Test
    fun itsTextFormGivesOnlyACount() {
        val shots = LiveScreenshots()
        shots.seen(result("r1", "c1", image))

        assertEquals("LiveScreenshots(images=1)", shots.toString())
    }
}
