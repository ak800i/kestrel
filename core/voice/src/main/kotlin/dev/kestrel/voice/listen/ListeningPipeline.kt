package dev.kestrel.voice.listen

import dev.kestrel.voice.Keyword
import dev.kestrel.voice.KeywordSpotter
import dev.kestrel.voice.Recognizer
import dev.kestrel.voice.SAMPLE_RATE
import dev.kestrel.voice.SpeechDetector
import dev.kestrel.voice.Utterance
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/** Which utterances the pipeline transcribes (design spec, sections 8.3, 8.4 and 8.5). */
enum class Recognition {
    /** Every utterance, while Kestrel listens. */
    ALL,

    /**
     * Every utterance, while Kestrel waits for a task, after "Yes?" or after an interruption with "Kestrel". The
     * endpointer holds each one as it holds an utterance that starts with "Kestrel", and joins the next one to it when
     * that one starts within 1.5 s, so that the owner can pause while dictating the task (section 8.3). After an
     * interruption, it does not hold the utterance that began with Kestrel's own voice, which the pipeline drops
     * (section 8.4).
     */
    ANSWER,

    /** Only the utterances that start with "Kestrel", while Kestrel is paused. */
    NAMED,

    /** None, while Kestrel speaks. The keyword spotter still listens. */
    NONE,
}

/** What the pipeline heard. */
sealed interface VoiceEvent {
    /**
     * The transcript of an utterance of [seconds] that took [millis] to transcribe; it may be empty. [named] is true when
     * the keyword spotter heard "Kestrel" at its start. The part of an utterance that is left after the pipeline cut away
     * Kestrel's own voice is never named, because the cut removed the part that held the name. [endedAt] is the end of
     * the utterance's speech on the clock of the pipeline's `now`, in milliseconds, or 0 without such a clock. It is read
     * when the microphone's thread handles the newest frame, so when that thread falls behind the recording, the end
     * looks later than it was, by as much; on the A71 the pipeline runs faster than real time. [closedAt] is when the
     * end-of-speech pause ended and the endpointer let the utterance go to the recogniser, on the same clock, or 0 without
     * one; spec 5.3's transcription time counts from it (plan 4D, H5). [stopSpotted] is true when the keyword spotter heard
     * "stop" at its start, and, like [named], never for such a part (plan 4E).
     */
    data class Heard(
        val text: String,
        val named: Boolean,
        val seconds: Float,
        val millis: Long,
        val endedAt: Long = 0L,
        val closedAt: Long = 0L,
        val stopSpotted: Boolean = false,
    ) : VoiceEvent {
        override fun toString() = "Heard(${text.length} characters, named=$named, seconds=$seconds, millis=$millis)"
    }

    /** The keyword spotter heard [keyword], and it was not Kestrel's own voice. */
    data class Spotted(val keyword: Keyword) : VoiceEvent

    /**
     * The owner started to speak while recognition is on: the speech detector hears speech on a frame for which
     * recognition is not [Recognition.NONE], and on the frame before it heard none or recognition was [Recognition.NONE].
     * It comes again on the first frame on which the detector still hears speech after the pipeline sent an event for an
     * earlier utterance: a transcript, a failure or a drop. The Orchestrator's `Event.Speaking`.
     */
    data object SpeechStarted : VoiceEvent

    /**
     * An utterance ended that recognition would have transcribed (while recognition is [Recognition.ALL] or
     * [Recognition.ANSWER], or [Recognition.NAMED] and the utterance began with the name), but nothing of it was left
     * to transcribe: it began while Kestrel spoke, and after the cut at the resume less than 0.25 s remained, or the
     * owner's "Kestrel" broke into it (section 8.4).
     */
    data object Dropped : VoiceEvent

    /** Transcribing an utterance failed; the pipeline goes on with the next one. */
    data class Failed(val error: Exception) : VoiceEvent {
        // The message could hold words from the screen or the owner, so only the class is printed.
        override fun toString() = "Failed(${error.javaClass.name})"
    }
}

