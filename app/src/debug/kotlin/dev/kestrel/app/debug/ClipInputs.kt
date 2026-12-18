package dev.kestrel.app.debug

import dev.kestrel.app.listen.Listening
import dev.kestrel.app.listen.MicrophoneSignals
import dev.kestrel.voice.listen.Microphone
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** Owns voice-clip's factory swaps. An evaluation has no writer of clips and cannot claim a spontaneous input as a hook's speech. */
internal class ClipInputs(marker: File, private val listening: () -> Listening) {
    val clips = ClipMicrophone()
    private val silent = SilentInput()
    private val clipFactory: () -> Microphone = { clips }
    private val silentFactory: () -> Microphone = { silent }
    private var replaced: (() -> Microphone)? = null
    private val epoch = UUID.randomUUID().toString().replace("-", "")
    private val lease = EvaluationClipLease(marker) { quiet ->
        if (quiet) {
            clips.clear()
            select(silentFactory)
        } else {
            restore()
        }
        listening().refreshMicrophone()
    }

    fun recover() = lease.recover()

    @Synchronized
    fun quiet(): Boolean {
        requireManual()
        clips.clear()
        select(clipFactory)
        return clips.recording
    }

    @Synchronized
    fun play(samples: FloatArray): Boolean {
        requireManual()
        select(clipFactory)
        clips.play(samples)
        return clips.recording
    }

    @Synchronized
    fun clear(): Boolean {
        requireManual()
        clips.clear()
        return restore()
    }

    fun selected(): Boolean = ours(listening().microphones)

    @Synchronized
    fun evaluation(quiet: Boolean?): String {
        when (quiet) {
            true -> lease.quiet()
            false -> lease.clear()
            null -> Unit
        }
        val controller = listening()
        val factory = controller.microphones
        fun source(actual: (() -> Microphone)?): String = when {
            actual == null -> "none"
            actual === silentFactory -> "silent"
            actual === clipFactory -> "clip"
            actual === factory -> "own"
            else -> "other"
        }
        val selected = source(factory)
        val active = source(controller.activeMicrophoneFactory)
        return "selected=$selected active=$active mode=${controller.state.value.mode.name.lowercase()} session=${controller.sessionPhase.value.name.lowercase()} " +
            "epoch=$epoch frames=${silent.frames.get()} hits=${silent.hits.get()} starts=${silent.starts.get()}"
    }

    private fun requireManual() {
        check(listening().microphones !== silentFactory) { "An evaluation holds the silent microphone." }
    }

    private fun ours(factory: () -> Microphone): Boolean = factory === clipFactory || factory === silentFactory

    private fun select(factory: () -> Microphone) {
        val controller = listening()
        if (!ours(controller.microphones)) replaced = controller.microphones
        controller.microphones = factory
    }

    private fun restore(): Boolean {
        val controller = listening()
        val previous = replaced
        replaced = null
        if (previous == null || !ours(controller.microphones)) return false
        controller.microphones = previous
        return true
    }

    // Not a playable ClipMicrophone: VoiceHooks.install claims speech from those, never from this read-only source.
    private class SilentInput(private val source: ClipMicrophone = ClipMicrophone()) : Microphone by source, MicrophoneSignals {
        val frames = AtomicLong()
        val hits = AtomicLong()
        val starts = AtomicLong()

        override fun start(onFrame: (FloatArray) -> Unit, onError: (Exception) -> Unit) = source.start({ frame ->
            onFrame(frame)
            frames.incrementAndGet()
        }, onError)

        override fun keyword() { hits.incrementAndGet() }

        override fun speechStarted() { starts.incrementAndGet() }
    }
}
