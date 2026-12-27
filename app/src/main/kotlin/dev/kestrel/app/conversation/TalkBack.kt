package dev.kestrel.app.conversation

import android.app.NotificationManager
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import dev.kestrel.voice.speak.VoicePlayer

/**
 * What the phone's sound says about speaking aloud (spec 8.4): whether the ringer is on, not silent or on vibrate, whether
 * Do Not Disturb is on, whether Kestrel's voice would play in a [headset] that only the owner hears, and whether a call rings
 * or lasts, an app's own call too.
 */
internal data class PhoneSound(val ringerOn: Boolean, val doNotDisturb: Boolean, val headset: Boolean, val inCall: Boolean)

/**
 * Whether Kestrel may speak when the owner did not speak to it: a typed request's replies and a task's progress (spec 8.4).
 * The phone's own silence decides it, so that Kestrel needs no quiet hours of its own; through a headset only the owner
 * hears it, and over a call it never speaks. A spoken request is answered aloud in any case.
 */
internal object TalkBack {
    fun may(sound: PhoneSound): Boolean = !sound.inCall && (sound.headset || (sound.ringerOn && !sound.doNotDisturb))
}

/** Reads the [PhoneSound] now, without a permission. */
internal class AndroidPhoneSound(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    fun read(): PhoneSound = PhoneSound(
        ringerOn = audio.ringerMode == AudioManager.RINGER_MODE_NORMAL,
        doNotDisturb = notifications.currentInterruptionFilter in FILTERS,
        headset = headset(),
        // Every other mode is a call that rings, lasts, is screened or is redirected.
        inCall = audio.mode != AudioManager.MODE_NORMAL,
    )

    // The outputs that Android routes Kestrel's voice to now, which a connected headset need not be among. An output that
    // Android can't name, or a second one beside the headset, counts as a speaker.
    private fun headset(): Boolean {
        val route = audio.getAudioDevicesForAttributes(VoicePlayer.ATTRIBUTES)
        return route.isNotEmpty() && route.all { it.type in HEADSETS }
    }

    private companion object {
        val FILTERS = setOf(
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            NotificationManager.INTERRUPTION_FILTER_ALARMS,
            NotificationManager.INTERRUPTION_FILTER_NONE,
        )

        // Without a Bluetooth permission, Android gives classic Bluetooth earbuds the types of a Bluetooth speaker
        // (TYPE_BLUETOOTH_A2DP) and of a car's hands-free kit (TYPE_BLUETOOTH_SCO), so neither type counts.
        val HEADSETS = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
        )
    }
}
