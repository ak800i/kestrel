package dev.kestrel.app.screen

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [StartingWindow.listed] on the lines of `dumpsys window windows` that kestrel-api37b gave on 2026-12-09 right after a
 * cold boot, when a screenshot of the fixture app's secure window showed its splash screen.
 */
@RunWith(AndroidJUnit4::class)
class StartingWindowTest {
    private fun window(index: Int, name: String) = "  Window #$index Window{d531931 u0 $name}:\n    mDisplayId=0 rootTaskId=1 mSession=Session{b649a05 7554:u0a10236}"

    private val app = window(9, "dev.kestrel.testapp/dev.kestrel.testapp.SecureActivity")

    @Test
    fun theSplashScreenIsListedWhileItShowsAndWhileItsAnimationTakesItAway() {
        assertTrue(StartingWindow.listed(window(8, "Splash Screen dev.kestrel.testapp") + "\n" + app, FIXTURES))
        assertTrue(StartingWindow.listed(window(8, "Splash Screen dev.kestrel.testapp EXITING") + "\n" + app, FIXTURES))
    }

    @Test
    fun theAppsOwnWindowAndAnotherAppsSplashScreenAreNone() {
        assertFalse(StartingWindow.listed(app, FIXTURES))
        assertFalse(StartingWindow.listed(window(8, "Splash Screen dev.kestrel") + "\n" + app, FIXTURES))
        assertFalse(StartingWindow.listed(window(8, "Splash Screen dev.kestrel.testapp2") + "\n" + app, FIXTURES))
    }

    @Test
    fun aDumpWithoutAnyWindowIsAnErrorAndNotAnEmptyScreen() {
        // Such as the answer of a shell that lacks the permission to dump, or of a command whose output changed.
        for (dump in listOf("", "Permission Denial: can't dump WindowManager from pid=1, uid=2000")) {
            val error = assertThrows(IllegalStateException::class.java) { StartingWindow.listed(dump, FIXTURES) }
            assertTrue(error.message, error.message!!.contains("no window"))
        }
    }

    private companion object {
        const val FIXTURES = ScreenServiceRule.FIXTURES
    }
}
