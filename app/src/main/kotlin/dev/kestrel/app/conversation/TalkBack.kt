package dev.kestrel.app.conversation

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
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

    /** Whether only the owner would hear Kestrel now, as on the lock screen he must. */
    fun onlyTheOwnerHears(sound: PhoneSound): Boolean = sound.headset && !sound.inCall
}

/** Reads the [PhoneSound] now. Only classic Bluetooth earbuds need a permission to count as a headset, BLUETOOTH_CONNECT. */
internal class AndroidPhoneSound(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val bluetooth: BluetoothManager? = context.getSystemService(BluetoothManager::class.java)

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
        return route.isNotEmpty() && route.all { it.type in HEADSETS || (it.type in CLASSIC_BLUETOOTH && isBluetoothHeadset(it.address)) }
    }

    // By the class that the device gives itself. Without the permission Android masks the address and tells no class.
    private fun isBluetoothHeadset(address: String): Boolean {
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return false
        if (!BluetoothAdapter.checkBluetoothAddress(address)) return false
        return bluetooth?.adapter?.getRemoteDevice(address)?.bluetoothClass?.deviceClass in HEADSET_CLASSES
    }

    private companion object {
        val FILTERS = setOf(
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            NotificationManager.INTERRUPTION_FILTER_ALARMS,
            NotificationManager.INTERRUPTION_FILTER_NONE,
        )

        val HEADSETS = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
        )

        // The types of classic Bluetooth earbuds, which a Bluetooth speaker and a car's hands-free kit have too.
        val CLASSIC_BLUETOOTH = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)

        // Not AUDIO_VIDEO_HANDSFREE, which a car's kit reports.
        val HEADSET_CLASSES = setOf(BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES, BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET)
    }
}
