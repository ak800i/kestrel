package dev.kestrel.app.conversation

import android.content.Context
import dev.kestrel.voice.Synthesizer
import dev.kestrel.voice.VoiceEngines
import dev.kestrel.voice.VoiceOptions
import dev.kestrel.voice.speak.Spoke
import dev.kestrel.voice.speak.VoicePlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Kestrel's own voice while no voice session is open (design 10.6 and 11 of sub-project 7). It owns the one count of the
 * stops of Kestrel's speech for it ([stops]): words carry the count that held when they came, and a later stop keeps them
 * unspoken. Turning Kestrel on is no stop ([endSpeech]).
 */
internal interface OffVoice {
    /** How many times Kestrel's speech was stopped for this voice ([stop]) in this process. */
    val stops: Long

    /**
     * The words' [OwnVoiceMark]: [asked], the [stops] when they came, and the count of the switches of voice ([endSpeech])
     * now. The voice channel takes it before it reads whether Kestrel is on, so that a switch between the two keeps the
     * words from this voice (plan 7F).
     */
    fun mark(asked: Long): OwnVoiceMark

    /**
     * Speaks [text] with its [mark] and returns once it has been spoken, stopped or refused, or could not be spoken: a voice
     * that fails is reported, and the words stay on the bar. Words that a [stop] came after are never spoken, and a [stop]
     * while they play ends them; so does the caller's cancellation, as when the owner answers the question that they ask.
     * Returns false only when Kestrel turned on ([endSpeech]) after the mark and before the words started, so that the
     * voice session speaks them. [may] is read right before each sentence, beside this voice's own rule.
     */
    suspend fun speak(text: String, mark: OwnVoiceMark, may: () -> Boolean = { true }): Boolean

    /**
     * Speaks [text] with its [mark], as [speak] does, only when the voice has loaded and speaks nothing now, and drops it
     * otherwise (spec 8.9): it never waits for a load. After a drop because no voice was loaded, the voice loads beside the
     * caller, so that the next words find it.
     */
    suspend fun speakNow(text: String, mark: OwnVoiceMark)

    /** A stop of Kestrel's speech (plan 7F): counts in [stops] and ends the words that it speaks, or would speak, now. */
    fun stop()

    /**
     * Kestrel turned on (plan 7F): ends the words that it speaks, or would speak, now, so that only the voice session
     * speaks. A switch of voice, not a stop: it does not count in [stops], and words that wait for their turn keep it.
     */
    fun endSpeech()
}

/** The counts that words for Kestrel's own voice must still find to start: of its [stops] and of its [switches] of voice. */
internal data class OwnVoiceMark(val stops: Long, val switches: Long)

/** A voice that [AppOffVoice] loaded: it speaks one reply at a time, and stops and closes as [VoicePlayer] does. */
internal interface LoadedVoice {
    /** Speaks [text]; [may] is read right before each sentence plays. */
    fun speak(text: String, may: () -> Boolean = { true }): Deferred<Spoke>

    fun stop()

    suspend fun close()
}

/** Loads Kestrel's voice with the owner's [VoiceOptions] from [engines], at his [speed] of each reply, and plays it on the assistant stream. */
internal fun playerVoices(context: Context, engines: VoiceEngines, speed: () -> Float): suspend (VoiceOptions) -> LoadedVoice = { options ->
    val synthesizer = withContext(Dispatchers.Default) { engines.synthesizer(options, speed = speed) }
    try {
        PlayerVoice(VoicePlayer(context, synthesizer), synthesizer)
    } catch (e: Exception) {
        synthesizer.close()
        throw e
    }
}

private class PlayerVoice(private val player: VoicePlayer, private val synthesizer: Synthesizer) : LoadedVoice {
    override fun speak(text: String, may: () -> Boolean): Deferred<Spoke> = player.speak(text, may)

    override fun stop() = player.stop()

