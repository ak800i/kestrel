package dev.kestrel.voice.listen

import dev.kestrel.voice.listen.FilteredFrames.Companion.HOLD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The filter comes into the microphone's frames and leaves them without a lost or a doubled word (design spec, section 8.11). */
class FilteredFramesTest {
    private var number = 0
    private var ready = Int.MAX_VALUE
    private var played: PlayedSound? = null
    private var closed = 0
    private var error: Throwable? = null
    private val failures = mutableListOf<Throwable>()

    private val microphone = object : FrameSource {
        // Each frame starts with its number.
        override fun next(): FloatArray? = if (ready-- > 0) FloatArray(RecordFrames.FRAME).also { it[0] = (++number).toFloat() } else null

        override fun nanosToNextFrame() = 7L
    }

    // It marks each frame that it filtered with a minus.
    private inner class MarkingCanceller : EchoCanceller {
        override val reduction = 12f

        override fun process(played: FloatArray, heard: FloatArray) {
            heard[0] = -heard[0]
        }

        override fun close() {
            closed++
        }
    }

    private val frames = FilteredFrames(microphone, { played }, { error?.let { throw it } ?: MarkingCanceller() }, failed = { failures += it })

    private fun sound(): PlayedSound {
        var left = PlayedSound.CUSHION / RecordFrames.FRAME + 1
        return PlayedSound({ samples, _, count ->
            samples.fill(1)
            if (left-- > 0) count else 0
        }, {})
    }

    @Test
    fun noPlaybackSamplesMeanNoFilterAndNoDelay() {
        played = PlayedSound({ _, _, _ -> 0 }, {})
        repeat(PlayedSound.SILENT_FRAMES + 1) { assertEquals("no delay", it + 1, next()) }
        assertEquals(0, closed)
    }

    private fun next(): Int? = frames.next()?.first()?.toInt()

    @Test
    fun withoutTheFilterEachFrameGoesThroughUntouchedAndAtOnce() {
        val frame = FloatArray(RecordFrames.FRAME)
        val untouched = FilteredFrames(
            object : FrameSource {
                override fun next() = frame

                override fun nanosToNextFrame() = 7L
            },
            played = { null },
            canceller = { error("No filter is made") },
        )

        assertSame(frame, untouched.next())
        assertEquals(7L, untouched.nanosToNextFrame())
    }

    @Test
    fun theFilterHoldsTheFramesBackAndItsEndLetsThemGoInOrder() {
        assertEquals(1, next())
        played = sound()
        assertEquals("the frames wait for the sound", List(HOLD) { null }, List(HOLD) { next() })
        assertEquals(listOf(-2, -3), List(2) { next() })

        played = null
        assertEquals("the waiting ones, unfiltered, then the microphone's", (4..5 + HOLD).toList(), List(HOLD + 2) { next() })
        assertEquals(1, closed)
    }

    @Test
    fun anotherSoundGetsAFilterOfItsOwnAndLosesNoFrame() {
        played = sound()
        repeat(HOLD) { next() }
        assertEquals(-1, next())
        played = sound()

        assertEquals(-2, next())
        assertEquals(1, closed)
    }

    @Test
    fun aFilterThatCannotBeMadeLeavesTheFramesAsTheyAre() {
        for (reason in listOf(UnsatisfiedLinkError("libkestrel_echo.so"), IllegalStateException("No memory"))) {
            error = reason
            played = sound()
            val before = number
            assertEquals(listOf(before + 1, before + 2), List(2) { next() })
        }
        assertEquals("each is told once", 2, failures.size)
        assertTrue(failures[0] is UnsatisfiedLinkError)
    }

    @Test
    fun withoutANewFrameOfTheMicrophoneTheFilterWaits() {
        played = sound()
        repeat(HOLD + 1) { next() }
        ready = 0

        assertNull(next())
    }
}
