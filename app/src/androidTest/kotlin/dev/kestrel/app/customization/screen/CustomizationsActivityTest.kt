package dev.kestrel.app.customization.screen

import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.R
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The Customizations screen's windows and its Back (spec 22.3.7; plan 8C) on kestrel-api37. It reads the owner's store to
 * draw the screen and changes nothing: the dialog is dismissed with Cancel, and the new file's made-up draft is never saved.
 */
class CustomizationsActivityTest {
    @get:Rule
    val compose = createAndroidComposeRule<CustomizationsActivity>()

    private fun text(id: Int): String = compose.activity.getString(id)

    // Spec 22.3.7: the screen's window sets FLAG_SECURE, and so does a dialog's window, which is a window of its own.
    @Test
    fun theScreensWindowAndItsDialogsWindowSetFlagSecure() {
        val deleteAll = text(R.string.customizations_delete_all)
        assertTrue(compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(deleteAll).fetchSemanticsNodes().isNotEmpty() }

        // The dialog's window is the one that the click adds, known by its identity, so that no other window of the
        // process can stand in for it.
        val before = windows().toSet()
        compose.onNodeWithText(deleteAll).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text(R.string.customizations_cancel)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(5_000) { windows().any { it !in before } }

        val dialog = windows().filter { it !in before }.single()
        assertTrue(secure(dialog))
        assertTrue(windows().all(::secure))
        compose.onNodeWithText(text(R.string.customizations_cancel)).performClick()
    }

    // Plan 8C (Task 10's review): the system's Back over an open file returns to the list, and the file's unsaved edit
    // stays, also when Android made the screen again meanwhile, as after a rotation.
    @Test
    fun backOverAnOpenFileReturnsToTheListAndKeepsItsUnsavedEdit() {
        openNewFile()
        compose.onNode(hasSetTextAction() and hasText(text(R.string.customizations_text))).performTextInput(DRAFT)
        // The owner closes the keyboard that the field put up with Back, which leaves him on the file.
        compose.waitUntil(KEYBOARD_MILLIS) { keyboardShown() }
        systemBack()
        compose.waitUntil(KEYBOARD_MILLIS) { !keyboardShown() }
        compose.onNode(hasSetTextAction() and hasText(DRAFT)).assertIsDisplayed()

        systemBack()

        assertTheListShows()
        openNewFile()
        compose.onNode(hasSetTextAction() and hasText(DRAFT)).assertIsDisplayed()

        compose.activityRule.scenario.recreate()

        compose.onNode(hasSetTextAction() and hasText(DRAFT)).assertIsDisplayed()
        systemBack()
        assertTheListShows()
        openNewFile()
        compose.onNode(hasSetTextAction() and hasText(DRAFT)).assertIsDisplayed()
    }

    private fun openNewFile() {
        val newFile = text(R.string.customizations_new_file)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(newFile).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(newFile).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun assertTheListShows() {
        compose.waitUntil(5_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        compose.onAllNodesWithText(text(R.string.customizations_new_file)).assertCountEquals(1)
    }

    // The Back key as the system sends it to the window in front.
    private fun systemBack() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    private fun keyboardShown(): Boolean {
        val root = compose.activity.window.decorView
        var shown = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            shown = ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return shown
    }

    private fun secure(window: View): Boolean = (window.layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    private fun windows(): List<View> {
        var views = emptyList<View>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { views = WindowInspector.getGlobalWindowViews().filter { it.isAttachedToWindow } }
        return views
    }

    private companion object {
        const val DRAFT = "Made-up draft K7"
        const val KEYBOARD_MILLIS = 10_000L
    }
}