/**
 * Turns the microphone's frames into transcripts and keyword events (design spec, sections 7.5 and 8.1–8.4). The speech
 * detector and the keyword spotter hear every frame; the endpointer decides when an utterance has ended, and while
 * [recognition] is [Recognition.ANSWER] it holds every utterance as it holds one that starts with the name, except the
 * one that began with Kestrel's voice before an interruption, which it lets go at once (section 8.4). The
 * recogniser transcribes the utterances that [recognition] asks for, one at a time in [recognitionContext], with the
 * boost words that [boostWords] returns at that moment. [isOwnVoice] tells which keyword hits came from Kestrel's own
 * voice. The pipeline does not own the engines: whoever opened them closes them, after [close] and after the last call
 * of [accept] and [pause], because the engines throw when they are used after they were closed. Call [accept] and
 * [pause] from one thread at a time: from the microphone's thread, or after it has stopped. [now] reads the phone's clock
 * in milliseconds when an utterance is queued, so that its transcript says when its speech ended, for the A71 session's
 * times (plan 2E); the newest frame's last sample counts as the present. A voice session listens before its [recognizer]
 * has loaded (design spec, section 8.5): the worker waits for it before the first transcription, so the utterances that
 * end meanwhile wait in the queue and none is dropped. When its load fails, the pipeline drops the waiting utterances and
 * every later one without an event, as at [close], because the load's failure has one owner: whoever started the load
 * reports it and ends the session (section 14.6). [VoiceEvent.Failed] is only for a transcription that failed.
 */
