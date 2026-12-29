package dev.kestrel.voice.speak

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** A note of a cue: its pitch in Hz and its length. */
private class Note(val hertz: Double, val millis: Int)

/**
 * The short, quiet sounds around a spoken request (spec 8.4). The owner tells them apart by their shape alone: one note, two
 * that rise as a question does, or two that fall to rest. Kestrel computes them, so they are no asset with a licence.
 */
enum class Cue(private vararg val notes: Note) {
    /** Kestrel heard the owner's words and works on them. */
    HEARD(Note(659.3, 100)),

    /** A question comes, which the owner is to answer. */
    QUESTION(Note(587.3, 90), Note(880.0, 140)),

    /** The task is done, and its result comes. */
    DONE(Note(784.0, 90), Note(523.3, 180)),
    ;

    /** The cue's sound at [rate] Hz, never louder than [PEAK]. */
    fun samples(rate: Int): FloatArray = notes.map { it.samples(rate) }.reduce(FloatArray::plus)

    private fun Note.samples(rate: Int): FloatArray {
        val length = rate * millis / 1_000
        val fade = rate * FADE_MILLIS / 1_000
        return FloatArray(length) { i ->
            // Each note swells and fades without a click, and dies away as a struck bar does.
            val edge = min(1.0, min(i, length - 1 - i).toDouble() / fade)
            val envelope = (1 - cos(PI * edge)) / 2 * (1 - 0.6 * i / length)
            (PEAK * envelope * sin(2 * PI * hertz * i / rate)).toFloat()
        }
    }

    companion object {
        /** Well below Kestrel's voice, whose peaks come close to 1. */
        const val PEAK = 0.16f

        /** The sound's rate when no voice plays after it. */
        const val RATE = 24_000

        /** The pause between a cue and the words after it. */
        const val PAUSE_MILLIS = 120

        private const val FADE_MILLIS = 12
    }
}
