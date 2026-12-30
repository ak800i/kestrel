package dev.kestrel.voice.listen

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Random
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin

/**
 * The echo canceller's library on a device (design spec, section 8.11). How well Kestrel then hears was measured on the PC with
 * the same C code; this checks that the library takes a late echo out here, leaves another sound in, and keeps up.
 */
@RunWith(AndroidJUnit4::class)
class SpeexEchoCancellerTest {
    private val rate = 16_000
    private val frame = RecordFrames.FRAME
    private val random = Random(7)

    // Noise with the ups and downs of music.
    private val played = FloatArray(12 * rate) { (random.nextGaussian() * 0.05 * (1 + 0.8 * sin(2 * PI * it / rate))).toFloat() }

    private fun later(samples: FloatArray, by: Int, gain: Float) = FloatArray(samples.size) { if (it < by) 0f else samples[it - by] * gain }

    private fun filtered(canceller: SpeexEchoCanceller, heard: FloatArray): FloatArray {
        val out = heard.copyOf()
        for (at in 0..out.size - frame step frame) {
            val part = out.copyOfRange(at, at + frame)
            canceller.process(played.copyOfRange(at, at + frame), part)
            part.copyInto(out, at)
        }
        return out
    }

    private fun level(samples: FloatArray, from: Int) = 10 * log10(samples.drop(from).sumOf { it.toDouble() * it } / (samples.size - from) + 1e-12)

    @Test
    fun aLateEchoGoesAndAnotherSoundStays() {
        // Later than the filter is long, so that only the aligner finds it.
        val echo = later(played, by = rate * 2 / 5, gain = 0.8f)
        SpeexEchoCanceller().use { canceller ->
            val started = System.nanoTime()
            val rest = filtered(canceller, echo)
            val millis = (System.nanoTime() - started) / 1_000_000
            Log.i("KestrelVoiceTest", "The echo canceller took $millis ms for ${played.size / rate} s")

            assertEquals("the echo's delay", 400f, checkNotNull(canceller.delayMillis), 1f)
            val lowered = level(echo, 8 * rate) - level(rest, 8 * rate)
            assertTrue("the echo is only $lowered dB quieter", lowered > 15)
            assertTrue("the canceller says ${canceller.reduction} dB", canceller.reduction > 10)
            assertTrue("$millis ms are too slow", millis < played.size / rate * 250)
        }
        val voice = FloatArray(played.size) { (0.1 * sin(2 * PI * 500 * it / rate) * sin(2 * PI * 3 * it / rate)).toFloat() }
        SpeexEchoCanceller().use { canceller ->
            val rest = filtered(canceller, FloatArray(played.size) { echo[it] + voice[it] })
            assertEquals("the other sound's level", level(voice, 8 * rate), level(rest, 8 * rate), 4.0)
        }
    }

    @Test
    fun aClosedCancellerLeavesTheFramesAsTheyAre() {
        val canceller = SpeexEchoCanceller()
        canceller.close()
        canceller.close()
        val heard = FloatArray(frame) { it / 1_000f }

        canceller.process(FloatArray(frame), heard)

        assertArrayEquals(FloatArray(frame) { it / 1_000f }, heard, 0f)
        assertEquals(0f, canceller.reduction, 0f)
    }
}