class ListeningPipeline(
    private val detector: SpeechDetector,
    private val spotter: KeywordSpotter,
    private val recognizer: Deferred<Recognizer>,
    private val boostWords: suspend () -> List<String>,
    private val isOwnVoice: (Keyword) -> Boolean,
    scope: CoroutineScope,
    recognitionContext: CoroutineContext,
    private val now: (() -> Long)? = null,
    private val pendingInput: (Boolean) -> Unit = {},
) {
    /** A pipeline whose [recognizer] has loaded already. */
    constructor(
        detector: SpeechDetector,
        spotter: KeywordSpotter,
        recognizer: Recognizer,
        boostWords: suspend () -> List<String>,
        isOwnVoice: (Keyword) -> Boolean,
        scope: CoroutineScope,
        recognitionContext: CoroutineContext,
        now: (() -> Long)? = null,
    ) : this(detector, spotter, CompletableDeferred(recognizer), boostWords, isOwnVoice, scope, recognitionContext, now)

    private val output = Channel<VoiceEvent>(Channel.UNLIMITED)
    private val queue = Channel<Queued>(Channel.UNLIMITED)
    private val endpointer = Endpointer()
    private val pending = SpeechPending(pendingInput)

    // The worker sets it after each event that it sends; the microphone's thread reads and clears it on the next frame.
    private val sent = AtomicBoolean(false)
    private val worker = scope.launch(recognitionContext) {
        // A session's first utterances wait here until its recogniser has loaded (design spec, section 8.5).
        val engine = try {
            recognizer.await()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // The load failed, which its owner reports; nothing is transcribed from now on.
            queue.cancel()
            return@launch
        }
        for (queued in queue) transcribe(engine, queued.speech, queued.endedAt, queued.closedAt)
    }

    // Only the microphone's thread uses these. Positions count samples since the audio started.
    private var position = 0L
    private var detectorStart = 0L
    private var lastRecognition = Recognition.ALL
    private var resumeFrom = 0L
    private var interrupted = false
    private var interruption: Long? = null
    private var hearing = false

    /** A change of playback cannot take ownership of speech that began before it, including the held pause. */
    @Volatile
    var capturing = false
        private set

    /**
     * What the pipeline heard, in the order in which the pipeline produces the events. A transcript can come after the
     * keyword events of later audio, because transcribing takes time. Collect it once.
     */
    val events: Flow<VoiceEvent> = output.receiveAsFlow().transform { event ->
        try {
            emit(event)
        } finally {
            if (event is VoiceEvent.Heard || event is VoiceEvent.Failed) pending.delivered()
        }
    }

    /** Which new utterances to transcribe. An utterance already being captured keeps its mode until it ends. */
    @Volatile
    var recognition: Recognition = Recognition.ALL

    /** Feeds one frame of 16 kHz samples. */
    fun accept(frame: FloatArray) {
        val before = lastRecognition
        val wanted = if (capturing) before else recognition
        if (before == Recognition.NONE && wanted != Recognition.NONE) resume()
        lastRecognition = wanted
        val utterances = detector.accept(frame).map { Utterance(detectorStart + it.startSample, it.samples, it.lead, it.trail) }
        val hears = detector.hearsSpeech
        if (wanted != Recognition.NONE && (hears || utterances.isNotEmpty())) pending.capturing(true)
        val hits = spotter.accept(frame).filterNot { isOwnVoice(it.keyword) }
        position += frame.size
        val names = mutableListOf<Long>()
        val stops = mutableListOf<Long>()
        for (hit in hits) {
            if (hit.keyword == Keyword.KESTREL) {
                names += position
                // Section 8.4: "Kestrel" while Kestrel speaks interrupts it.
                if (wanted == Recognition.NONE) {
                    pending.capturing(true)
                    interruption = position
                }
            }
            if (hit.keyword == Keyword.STOP) stops += position
            output.trySend(VoiceEvent.Spotted(hit.keyword))
        }
        // An event for an earlier utterance went out since the last frame: the worker's, or a drop below.
        var answered = sent.getAndSet(false)
        val ready = endpointer.accept(
            utterances,
            names,
            hears,
            position,
            holdAll = wanted == Recognition.ANSWER,
            holdFrom = holdFrom(),
            stopHits = stops,
        )
        for (speech in ready) {
            val kept = afterResume(speech)
            if (kept == null) {
                if (transcribes(wanted, speech.named)) {
                    output.trySend(VoiceEvent.Dropped)
                    answered = true
                }
            } else if (transcribes(wanted, kept.named)) {
                pending.queued()
                if (!queue.trySend(Queued(kept, endedAt(kept), now?.invoke() ?: 0L)).isSuccess) pending.delivered()
            }
        }
        // The Orchestrator's Event.Speaking: an event for an earlier utterance may have shortened the wait for a task, so
        // speech that goes on after it counts as a new start.
        if (hears && wanted != Recognition.NONE && (!hearing || before == Recognition.NONE || answered)) {
            output.trySend(VoiceEvent.SpeechStarted)
        }
        hearing = hears
        capturing = wanted != Recognition.NONE && (hears || endpointer.holding)
        val breakingIn = interruption?.let { position - it <= INTERRUPTION } == true
        pending.capturing(breakingIn || capturing)
    }

    /**
     * Drops the utterance that the endpointer holds and the audio in progress after the microphone stopped, so that they
     * do not run into the next audio. A transcription that was already queued or running still finishes, and its event
     * still goes out; the Orchestrator ignores transcripts while the screen is off.
     */
    fun pause() {
        detector.finish()
        detectorStart = position
        endpointer.finish()
        interruption = null
        hearing = false
        capturing = false
        pending.capturing(false)
    }

    /**
     * Stops transcribing, drops the utterances that wait and ends [events]. Returns when the recogniser is no longer in
     * use.
     */
    suspend fun close() {
        try {
            queue.cancel()
            worker.cancelAndJoin()
        } finally {
            output.close()
            pending.close()
        }
    }

    // SpeechStarted is a timer signal, not one event per utterance. The detector may start again while an earlier
    // transcript still waits, and the endpointer can join both parts. Publish only transitions between busy and quiet.
    private class SpeechPending(private val publish: (Boolean) -> Unit) {
        private var capturing = false
        private var queued = 0
        private var closed = false
        private val pending: Boolean get() = !closed && (capturing || queued > 0)

        fun capturing(active: Boolean) = change { capturing = active }

        fun queued() = change { queued++ }

        fun delivered() = change { queued-- }

        fun close() = change { closed = true }

        private inline fun change(update: () -> Unit) = synchronized(this) {
            val before = pending
            update()
            if (pending != before) publish(pending)
        }
    }

    /**
     * Recognition resumes after Kestrel spoke. What the microphone heard until now is Kestrel's own voice. When the owner
     * broke in with "Kestrel", an utterance that starts with the name is the owner's and counts in full; one that began
     * earlier began with Kestrel's voice, which also runs under and after the name, so it is dropped (section 8.4).
     */
    private fun resume() {
        val hit = interruption
        interruption = null
        interrupted = hit != null && position - hit <= INTERRUPTION
        resumeFrom = if (hit != null && interrupted) hit - NAME_LENGTH else position
    }

    /**
     * Where the endpointer may start to hold utterances. After an interruption, [afterResume] drops every utterance that
     * starts before [resumeFrom], so the endpointer lets such an utterance go at once and joins nothing to it: otherwise
     * the request that follows it within 1.5 s would be dropped with it (section 8.4). Without an interruption, the cut
     * keeps the end of such an utterance, which the endpointer may hold and join like any other.
     */
    private fun holdFrom(): Long = if (interrupted) resumeFrom else Long.MIN_VALUE

    /**
     * [speech] without its audio before [resumeFrom], which is Kestrel's own voice, or null when too little of its speech
     * is left or the owner broke into it. A speech that starts after [resumeFrom] keeps all of it, and loses only the part
     * of its lead before [resumeFrom].
     */
    private fun afterResume(speech: Speech): Speech? {
        val cut = resumeFrom - (speech.startSample - speech.lead)
        return when {
            cut <= 0 -> speech
            speech.startSample >= resumeFrom -> Speech(
                speech.startSample,
                speech.samples.copyOfRange(cut.toInt(), speech.samples.size),
                speech.named,
                lead = speech.lead - cut.toInt(),
                trail = speech.trail,
                stopSpotted = speech.stopSpotted,
            )
            interrupted || speech.endSample - resumeFrom < SHORTEST -> null
            else -> Speech(resumeFrom, speech.samples.copyOfRange(cut.toInt(), speech.samples.size), named = false, trail = speech.trail)
        }
    }

    /** Whether recognition [wanted] transcribes an utterance that is [named], or not. */
    private fun transcribes(wanted: Recognition, named: Boolean): Boolean = when (wanted) {
        Recognition.ALL, Recognition.ANSWER -> true
        Recognition.NAMED -> named
        Recognition.NONE -> false
    }

    /** The end of [speech] on the clock of [now], or 0 without one; the newest frame ends at [position]. */
    private fun endedAt(speech: Speech): Long =
        now?.let { it() - (position - speech.endSample) * 1_000 / SAMPLE_RATE } ?: 0L

    /** An utterance that waits for the recogniser, with the end of its speech and of its pause on the clock of [now]. */
    private class Queued(val speech: Speech, val endedAt: Long, val closedAt: Long)

    private suspend fun transcribe(engine: Recognizer, speech: Speech, endedAt: Long, closedAt: Long) {
        val event = try {
            val words = boostWords()
            val started = System.nanoTime()
            val transcript = engine.transcribe(speech.samples, words)
            val millis = (System.nanoTime() - started) / 1_000_000
            VoiceEvent.Heard(transcript.text, speech.named, speech.seconds, millis, endedAt, closedAt, speech.stopSpotted)
        } catch (e: Exception) {
            // A cancellation that is not the worker's own, such as a timeout inside boostWords, is a failure like any
            // other.
            currentCoroutineContext().ensureActive()
            VoiceEvent.Failed(e)
        }
        output.trySend(event)
        sent.set(true)
    }

    private companion object {
        // A "Kestrel" that interrupts Kestrel's speech counts when recognition resumes at most 3 s later.
        const val INTERRUPTION = 3L * SAMPLE_RATE

        // An utterance that starts with the name that broke in starts at most this long before the hit: "Kestrel" takes
        // about half a second, and the spotter reports it a little after it ends.
        const val NAME_LENGTH = 3L * SAMPLE_RATE / 2

        // A rest shorter than the speech detector's own minimum of 0.25 s is dropped.
        const val SHORTEST = SAMPLE_RATE / 4L
    }
}