    // As VoiceSession.close does: the player stops using the voice before the voice closes.
    override suspend fun close() {
        player.close()
        synthesizer.close()
    }
}

/**
 * Kestrel's voice with listening off (design 10.6 and 11 of sub-project 7; plan 7F). With "Speak replies to typed requests"
 * on, a typed conversation's words reach the voice channel while Kestrel is off, and this speaks them with the owner's voice
 * and speed ([options]), on the assistant stream as Kestrel always speaks (spec 8.4), inside [foreground], which adds
 * mediaPlayback to the goal's service as Android 17 asks of audio in the background (plan 7E). The voice loads ([load]) for
 * the first reply and closes [idleMillis] after the last one has ended in any way, so that a goal's words and its report
 * load it once. A voice that does not load or does not speak is reported by its class, and the words stay on the bar. One
 * reply at a time, in order. Each sentence plays only while [mayTalk] holds, read right before it, because the voice can take
 * seconds to load and to make the sound (spec 8.4).
 *
 * The one stop rule: the owner's [stop] ends the reply that it speaks, and a reply whose words came before the stop never
 * starts, whether it waits for its turn, for the voice to load or for the service's mediaPlayback. A reply whose caller is
 * cancelled ends as well. Turning Kestrel on ([endSpeech]) ends the reply that plays, and a reply whose mark came before it
 * does not start: it goes back to the voice channel for the voice session.
 *
 * Each reply plays on [playback] of the loaded voice, which is the voice itself outside the device tests, and its stops go
 * to that voice too. After each unload that closes the voice, 30 s after its last reply or before it loads another
 * voice, also when its close fails, and after a load that failed, [voiceClosed] lets the native allocator return
 * its memory to the system (design spec, section 8.5).
 */
