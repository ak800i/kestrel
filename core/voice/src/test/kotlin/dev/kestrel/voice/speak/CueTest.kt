package dev.kestrel.voice.speak

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The sounds around a spoken request (spec 8.4): short, quiet, without clicks, and told apart by their shape. */
class CueTest {
    private val rates = listOf(16_000, 22_050, Cue.RATE)

    // The pitch of a part of the sound, from how often it passes zero upwards.
    private fun pitch(samples: List<Float>, rate: Int): Double =
        samples.zipWithNext().count { (a, b) -> a < 0 && b >= 0 } * rate / samples.size.toDouble()

    @Test
    fun everySoundIsShortQuietAndStartsAndEndsInSilence() {
        for (cue in Cue.entries) {
            for (rate in rates) {
                val samples = cue.samples(rate)
                assertTrue("$cue at $rate lasts ${samples.size * 1_000 / rate} ms", samples.size * 1_000 / rate in 80..300)
                val peak = samples.maxOf(::abs)
                assertTrue("$cue at $rate peaks at $peak", peak in 0.05f..0.2f)
                assertEquals(0f, samples.first(), 0.001f)
                assertEquals(0f, samples.last(), 0.001f)
                val step = samples.toList().zipWithNext { a, b -> abs(a - b) }.max()
                assertTrue("$cue at $rate jumps by $step", step < 0.06f)
            }
        }
    }

    @Test
    fun theQuestionRisesTheDoneFallsAndHeardStaysOnOneNote() {
        fun rise(cue: Cue): Double {
            val samples = cue.samples(Cue.RATE).toList()
            val part = samples.size / 4
            return pitch(samples.takeLast(part), Cue.RATE) - pitch(samples.take(part), Cue.RATE)
        }

        assertTrue("question ${rise(Cue.QUESTION)}", rise(Cue.QUESTION) > 150)
        assertTrue("done ${rise(Cue.DONE)}", rise(Cue.DONE) < -150)
        assertTrue("heard ${rise(Cue.HEARD)}", abs(rise(Cue.HEARD)) < 60)
    }
}
