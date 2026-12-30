package dev.kestrel.voice.listen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A recording changes its way while it runs, and no word is lost (design spec, section 8.11). */
class ChangingFramesTest {
    // Each recording's frames are numbered: 1, 2, 3... for the first one, 101, 102... for the second one, and so on.
    private inner class FakeRecording(override val way: MicrophoneWay) : Recording {
        private var number = 100 * recordings.size
        var ready = 0
        var broken = false
        var closed = 0

        override val frames = object : FrameSource {
            override fun next(): FloatArray? {
                check(!broken) { "The microphone failed" }
                if (ready == 0) return null
                ready--
                return floatArrayOf((++number).toFloat())
            }

            override fun nanosToNextFrame() = number.toLong()
        }

        override fun close() {
            closed++
        }
    }

    private val recordings = mutableListOf<FakeRecording>()
    private val background = ArrayDeque<Runnable>()
    private val refused = mutableListOf<Pair<MicrophoneWay, Exception?>>()
    private val changed = mutableListOf<MicrophoneWay>()
    private var wanted = MicrophoneWay.USUAL
    private var failure: Exception? = null
    private var now = 0L

    private fun recording(way: MicrophoneWay) = FakeRecording(way).also { recordings += it }

    private val frames = ChangingFrames(
        recording(MicrophoneWay.USUAL),
        open = { way -> failure?.let { throw it } ?: recording(way) },
        wanted = { wanted },
        background = background::add,
        changed = { changed += it.way },
        refused = { way, error -> refused += way to error },
        clock = { now },
    )

    private fun next(): Int? = frames.next()?.single()?.toInt()

    private fun inBackground() {
        while (background.isNotEmpty()) background.removeFirst().run()
    }

    private fun toCall() {
        wanted = MicrophoneWay.CALL
        next()
        inBackground()
        recordings[1].ready = 1
        assertEquals(101, next())
        inBackground()
    }

    @Test
    fun theUsualRecordingGoesOnAloneWhileNothingElseIsWanted() {
        recordings[0].ready = 2

        assertEquals(listOf(1, 2, null), List(3) { next() })

        assertTrue("nothing runs beside the microphone", background.isEmpty())
        assertEquals(1, recordings.size)
    }

    @Test
    fun theFirstRecordingGoesOnUntilTheSecondHasAFrame() {
        recordings[0].ready = 3
        wanted = MicrophoneWay.CALL
        assertEquals("while the second one opens", 1, next())
        inBackground()
        assertEquals("while the second one has no frame", 2, next())
        assertEquals("the first one stays open", 0, recordings[0].closed)

        recordings[1].ready = 2
        assertEquals(listOf(101, 102), List(2) { next() })
        inBackground()

        assertEquals(listOf(MicrophoneWay.CALL), changed)
        assertEquals(listOf(1, 0), recordings.map { it.closed })
        assertEquals("the wait is the new recording's", 102L, frames.nanosToNextFrame())
    }

    @Test
    fun aChangeThatIsNoLongerWantedClosesTheSecondRecording() {
        recordings[0].ready = 9
        wanted = MicrophoneWay.CALL
        next()
        inBackground()
        wanted = MicrophoneWay.USUAL

        assertEquals(2, next())
        inBackground()

        assertEquals(listOf(0, 1), recordings.map { it.closed })
        assertEquals(emptyList<MicrophoneWay>(), changed)
    }

    @Test
    fun aWayThatDoesNotOpenLeavesTheUsualRecordingAndIsTriedAgainOnlyWhenItIsWantedAnew() {
        recordings[0].ready = 9
        wanted = MicrophoneWay.CALL
        failure = IllegalStateException("The microphone could not be opened")
        next()
        inBackground()
        assertEquals(listOf(2, 3), List(2) { next() })
        assertTrue("it is not tried again", background.isEmpty())
        assertEquals(listOf(MicrophoneWay.CALL to failure), refused)

        failure = null
        wanted = MicrophoneWay.USUAL
        next()
        wanted = MicrophoneWay.CALL
        next()
        inBackground()
        assertEquals(MicrophoneWay.CALL, recordings[1].way)
    }

    @Test
    fun aRecordingThatFailsGivesTheMicrophoneBackToTheUsualOne() {
        toCall()
        recordings[1].broken = true

        assertNull("the failure of the other way is not the microphone's", next())
        assertEquals(MicrophoneWay.CALL, refused.single().first)
        assertNull(next())
        inBackground()
        recordings[2].ready = 1

        assertEquals(MicrophoneWay.USUAL, recordings[2].way)
        assertEquals(201, next())
    }

    @Test
    fun aRecordingThatAndroidSilencesGivesTheMicrophoneBackToTheUsualOne() {
        toCall()
        recordings[1].ready = 9
        frames.refuse(MicrophoneWay.CALL)

        assertEquals("the silenced one goes on meanwhile", 102, next())
        inBackground()
        recordings[2].ready = 1

        assertEquals(201, next())
        assertEquals(listOf<Pair<MicrophoneWay, Exception?>>(MicrophoneWay.CALL to null), refused)
        assertEquals("the call microphone's mode is not tried again", 0, background.count { recordings.size > 3 })
    }

    @Test
    fun theFirstRecordingMayLoseTheMicrophoneToTheSecond() {
        wanted = MicrophoneWay.CALL
        next()
        recordings[0].broken = true
        assertNull("while the second one opens", next())
        inBackground()
        assertNull("while the second one has no frame", next())
        recordings[1].ready = 1

        assertEquals(101, next())
    }

    @Test
    fun aFailureOfTheUsualRecordingIsTheMicrophones() {
        recordings[0].broken = true

        assertThrows(IllegalStateException::class.java) { frames.next() }
    }

    @Test
    fun whenTheUsualRecordingDoesNotOpenTheOtherOneGoesOnAndItIsTriedAgainASecondLater() {
        toCall()
        recordings[1].ready = 9
        wanted = MicrophoneWay.USUAL
        failure = IllegalStateException("The microphone could not be opened")
        next()
        inBackground()
        assertEquals(103, next())
        assertTrue("not at once", background.isEmpty())

        failure = null
        now += 1_000_000_000L
        next()
        inBackground()
        recordings[2].ready = 1
        assertEquals(201, next())
    }

    @Test
    fun withNoRecordingLeftTheMicrophoneHasFailed() {
        toCall()
        recordings[1].broken = true
        failure = IllegalStateException("The microphone could not be opened")
        next()
        next()
        inBackground()

        assertThrows(IllegalStateException::class.java) { frames.next() }
    }

    @Test
    fun aCloseWhileTheSecondRecordingOpensClosesBoth() {
        wanted = MicrophoneWay.CALL
        next()

        frames.close()
        inBackground()

        assertEquals(listOf(1, 1), recordings.map { it.closed })
    }
}