internal class AppOffVoice(
    private val load: suspend (VoiceOptions) -> LoadedVoice,
    private val options: suspend () -> VoiceOptions,
    private val foreground: suspend (suspend () -> Unit) -> Unit,
    private val scope: CoroutineScope,
    private val report: (String, Throwable) -> Unit,
    private val idleMillis: Long = IDLE_MILLIS,
    private val playback: (LoadedVoice) -> LoadedVoice = { it },
    private val voiceClosed: suspend () -> Unit = {},
    private val mayTalk: () -> Boolean = { true },
) : OffVoice {
    private class Loaded(val options: VoiceOptions, val voice: LoadedVoice)

    private val mutex = Mutex()

    // Changed under the mutex; read by toString() without it.
    @Volatile
    private var loaded: Loaded? = null
    private var closing: Job? = null

    // A reply starts only under [stopLock] and only while [stopCount] is the count that held when its words came, and a
    // stop counts and stops the voice under the same lock, so that no reply starts after a stop that came after its words.
    private val stopLock = Any()
    private var stopCount = 0L

    // How many times Kestrel turned on (endSpeech): a reply starts only while this is the count that held when the voice
    // channel chose this voice for it.
    private var endCount = 0L

    // The voice that plays the reply now, which a stop ends. Set and cleared under stopLock.
    private var playing: LoadedVoice? = null

    override fun mark(asked: Long): OwnVoiceMark = OwnVoiceMark(asked, synchronized(stopLock) { endCount })

    override val stops: Long get() = synchronized(stopLock) { stopCount }

    override suspend fun speak(text: String, mark: OwnVoiceMark, may: () -> Boolean): Boolean =
        mutex.withLock {
            using { loadedVoice()?.let { say(it, text, mark) { mayTalk() && may() } } ?: true }
        }

    override suspend fun speakNow(text: String, mark: OwnVoiceMark) {
        if (!mutex.tryLock()) return
        val ready = try {
            val voice = loaded?.takeIf { it.options.sameVoice(options()) }?.voice
            if (voice != null) using { say(voice, text, mark, mayTalk) }
            voice != null
        } finally {
            mutex.unlock()
        }
        if (!ready) scope.launch { mutex.withLock { using { loadedVoice() } } }
    }

    // Under the mutex: runs [use], and unloads the voice [idleMillis] after it unless another use comes first.
    private suspend fun <T> using(use: suspend () -> T): T {
        closing?.cancel()
        try {
            return use()
        } finally {
            closing = scope.launch {
                delay(idleMillis)
                mutex.withLock { unload() }
            }
        }
    }

    // Under the mutex: the owner's voice, loaded first when it is not, or null after a load that failed and was reported.
    private suspend fun loadedVoice(): LoadedVoice? = try {
        voiceFor(options())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report("Loading Kestrel's voice with listening off", e)
        null
    }

    private suspend fun say(voice: LoadedVoice, text: String, mark: OwnVoiceMark, may: () -> Boolean): Boolean {
        when (startOf(mark)) {
            Start.STOPPED -> return true
            Start.SWITCHED -> return false
            Start.GO -> Unit
        }
        var took = true
        try {
            foreground { took = play(voice, text, mark, may) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Speaking with Kestrel's voice with listening off", e)
        }
        return took
    }

    private suspend fun play(loadedVoice: LoadedVoice, text: String, mark: OwnVoiceMark, may: () -> Boolean): Boolean {
        val voice = playback(loadedVoice)
        if (!may()) return true
        val reply = synchronized(stopLock) {
            when (startOf(mark)) {
                Start.GO -> {
                    playing = voice
                    voice.speak(text, may)
                }
                Start.STOPPED -> return true
                Start.SWITCHED -> return false
            }
        }
        try {
            reply.await()
        } finally {
            if (!reply.isCompleted) voice.stop()
            synchronized(stopLock) { playing = null }
        }
        return true
    }

    private enum class Start { GO, STOPPED, SWITCHED }

    // Whether the words of [mark] may start now: a stop after them ends them, and a switch of voice after them gives them
    // to the voice session. Takes stopLock, which a caller may hold already.
    private fun startOf(mark: OwnVoiceMark): Start = synchronized(stopLock) {
        when {
            stopCount != mark.stops -> Start.STOPPED
            endCount != mark.switches -> Start.SWITCHED
            else -> Start.GO
        }
    }

    private suspend fun voiceFor(wanted: VoiceOptions): LoadedVoice {
        loaded?.takeIf { it.options.sameVoice(wanted) }?.let { return it.voice }
        unload()
        // A voice that loaded is always kept, also when the caller is cancelled meanwhile, so that it closes with the idle
        // unload and never leaves its native memory behind. A load that failed ends its engines too: it may have loaded
        // a part of the voice and freed it again.
        val voice = withContext(NonCancellable) {
            try {
                load(wanted)
            } catch (e: Throwable) {
                endVoice(null)
                throw e
            }
        }
        loaded = Loaded(wanted, voice)
        return voice
    }

    private suspend fun unload() {
        val current = loaded ?: return
        loaded = null
        endVoice(current.voice)
    }

    /**
     * Section 8.5: the one end of a voice's engines, as Listening's endEngines is for the voice session's. [voice] closes
     * when there is one, and a close that fails is reported by its class; then [voiceClosed] lets the native allocator
     * return the memory that the voice, or a load that failed, freed. A cancelled caller does not stop it.
     */
    private suspend fun endVoice(voice: LoadedVoice?) = withContext(NonCancellable) {
        if (voice != null) {
            try {
                voice.close()
            } catch (e: Exception) {
                report("Closing Kestrel's voice with listening off", e)
            }
        }
        voiceClosed()
    }

    override fun stop() {
        synchronized(stopLock) {
            stopCount++
            playing?.stop()
        }
    }

    override fun endSpeech() {
        synchronized(stopLock) {
            endCount++
            playing?.stop()
        }
    }

    override fun toString(): String = "AppOffVoice(loaded=${loaded != null})"

    companion object {
        /** How long the voice stays loaded after the last reply. */
        const val IDLE_MILLIS = 30_000L
    }
}
