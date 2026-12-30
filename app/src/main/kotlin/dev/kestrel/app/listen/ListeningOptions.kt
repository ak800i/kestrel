package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.WakeUpMode
import kotlinx.serialization.Serializable

/**
 * The owner's choices for listening on the settings pages "Listening and activation" and "Hearing you over music" (design
 * spec, sections 8.5, 8.7, 8.8, 8.11 and 15). [onWakeUp]: what Kestrel does after an unlock. [pauseAfterSilence]: 30 s without speech pause listening.
 * [callCommands]: during a call, Kestrel listens for "Kestrel, hang up", "Kestrel, mute" and "Kestrel, speaker"; the
 * name must come first, because the caller's voice can come through the speaker. [earbudMicrophone]: Kestrel records
 * with a connected Bluetooth headset's microphone. [offerToAsk]: an unnamed "open" phrase that is clearly a task gets the
 * "Ask Kestrel?" offer (section 22.7.2). [callMicrophone]: while the phone's loudspeaker plays media, Kestrel records in the
 * call microphone's mode. [filterMedia]: it takes the media's sound out of the recording. A fresh install, a value that this version cannot read, and a value stored before
 * a choice existed give the defaults.
 */
@Serializable
data class ListeningOptions(
    val onWakeUp: WakeUpMode = WakeUpMode.RESUME,
    val pauseAfterSilence: Boolean = false,
    val callCommands: Boolean = false,
    val earbudMicrophone: Boolean = false,
    val offerToAsk: Boolean = true,
    val callMicrophone: Boolean = false,
    val filterMedia: Boolean = false,
)
