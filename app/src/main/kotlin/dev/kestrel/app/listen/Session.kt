package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.Event
import dev.kestrel.voice.VoiceOptions
import dev.kestrel.voice.listen.Microphone
import dev.kestrel.voice.listen.Recognition
import dev.kestrel.voice.speak.Cue
import dev.kestrel.voice.speak.Spoke
import kotlinx.coroutines.Deferred

/**
 * An open voice session: the speech engines, the microphone, the listening pipeline and the voice player (design spec,
 * sections 7.2 and 8.1–8.5). The listening controller sets [recognition] and calls [startMicrophone], [stopMicrophone]
 * and [close] from its own thread, one at a time; [speak] and [stopSpeaking] may be called from any thread.
 */
internal interface Session {
    /** Which utterances the pipeline transcribes from the next frame on. */
    var recognition: Recognition

    /**
     * Starts the microphone. Throws when it does not start, for example without the microphone permission; then
     * [stopMicrophone] releases whatever the start had opened. Throws [IllegalStateException] after [close].
     */
    fun startMicrophone()

    /** Stops the microphone, and then drops the audio that the pipeline still holds. After [close] it does nothing. */
    fun stopMicrophone()

    /** The options of the voice that the session speaks with, or null when they are not known. */
    val voice: VoiceOptions? get() = null

    /**
     * Speaks [text] in Kestrel's voice. The result completes as `VoicePlayer.speak`'s does, and cancelling it ends this
     * reply alone. [may] is read right before each sentence plays, and [cue] sounds before the first one.
     */
    fun speak(text: String, may: () -> Boolean = { true }, cue: Cue? = null): Deferred<Spoke>

    /** Stops the reply that plays and the replies that wait. */
    fun stopSpeaking()

    /**
     * Returns once the engines that load after the session opened, the recogniser and the voice, have loaded (design spec,
     * section 8.5). Throws the failure of their load, such as `ModelsNotReadyException`, and a
     * [kotlinx.coroutines.CancellationException] once [close] has stopped them. A session whose engines had all loaded when
     * it opened returns at once.
     */
    suspend fun awaitEngines() {}

    /**
     * Stops the microphone, then closes the pipeline, the player and the engines, in this order, each step also when an
     * earlier one failed, and then throws the first failure, with the later ones as suppressed exceptions. The engines'
     * close first stops the loads that still run and waits for them, which can take a few seconds, because a native load
     * cannot stop half-way. The session cannot be used afterwards, and a later call does nothing. When it returns or
     * throws, nothing more reaches the listener: it waits for a call of the listener in progress, so the listener must
     * not wait for it.
     */
    suspend fun close()
}

/** Optional content-free witness on the input that actually supplied the detector's frames. */
internal interface MicrophoneSignals {
    fun keyword()

    fun speechStarted()
}

/** Where a session reports. */
internal interface SessionListener {
    fun pendingInput(active: Boolean) = Unit

    /**
     * An event for the Orchestrator. It is called from the session's coroutines on
     * [kotlinx.coroutines.Dispatchers.Default], also on two threads at once, and must not throw: an exception would end
     * Kestrel's process.
     */
    fun send(event: Event)

    /** The microphone failed. It is called on the microphone's thread, so it must return at once and must not throw. */
    fun microphoneFailed(error: Exception)

    /**
     * Transcribing an utterance failed; the session goes on. It is called on a thread of
     * [kotlinx.coroutines.Dispatchers.Default], and must not throw: an exception would end Kestrel's process.
     */
    fun transcriptionFailed(error: Exception)
}

/** Opens voice sessions. */
internal interface VoiceSessions {
    /**
     * Opens a session that records with [microphone] and reports to [listener]. It returns once the speech detector and the
     * keyword spotter have loaded, about a second, and the recogniser and the voice go on loading ([Session.awaitEngines]).
     * Throws `ModelsNotReadyException` before any engine loads when a model of the detector, the spotter, the recogniser or
     * the Piper voice is missing or damaged. When the detector's or the spotter's load fails, or the caller is cancelled,
     * it closes the engines that it had loaded and throws; a later failure comes from [Session.awaitEngines], and
     * [Session.close] closes the rest.
     */
    suspend fun open(microphone: Microphone, listener: SessionListener): Session
}
