package dev.kestrel.app

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** How the settings app asks Android for permissions (spec 13.6). */
@RunWith(RobolectricTestRunner::class)
class PermissionRequestsTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val activity = controller.get()
    private var answers = 0
    private var settingsOpened = 0
    private val requests = PermissionRequests(activity, { answers++ }) { settingsOpened++ }

    @Before
    fun start() {
        controller.setup()
    }

    private fun refusedBefore(refused: Boolean) =
        shadowOf(application.packageManager).setShouldShowRequestPermissionRationale(PERMISSION, refused)

    // As Android itself hands the answer to the activity.
    @Suppress("DEPRECATION")
    private fun refuse() {
        val request = shadowOf(activity).lastRequestedPermission
        assertArrayEquals(arrayOf(PERMISSION), request.requestedPermissions)
        activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED))
    }

    @Test
    fun askingOnceStaysSilentAfterARefusal() {
        refusedBefore(true)
        requests.askOnce(PERMISSION)
        assertNull(shadowOf(activity).lastRequestedPermission)

        // The owner's own tap on the button asks again.
        requests.ask(PERMISSION)
        refuse()
        assertEquals(1, answers)
        assertEquals(0, settingsOpened)
    }

    // Android shows no dialog after two refusals: the button leads to the app's settings, the switch to nothing.
    @Test
    fun theSwitchOpensNoSettingsWhenAndroidShowsNoDialog() {
        requests.askOnce(PERMISSION)
        refuse()
        assertEquals(1, answers)
        assertEquals(0, settingsOpened)
    }

    @Test
    fun theButtonOpensTheAppsSettingsWhenAndroidShowsNoDialog() {
        requests.ask(PERMISSION)
        refuse()
        assertEquals(1, answers)
        assertEquals(1, settingsOpened)
    }
    private companion object {
        const val PERMISSION = Manifest.permission.BLUETOOTH_CONNECT
    }
}
