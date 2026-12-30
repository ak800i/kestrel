package dev.kestrel.voice.listen

import dev.kestrel.voice.listen.PlayedSound.Companion.CUSHION
import dev.kestrel.voice.listen.PlayedSound.Companion.MOST
import dev.kestrel.voice.listen.PlayedSound.Companion.SILENT_FRAMES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's own sound keeps step with the microphone (design spec, section 8.11). */
class PlayedSoundTest {
    private var arrived = 0
    private var number = 0
    private var silent = false
    private var error = 0
    private var released = 0

    // The samples are numbered from 1, so that a frame shows which ones it holds.
    private val sound = PlayedSound(
        read = { samples, offset, count ->
            val given = minOf(arrived, count)
            for (index in offset until offset + given) samples[index] = if (silent) 0 else (++number).toShort()
            arrived -= given
            if (error < 0) error else given
        },
        release = { released++ },
    )

    private fun first() = (sound.frame().first() * 32_768).toInt()

    @Test
    fun itStartsOnceACushionHasComeAndGoesOnThroughUnevenPieces() {
        arrived = FRAME
        assertEquals("before the cushion", 0, first())

        arrived = CUSHION
        assertEquals(1, first())
        assertEquals("a piece came late", 1 + FRAME, first())
        arrived = 2 * FRAME
        assertEquals(1 + 2 * FRAME, first())
    }

    @Test
    fun soundThatNobodyTookInTimeIsDroppedDownToTheCushion() {
        arrived = MOST + FRAME

        assertEquals("the newest cushion and a frame are left", 1 + MOST - CUSHION, first())
    }

    @Test
    fun onlyALongSilenceSaysThatTheSoundDoesNotCome() {
        arrived = CUSHION + FRAME
        first()
        silent = true
        repeat(SILENT_FRAMES + CUSHION / FRAME - 1) {
            arrived += FRAME
            sound.frame()
        }
        assertTrue("a pause in the music", sound.comes)

        arrived += FRAME
        sound.frame()
        assertFalse("an app that keeps its sound to itself", sound.comes)

        silent = false
        repeat(CUSHION / FRAME + 1) {
            arrived += FRAME
            sound.frame()
        }
        assertTrue(sound.comes)
    }

    @Test
    fun aFailedCaptureGivesSilenceAndSaysSo() {
        error = -6

        assertEquals(0, first())

        assertNotNull(sound.error)
        assertFalse(sound.comes)
    }

    @Test
    fun afterItsEndItReadsNothingAndKeepsNothing() {
        arrived = CUSHION + FRAME
        sound.close()
        sound.close()

        assertEquals(0, first())
        assertEquals("nothing was read", CUSHION + FRAME, arrived)
        assertEquals(1, released)
    }

    private companion object {
        const val FRAME = RecordFrames.FRAME
    }
}
