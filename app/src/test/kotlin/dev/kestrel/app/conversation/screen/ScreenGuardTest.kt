package dev.kestrel.app.conversation.screen

import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.window.Dialog
import dev.kestrel.app.R
import dev.kestrel.app.settings.FakeSettingsData
import dev.kestrel.app.settings.SafetyPage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The owner's switch "Allow screenshots of Kestrel" (D35; spec 22.2.4) on the windows of Kestrel's screens. */
@RunWith(RobolectricTestRunner::class)
class ScreenGuardTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val allowed = MutableStateFlow(false)

    // Whether each open window is kept out of screenshots.
    private fun secure(): List<Boolean> {
        compose.waitForIdle()
        return compose.runOnIdle { WindowInspector.getGlobalWindowViews().filter(View::isAttachedToWindow).map(::isSecure) }
    }

    private fun isSecure(window: View): Boolean = (window.layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test
    fun theSwitchWorksAtOnceForTheOpenWindowsWithTheirDialogsAndMenus() {
        compose.runOnUiThread { ScreenGuard.secure(compose.activity, allowed) }
        compose.setContent {
            CompositionLocalProvider(LocalScreenshotsAllowed provides allowed) {
                Dialog({}) {
                    GuardWindow()
                    Text("Dialog")
                }
                DropdownMenu(expanded = true, {}) {
                    GuardWindow()
                    Text("Menu")
                }
            }
        }

        assertEquals(listOf(true, true, true), secure())
        allowed.value = true
        assertEquals(listOf(false, false, false), secure())
        allowed.value = false
        assertEquals(listOf(true, true, true), secure())
    }

    // A window with a field for a key stays out of screenshots until the last such field is gone.
    @Test
    fun aWindowWithAKeyIsAlwaysSecure() {
        var fields by mutableStateOf(0)
        compose.setContent { repeat(fields) { SecretWindow() } }

        val seen = listOf(0, 2, 1, 0).map { count ->
            fields = count
            secure().single()
        }

        assertEquals(listOf(false, true, true, false), seen)
    }

    @Test
    fun theSafetyPageTurnsScreenshotsOnAndSaysWhatTheyShow() {
        val data = FakeSettingsData()
        val text = { id: Int -> compose.activity.getString(id) }
        compose.setContent { Column { SafetyPage(data) {} } }

        compose.onNodeWithText(text(R.string.safety_allow_screenshots_detail)).assertExists()
        assertEquals(false, data.allowScreenshots.value)
        compose.onNodeWithText(text(R.string.safety_allow_screenshots)).performClick()
        compose.waitForIdle()

        assertTrue(data.allowScreenshots.value)
    }
}
