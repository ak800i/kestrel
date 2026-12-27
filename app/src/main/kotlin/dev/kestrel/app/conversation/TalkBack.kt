package dev.kestrel.app.conversation

import android.app.NotificationManager
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * What the phone's sound says about speaking aloud (spec 8.4): whether the ringer is on, not silent or on vibrate, whether
 * Do Not Disturb is on, and whether headphones or earbuds are connected.
 */
internal data class PhoneSound(val ringerOn: Boolean, val doNotDisturb: Boolean, val headphones: Boolean)

/**
 * Whether Kestrel may speak when the owner did not speak to it: a typed request's replies and a task's progress (spec 8.4).
 * The phone's own silence decides it, so that Kestrel needs no quiet hours of its own; through headphones only the owner
 * hears it. A spoken request is answered aloud in any case.
 */
internal object TalkBack {
    fun may(sound: PhoneSound): Boolean = sound.headphones || (sound.ringerOn && !sound.doNotDisturb)
}

/** Reads the [PhoneSound] now, without a permission. */
internal class AndroidPhoneSound(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    fun read(): PhoneSound = PhoneSound(
        ringerOn = audio.ringerMode == AudioManager.RINGER_MODE_NORMAL,
        doNotDisturb = notifications.currentInterruptionFilter in FILTERS,
        headphones = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONES },
    )

    private companion object {
        val FILTERS = setOf(
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            NotificationManager.INTERRUPTION_FILTER_ALARMS,
            NotificationManager.INTERRUPTION_FILTER_NONE,
        )

        // Android gives a Bluetooth speaker the type of Bluetooth headphones, TYPE_BLUETOOTH_A2DP, so it counts as them.
        val HEADPHONES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )
    }
}
