package dev.kestrel.app.listen

import dev.kestrel.voice.listen.MicrophoneWay
import dev.kestrel.voice.listen.OverMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * How Kestrel hears the owner over the phone's own sound right now (design spec, section 8.11), for the page "Hearing you over
 * music": whether a recording runs, whether the phone's loudspeaker [plays] media, the [way] in which Kestrel records, and
 * whether the call microphone's mode was [refused] since this media started.
 */
data class HearingNow(
    val recording: Boolean = false,
    val plays: Boolean = false,
    val way: MicrophoneWay = MicrophoneWay.USUAL,
    val refused: Boolean = false,
)

/**
 * Decides for every microphone of Kestrel's how it hears the owner while the phone's loudspeaker plays media (design spec,
 * section 8.11), by the owner's [options]. The call microphone's mode is used only while [playing] says so: without media the
 * phone has nothing to take out, and its processing for calls could cost words. [playing] is collected only while a
 * recording runs, so that Kestrel follows the phone's sound only while it listens.
 */
internal class PhoneOverMedia(
    private val scope: CoroutineScope,
    private val options: StateFlow<ListeningOptions>,
    private val playing: Flow<Boolean>,
    private val report: (String, Throwable) -> Unit,
) : OverMedia {
    private val state = MutableStateFlow(HearingNow())

    val now: StateFlow<HearingNow> = state.asStateFlow()

    // Guarded by this object.
    private var following: Job? = null

    override val wanted: MicrophoneWay
        get() = if (options.value.callMicrophone && state.value.plays) MicrophoneWay.CALL else MicrophoneWay.USUAL

    override fun started(): Unit = synchronized(this) {
        following?.cancel()
        state.value = HearingNow(recording = true)
        following = scope.launch {
            playing.catch { report("Following the phone's sound", it) }.collect { plays ->
                state.update { it.copy(plays = plays, refused = it.refused && plays) }
            }
        }
    }

    override fun records(way: MicrophoneWay) = state.update { it.copy(way = way) }

    override fun refused(way: MicrophoneWay, error: Exception?) {
        state.update { it.copy(refused = true) }
        // Logged by its class and stack frames only (section 13.5).
        error?.let { report("Recording in the call microphone's mode", it) }
    }

    override fun stopped(): Unit = synchronized(this) {
        following?.cancel()
        following = null
        state.value = HearingNow()
    }
}
