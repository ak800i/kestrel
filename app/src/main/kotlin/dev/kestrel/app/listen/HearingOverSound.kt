package dev.kestrel.app.listen

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The app's part that hears the owner over the phone's own sound (design spec, section 8.11): [overMedia] for every microphone
 * of Kestrel's, and [mediaSound], which asks him for that sound.
 *
 * Listening's microphones need this part, and it needs the owner's options as Listening read them and whether Kestrel is on. So
 * it is made without Listening and works as with both switches off, until Listening gives it those two through [follow].
 * [playing], [consent] and [offer] are as in [PhoneOverMedia] and [MediaSound]; [main] runs on the main thread.
 */
internal class HearingOverSound(
    scope: CoroutineScope,
    private val main: CoroutineScope,
    playing: Flow<Boolean>,
    private val consent: OwnersConsent,
    offer: SoundOffer,
    report: (String, Throwable) -> Unit,
) {
    // Guarded by this object: the owner's switches, and what the comparison tries out in their place.
    private var chosen = OverSoundChoice()
    private var trial: OverSoundChoice? = null
    private val choice = MutableStateFlow(OverSoundChoice())

    val overMedia = PhoneOverMedia(scope, choice, playing, consent, report)
    val mediaSound = MediaSound(consent, offer)

    /** Whether the owner lets Kestrel take the phone's own sound now. */
    val allowed: StateFlow<Boolean> get() = consent.given

    /** Follows the owner's options and whether Kestrel is on, from Listening. Called once. */
    fun follow(options: Flow<ListeningOptions>, kestrelOn: Flow<Boolean>) {
        main.launch {
            options.collect {
                synchronized(this@HearingOverSound) {
                    chosen = OverSoundChoice(it.callMicrophone, it.filterMedia)
                    choose()
                }
            }
        }
        // The comparison needs the sound too, also while his own switch is off. The page asks for it there, and no notification.
        val need = combine(choice, overMedia.now) { choice, now ->
            SoundNeed(wanted = choice.filter || choice.compares, offers = choice.filter && !choice.compares && now.plays)
        }
        mediaSound.follow(main, need, kestrelOn)
    }

    /** Lets [other] count in place of the owner's switches until null gives them back. It is stored nowhere. */
    fun tryOut(other: OverSoundChoice?) = synchronized(this) {
        trial = other
        choose()
    }

    private fun choose() {
        choice.value = trial ?: chosen
    }
}
