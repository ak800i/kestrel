package dev.kestrel.app.update

import android.Manifest
import android.app.Application
import android.media.AudioManager
import android.telecom.TelecomManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AndroidUpdatePhoneTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val phone = AndroidUpdatePhone(context, { true }, { true })

    @Test
    fun aCallThatRingsOrLastsIsKnownByTheSoundAlsoWithoutThePhonePermission() {
        assertFalse(phone.inCall())
        for (mode in listOf(AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)) {
            audio.mode = mode
            assertTrue("$mode", phone.inCall())
        }
    }

    // A phone on silent or vibrate plays no ringtone, so its sound says nothing of the call.
    @Test
    fun aCallThatRingsInSilenceIsKnownWithThePhonePermission() {
        shadowOf(context).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        assertFalse(phone.inCall())
        shadowOf(context.getSystemService(TelecomManager::class.java)).setIsInCall(true)
        assertTrue(phone.inCall())
    }
}
