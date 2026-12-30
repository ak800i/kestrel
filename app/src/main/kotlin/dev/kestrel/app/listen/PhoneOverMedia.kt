package dev.kestrel.app.listen

import dev.kestrel.voice.listen.MicrophoneWay
import dev.kestrel.voice.listen.OverMedia
import dev.kestrel.voice.listen.PlayedSound
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * The ways to hear the owner over the phone's sound that count now (design spec, section 8.11). [compares]: the comparison on the
 * page tries them out, also with none on, so that it needs to know whether the phone plays.
 */
internal data class OverSoundChoice(val callMicrophone: Boolean = false, val filter: Boolean = false, val compares: Boolean = false) {
    /** Whether Kestrel has any reason to follow the phone's sound. With both switches off it has none. */
    val follows: Boolean get() = callMicrophone || filter || compares
}

/** How the filter of the phone's own sound stands (design spec, section 8.11). */
enum class FilterNow {
    /** The owner has not turned it on, or nothing plays. */
    OFF,

    /** Android needs the owner's yes before it gives Kestrel the sound. */
    ASKS,
    STARTS,

    /** It gets the sound that the phone plays. */
    WORKS,

    /** The app that plays gives its sound to no other app, or plays nothing that can be heard. */
    SILENT,
    FAILED,
}

/**
 * How Kestrel hears the owner over the phone's own sound right now (design spec, section 8.11), for the page "Hearing you over
 * music": whether a recording runs, whether the phone's loudspeaker [plays] media, the [way] in which Kestrel records,
 * whether the call microphone's mode was [refused] since this media started, how the [filter] stands, and by how many
 * decibels it lowers what the microphone hears.
 */
data class HearingNow(
    val recording: Boolean = false,
    val plays: Boolean = false,
    val way: MicrophoneWay = MicrophoneWay.USUAL,
    val refused: Boolean = false,
    val filter: FilterNow = FilterNow.OFF,
    val reduction: Int = 0,
)

/**
 * Decides for every microphone of Kestrel's how it hears the owner while the phone's loudspeaker plays media (design spec,
 * section 8.11), by the owner's [choice]. Both ways run only while [playing] says so: without media the phone has nothing to
 * take out. [playing] is collected only while a recording runs and a way is on, so that Kestrel follows the phone's sound only
 * then.
 *
 * With both on, one of them works at a time: the filter while it gets the sound, with the usual recording, because the phone's
 * own canceller would change the echo that the filter has learned; and the call microphone's mode while the filter gets none.
 * The filter takes the sound with the owner's [consent], and only while it needs it.
 */
internal class PhoneOverMedia(
    private val scope: CoroutineScope,
    private val choice: StateFlow<OverSoundChoice>,
    private val playing: Flow<Boolean>,
    private val consent: SoundConsent,
    private val report: (String, Throwable) -> Unit,
    private val opening: CoroutineContext = Dispatchers.IO,
) : OverMedia {
    private val state = MutableStateFlow(HearingNow())

    val now: StateFlow<HearingNow> = state.asStateFlow()

    // Guarded by this object.
    private var following: Job? = null

    @Volatile
    override var played: PlayedSound? = null
        private set

    // Why the filter could not be made since it started last.
    @Volatile
    private var broken: Throwable? = null

    override val wanted: MicrophoneWay
        get() {
            val now = state.value
            return if (choice.value.callMicrophone && now.plays && now.filter != FilterNow.WORKS) MicrophoneWay.CALL else MicrophoneWay.USUAL
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun started(): Unit = synchronized(this) {
        val before = following
        before?.cancel()
        state.value = HearingNow(recording = true)
        following = scope.launch {
            // A lesson can borrow the microphone while the previous capture is still closing.
            before?.join()
            combine(
                choice.map { it.follows }.distinctUntilChanged()
                    .flatMapLatest { follows -> if (follows) playing.catch { report("Following the phone's sound", it) } else flowOf(false) },
                choice.map { it.filter }.distinctUntilChanged(),
                consent.given,
            ) { plays, filter, given ->
                val stands = when {
                    !plays || !filter -> FilterNow.OFF
                    given -> FilterNow.STARTS
                    else -> FilterNow.ASKS
                }
                plays to stands
            }.distinctUntilChanged().collectLatest { (plays, stands) ->
                // Both at once, so that the microphone never starts to change its way for a moment.
                state.update { it.copy(plays = plays, refused = it.refused && plays, filter = stands, reduction = 0) }
                if (stands == FilterNow.STARTS) filter()
            }
        }
    }

    // Gives the microphone the phone's sound until this is cancelled or the sound fails.
    private suspend fun filter() {
        broken = null
        var sound: PlayedSound? = null
        try {
            withContext(opening) { sound = consent.open() }
            val open = checkNotNull(sound)
            played = open
            while (true) {
                val error = open.error ?: broken
                if (error != null) throw error
                val status = when {
                    open.comes -> FilterNow.WORKS
                    open.silent -> FilterNow.SILENT
                    else -> FilterNow.STARTS
                }
                state.update { it.copy(filter = status) }
                delay(LOOK_MILLIS)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Also a library that does not load. Kestrel listens on without the filter.
            report("Filtering the phone's sound", e)
            state.update { it.copy(filter = FilterNow.FAILED) }
        } finally {
            played = null
            sound?.close()
        }
    }

    override fun records(way: MicrophoneWay) = state.update { it.copy(way = way) }

    override fun refused(way: MicrophoneWay, error: Exception?) {
        state.update { it.copy(refused = true) }
        // Logged by its class and stack frames only (section 13.5).
        error?.let { report("Recording in the call microphone's mode", it) }
    }

    override fun filtered(reduction: Float) = state.update { it.copy(reduction = reduction.toInt()) }

    override fun filterFailed(error: Throwable) {
        broken = error
    }

    override fun stopped(): Unit = synchronized(this) {
        following?.cancel()
        played = null
        state.value = HearingNow()
    }

    private companion object {
        /** How often it looks whether the sound comes. */
        const val LOOK_MILLIS = 500L
    }
}
