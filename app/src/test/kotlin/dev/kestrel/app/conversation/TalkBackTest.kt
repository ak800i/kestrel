package dev.kestrel.app.conversation

import android.app.NotificationManager
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import dev.kestrel.voice.speak.VoicePlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.AudioDeviceInfoBuilder

/** When Kestrel may speak unasked, by the phone's own silence (spec 8.4). */
@RunWith(RobolectricTestRunner::class)
class TalkBackTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val sound = AndroidPhoneSound(context)

    private fun device(type: Int) = AudioDeviceInfoBuilder.newBuilder().setType(type).build()

    // The devices that are connected, and those of them that Android plays Kestrel's voice on.
    private fun outputs(connected: List<Int>, route: List<Int>) {
        shadowOf(audio).setOutputDevices(connected.map(::device))
        shadowOf(audio).setAudioDevicesForAttributes(VoicePlayer.ATTRIBUTES, ImmutableList.copyOf(route.map(::device)))
    }

    @Test
    fun aSilentPhoneOrDoNotDisturbKeepsKestrelQuietUnlessItsVoicePlaysInAHeadset() {
        val loud = PhoneSound(ringerOn = true, doNotDisturb = false, headset = false, inCall = false)
        assertTrue(TalkBack.may(loud))
        assertFalse(TalkBack.may(loud.copy(ringerOn = false)))
        assertFalse(TalkBack.may(loud.copy(doNotDisturb = true)))
        assertTrue(TalkBack.may(loud.copy(ringerOn = false, doNotDisturb = true, headset = true)))
    }

    @Test
    fun aCallKeepsKestrelQuietAlsoInAHeadset() {
        assertFalse(TalkBack.may(PhoneSound(ringerOn = true, doNotDisturb = false, headset = true, inCall = true)))
        assertFalse(sound.read().inCall)
        for (mode in listOf(AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)) {
            audio.mode = mode
            assertTrue("$mode", sound.read().inCall)
        }
    }

    @Test
    fun theRingersSilentAndVibrateModesAreNotOn() {
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        assertEquals(PhoneSound(ringerOn = true, doNotDisturb = false, headset = false, inCall = false), sound.read())

        for (mode in listOf(AudioManager.RINGER_MODE_VIBRATE, AudioManager.RINGER_MODE_SILENT)) {
            audio.ringerMode = mode
            assertFalse("$mode", sound.read().ringerOn)
        }
    }

    @Test
    fun everyDoNotDisturbFilterCountsAndTheOrdinaryOneDoesNot() {
        shadowOf(notifications).setNotificationPolicyAccessGranted(true)
        for (filter in listOf(NotificationManager.INTERRUPTION_FILTER_PRIORITY, NotificationManager.INTERRUPTION_FILTER_ALARMS, NotificationManager.INTERRUPTION_FILTER_NONE)) {
            notifications.setInterruptionFilter(filter)
            assertTrue("$filter", sound.read().doNotDisturb)
        }

        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        assertFalse(sound.read().doNotDisturb)
    }

    @Test
    fun aHeadsetCountsOnlyWhileKestrelsVoicePlaysInIt() {
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        for (type in listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET)) {
            outputs(connected = listOf(speaker, type), route = listOf(type))
            assertTrue("$type", sound.read().headset)

            outputs(connected = listOf(speaker, type), route = listOf(speaker))
            assertFalse("$type", sound.read().headset)
            outputs(connected = listOf(speaker, type), route = listOf(speaker, type))
            assertFalse("$type", sound.read().headset)
        }
    }

    // A Bluetooth speaker and a car have the type of classic Bluetooth earbuds, and a route that Android can't name is unknown.
    @Test
    fun aBluetoothSpeakerACarAndAnUnknownRouteAreNoHeadset() {
        val loud = listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_BUS,
        )
        for (type in loud) {
            outputs(connected = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, type), route = listOf(type))
            assertFalse("$type", sound.read().headset)
        }
        outputs(connected = listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET), route = emptyList())
        assertFalse(sound.read().headset)
    }
}
