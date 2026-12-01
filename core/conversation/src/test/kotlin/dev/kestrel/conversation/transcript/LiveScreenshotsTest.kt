package dev.kestrel.conversation.transcript

import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.ConversationId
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

    private val open = ConversationId("0123456789abcdef0123456789abcdef")

    @Test
    fun aRunsScreenshotsStayUntilTheRunEnds() {
        val shots = LiveScreenshots()

        shots.sent(open, result("r1", "c1", image))
        shots.sent(open, result("r2", "c1", image))
        shots.sent(open, result("r1", "c2", null))

        assertSame(image, shots.image("r1", "c1"))
        assertNull(shots.image("r1", "c2"))
        shots.ended("r1")
        assertNull(shots.image("r1", "c1"))
        assertSame(image, shots.image("r2", "c1"))
    }

    // Spec 22.2.1: no screenshot outlives its conversation's close, a switch or a deletion, also when its run's end comes
    // later (review M1 of plan 8B's Task 2).
    @Test
    fun aConversationsCloseLetsGoOfItsRunsScreenshots() {
        val shots = LiveScreenshots()
        val other = ConversationId("fedcba9876543210fedcba9876543210")
        shots.sent(open, result("r1", "c1", image))
        shots.sent(other, result("r2", "c1", image))

        shots.closed(open)

        assertNull(shots.image("r1", "c1"))
        assertSame(image, shots.image("r2", "c1"))
    }

    // Spec 22.2.1 (review M2 of plan 8B): the screenshots in memory stay within their budget of bytes, the oldest going
    // first, so a long run of look_closer keeps only its newest; a row whose image went says "Screenshot sent".
    @Test
    fun theOldestScreenshotsGoOnceTheirBytesPassTheBudget() {
        val shots = LiveScreenshots(maxBytes = 7)
        fun shot(size: Int) = Part.Image(ImageType.PNG, ByteArray(size))
        val first = shot(3)
        val second = shot(3)
        val third = shot(3)

        shots.sent(open, result("r1", "c1", first))
        shots.sent(open, result("r1", "c2", second))
        shots.sent(open, result("r1", "c3", third))
        shots.sent(open, result("r2", "c1", shot(8)))

        assertNull(shots.image("r1", "c1"))
        assertSame(second, shots.image("r1", "c2"))
        assertSame(third, shots.image("r1", "c3"))
        assertNull(shots.image("r2", "c1"))
        shots.ended("r1")
        shots.sent(open, result("r3", "c1", first))
        assertSame(first, shots.image("r3", "c1"))
    }

    // Spec 13.5: its text form gives only a count.
    @Test
    fun itsTextFormGivesOnlyACount() {
        val shots = LiveScreenshots()
        shots.sent(open, result("r1", "c1", image))

        assertEquals("LiveScreenshots(images=1)", shots.toString())
    }
}
