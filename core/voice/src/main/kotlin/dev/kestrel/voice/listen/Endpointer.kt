package dev.kestrel.voice.listen

import dev.kestrel.voice.SAMPLE_RATE
import dev.kestrel.voice.Utterance
import kotlin.math.roundToLong

/**
 * An utterance that is ready to transcribe. [startSample] counts samples since the audio started, and [named] is true
 * when the keyword spotter heard "Kestrel" at its start, [stopSpotted] when it heard "stop" there (plan 4E). Its speech
 * starts at [startSample] and ends at [endSample]; its [samples] also hold [lead] samples of the audio before the speech
 * and [trail] after it, which only the recogniser hears.
 */
class Speech(
    val startSample: Long,
    val samples: FloatArray,
    val named: Boolean,
    val lead: Int = 0,
    val trail: Int = 0,
    val stopSpotted: Boolean = false,
) {
    val endSample: Long get() = startSample + samples.size - lead - trail
    val seconds: Float get() = samples.size / SAMPLE_RATE.toFloat()
}

/**
 * Decides when an utterance has ended (design spec, section 8.3). The speech detector ends an utterance after 0.7 s of
 * silence. When the keyword spotter heard "Kestrel" at its start, or while the caller asks to hold every utterance, as
 * it does while Kestrel waits for a task, after "Yes?" or after an interruption with "Kestrel", the limit is 1.5 s
 * instead: the endpointer holds the utterance, and joins the next one to it when that one starts less than 1.5 s after
 * its end, so that the owner can pause while dictating a task. A joined utterance is named when its first part was. A
 * held utterance goes out at the latest 30 s after its start, also while the owner still speaks, and a joined utterance
 * lasts at most 30 s. What comes after that, such as the next part of long speech that the detector cut at 30 s, is a
 * separate utterance. Not thread-safe: feed it from one thread.
 */
class Endpointer {
    private val names = ArrayDeque<Long>()
    private val stops = ArrayDeque<Long>()
    private var held: Speech? = null

    internal val holding: Boolean get() = held != null

    /**
     * Takes the utterances that the speech detector returned for the audio up to [position], the positions at which the
     * keyword spotter heard "Kestrel" in the same audio, and whether the detector hears speech now, and returns the
     * utterances that are complete. All positions count samples since the audio started. With [holdAll], each new
     * utterance is held as one that starts with the name is; an utterance that is already held waits for its pause
     * either way. An utterance that starts before [holdFrom] is never held and nothing is joined to it: it goes out at
     * once, also when it is held already. The pipeline passes the start of its cut after an interruption, because it
     * drops such an utterance, so that the request that follows it is not dropped with it (section 8.4). [stopHits] are
     * the positions at which the spotter heard "stop", which marks an utterance that starts with it (plan 4E).
     */
    fun accept(
        utterances: List<Utterance>,
        nameHits: List<Long>,
        hearsSpeech: Boolean,
        position: Long,
        holdAll: Boolean = false,
        holdFrom: Long = Long.MIN_VALUE,
        stopHits: List<Long> = emptyList(),
    ): List<Speech> {
        names.addAll(nameHits)
        stops.addAll(stopHits)
        val ready = mutableListOf<Speech>()
        held?.takeIf { it.startSample < holdFrom }?.let {
            ready += it
            held = null
        }
        for (utterance in utterances) {
            val speech = Speech(
                utterance.startSample,
                utterance.samples,
                startsWithName(utterance),
                utterance.lead,
                utterance.trail,
                stopSpotted = startsWithStop(utterance),
            )
            val joined = held?.takeIf { speech.startSample >= holdFrom }?.let { join(it, speech) }
            if (joined != null) {
                held = joined
            } else {
                held?.let { ready += it }
                val hold = (speech.named || holdAll) && speech.startSample >= holdFrom
                held = if (hold) speech else null
                if (!hold) ready += speech
            }
        }
        val waiting = held
        if (waiting != null) {
            val pauseIsOver = !hearsSpeech && position - waiting.endSample >= RELEASE_AFTER
            val tooLong = position - waiting.startSample >= LONGEST
            if (pauseIsOver || tooLong) {
                ready += waiting
                held = null
            }
        }
        while (names.isNotEmpty() && names.first() < position - KEEP_NAMES) names.removeFirst()
        while (stops.isNotEmpty() && stops.first() < position - KEEP_NAMES) stops.removeFirst()
        return ready
    }

    /**
     * Ends the audio: returns the utterance that the endpointer still holds, if any, and forgets the name hits, so that
     * positions may start again from 0.
     */
    fun finish(): List<Speech> {
        val last = listOfNotNull(held)
        held = null
        names.clear()
        stops.clear()
        return last
    }

    private fun startsWithName(utterance: Utterance): Boolean =
        names.any { startsWithName(it - utterance.startSample) }

    private fun startsWithStop(utterance: Utterance): Boolean =
        stops.any { it >= utterance.startSample && it <= utterance.startSample + STOP_WINDOW }

    /**
     * [earlier], silence for the pause and [later] in one utterance, named when [earlier] is, or null when the pause or
     * the result is too long. The result keeps the audio before [earlier]'s speech and after [later]'s; the audio between
     * [earlier]'s trail and [later]'s lead stays silence.
     */
    private fun join(earlier: Speech, later: Speech): Speech? {
        val pause = maxOf(0L, later.startSample - earlier.endSample)
        val gap = maxOf(0L, later.startSample - later.lead - earlier.endSample - earlier.trail)
        val size = earlier.samples.size + gap + later.samples.size
        if (pause >= NAMED_PAUSE || size > LONGEST) return null
        val samples = FloatArray(size.toInt())
        earlier.samples.copyInto(samples)
        later.samples.copyInto(samples, (earlier.samples.size + gap).toInt())
        return Speech(
            earlier.startSample,
            samples,
            named = earlier.named,
            lead = earlier.lead,
            trail = later.trail,
            stopSpotted = earlier.stopSpotted,
        )
    }

    internal companion object {
        /** Whether a hit of the name counts for an utterance whose speech started [after] samples before it. */
        fun startsWithName(after: Long): Boolean = after in 0..NAME_WINDOW

        // Design spec, section 8.3.
        private val NAMED_PAUSE = samples(1.5f)
        private val LONGEST = samples(30f)

        // The speech detector dates an utterance's start two windows of 512 samples and its minimum speech duration of
        // 0.25 s (0.314 s in all) before the window in which it reports speech. So speech that starts less than 1.5 s
        // after a held utterance's end shows in hearsSpeech less than 1.814 s after that end.
        private val RELEASE_AFTER = NAMED_PAUSE + samples(0.35f)

        // The name may follow a word and a short pause ("Hey, Kestrel, ..."). "Kestrel" takes about half a second, and
        // the spotter reports it 0.3-0.55 s after the word ends, so its hit comes up to about 1.8 s after the start.
        private val NAME_WINDOW = samples(2f)

        // "Stop" is the utterance's first word, and the spotter reports it 0.3-0.55 s after the word ends (plan 4E).
        private val STOP_WINDOW = samples(1.5f)

        // An utterance arrives at most 30 s and the detector's 0.7 s of silence (plus the window that ends it) after its
        // start, so a hit more than 31 s old can no longer name one.
        private val KEEP_NAMES = samples(31f)

        private fun samples(seconds: Float): Long = (seconds * SAMPLE_RATE).roundToLong()
    }
}
