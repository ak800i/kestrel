package dev.kestrel.app.conversation

import android.app.NotificationManager
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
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

    @Test
    fun aSilentPhoneOrDoNotDisturbKeepsKestrelQuietUnlessHeadphonesAreConnected() {
        assertTrue(TalkBack.may(PhoneSound(ringerOn = true, doNotDisturb = false, headphones = false)))
        assertFalse(TalkBack.may(PhoneSound(ringerOn = false, doNotDisturb = false, headphones = false)))
        assertFalse(TalkBack.may(PhoneSound(ringerOn = true, doNotDisturb = true, headphones = false)))
        assertTrue(TalkBack.may(PhoneSound(ringerOn = false, doNotDisturb = true, headphones = true)))
    }

    @Test
    fun theRingersSilentAndVibrateModesAreNotOn() {
        val sound = AndroidPhoneSound(context)
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        assertEquals(PhoneSound(ringerOn = true, doNotDisturb = false, headphones = false), sound.read())

        for (mode in listOf(AudioManager.RINGER_MODE_VIBRATE, AudioManager.RINGER_MODE_SILENT)) {
            audio.ringerMode = mode
            assertFalse("$mode", sound.read().ringerOn)
        }
    }

    @Test
    fun everyDoNotDisturbFilterCountsAndTheOrdinaryOneDoesNot() {
        val sound = AndroidPhoneSound(context)
        shadowOf(notifications).setNotificationPolicyAccessGranted(true)
        for (filter in listOf(NotificationManager.INTERRUPTION_FILTER_PRIORITY, NotificationManager.INTERRUPTION_FILTER_ALARMS, NotificationManager.INTERRUPTION_FILTER_NONE)) {
            notifications.setInterruptionFilter(filter)
            assertTrue("$filter", sound.read().doNotDisturb)
        }

        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        assertFalse(sound.read().doNotDisturb)
    }

    @Test
    fun aHeadsetIsHeadphonesAndThePhonesOwnSpeakerIsNot() {
        fun outputs(vararg types: Int) = shadowOf(audio).setOutputDevices(types.map { AudioDeviceInfoBuilder.newBuilder().setType(it).build() })
        val sound = AndroidPhoneSound(context)
        outputs(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLE_SPEAKER)
        assertFalse(sound.read().headphones)

        for (type in listOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)) {
            outputs(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, type)
            assertTrue("$type", sound.read().headphones)
        }
    }
}
