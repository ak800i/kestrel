package dev.kestrel.app

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
import android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.conversation.screen.ConversationActivity
import dev.kestrel.app.customization.screen.CustomizationsActivity
import dev.kestrel.devicetest.DeviceAutomation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Kestrel's full-screen activities draw edge to edge, under transparent system bars, so the bars' icons must stay readable
 * over what Kestrel draws there, in Android's light and dark mode alike (release 1.2.1: in dark mode the owner's phone drew
 * white icons over Kestrel's light screens). Each activity draws its window's background in Kestrel's look, and its bars'
 * icons follow that drawn colour: dark icons (`APPEARANCE_LIGHT_*`) over Kestrel's light background, in both modes. With
 * two- or three-button navigation, Android's scrim behind the buttons follows them too. Each test puts the UI mode and the
 * navigation mode back, and waits until they are back.
 */
class SystemBarsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var nightModeBefore: String

    @Before
    fun readTheNightMode() {
        nightModeBefore = NightMode.read()
    }

    @After
    fun putTheNightModeBack() {
        NightMode.set(nightModeBefore)
        awaitNightMode(nightModeBefore == NightMode.YES)
    }

    @Test
    fun theBarsFollowKestrelsDrawnBackgroundInLightMode() = checkEveryScreen(night = false)

    @Test
    fun theBarsFollowKestrelsDrawnBackgroundInDarkMode() = checkEveryScreen(night = true)

    @Test
    fun theNavigationBarKeepsALightScrimBehindThreeButtons() {
        val before = Navigation.read()
        assumeTrue("This device has no navigation-mode overlays to switch", before != null)
        try {
            Navigation.use(Navigation.THREE_BUTTONS, Navigation.THREE_BUTTONS_MODE)
            for (night in listOf(false, true)) {
                useNightMode(night)
                for (screen in FULL_SCREEN_ACTIVITIES) {
                    ActivityScenario.launch<Activity>(Intent(context, screen)).use { scenario ->
                        val scrim = awaitOn(scenario, "${screen.simpleName}'s scrim behind the three buttons") { activity ->
                            activity.window.decorView.findViewById<View>(android.R.id.navigationBarBackground)
                                ?.takeIf { it.isShown && it.height > 0 }
                                ?.let { (it.background as? ColorDrawable)?.color }
                                ?.takeIf { android.graphics.Color.alpha(it) > 0 }
                        }
                        assertTrue("${screen.simpleName}'s scrim is light behind dark icons", Color(scrim).luminance() > HALF)
                    }
                }
            }
        } finally {
            Navigation.use(checkNotNull(before).overlay, before.mode)
        }
    }

    private fun checkEveryScreen(night: Boolean) {
        useNightMode(night)
        for (screen in FULL_SCREEN_ACTIVITIES) {
            ActivityScenario.launch<Activity>(Intent(context, screen)).use { scenario ->
                scenario.onActivity { activity ->
                    val name = screen.simpleName
                    assertEquals("$name runs in the night mode of the test", night, activity.resources.configuration.isNightModeActive)
                    val drawn = (activity.window.decorView.background as? ColorDrawable)?.color
                    assertEquals("$name draws the background that its bars' icons follow", KestrelLook.colors.background.toArgb(), drawn)
                    assertTrue("$name's drawn background is light", Color(checkNotNull(drawn)).luminance() > HALF)
                    val appearance = checkNotNull(activity.window.insetsController).systemBarsAppearance
                    assertEquals("$name's status bar draws dark icons", APPEARANCE_LIGHT_STATUS_BARS, appearance and APPEARANCE_LIGHT_STATUS_BARS)
                    assertEquals(
                        "$name's navigation bar draws dark icons",
                        APPEARANCE_LIGHT_NAVIGATION_BARS,
                        appearance and APPEARANCE_LIGHT_NAVIGATION_BARS,
                    )
                }
            }
        }
    }

    private fun useNightMode(night: Boolean) {
        NightMode.set(if (night) NightMode.YES else NightMode.NO)
        awaitNightMode(night)
    }

    // Android hands a new UI mode to the process as a configuration change, which comes a moment after the command.
    private fun awaitNightMode(night: Boolean) {
        awaitThat("Android's night mode is ${if (night) "on" else "off"}") { context.resources.configuration.isNightModeActive == night }
    }

    // The decor view lays out the bars' backgrounds once the window's insets arrive, which can follow the activity's start.
    private fun <T : Any> awaitOn(scenario: ActivityScenario<Activity>, what: String, read: (Activity) -> T?): T {
        var value: T? = null
        awaitThat(what) {
            scenario.onActivity { value = read(it) }
            value != null
        }
        return checkNotNull(value)
    }

    /** Android's night mode, as `cmd uimode night` reads and sets it for the shell. */
    private object NightMode {
        const val YES = "yes"
        const val NO = "no"

        // The command answers "Night mode: no". With "auto" or a custom schedule, the test could not tell when the mode that
        // it puts back has arrived, so it refuses them and changes nothing.
        fun read(): String {
            val mode = DeviceAutomation.shell("cmd uimode night").trim().substringAfter("Night mode: ")
            check(mode == YES || mode == NO) { "Android's night mode '$mode' could not be put back after the test" }
            return mode
        }

        fun set(mode: String) {
            DeviceAutomation.shell("cmd uimode night $mode")
        }
    }

    /** Android's navigation mode, which an overlay of SystemUI's navigation-bar category sets. */
    private object Navigation {
        const val THREE_BUTTONS = "com.android.internal.systemui.navbar.threebutton"
        const val THREE_BUTTONS_MODE = "0"
        private val ENABLED = Regex("""\[x]\s+(com\.android\.internal\.systemui\.navbar\.\S+)""")

        class State(val overlay: String, val mode: String)

        /** The enabled navigation-bar overlay and the mode that it sets, or null on a device without them. */
        fun read(): State? = ENABLED.find(DeviceAutomation.shell("cmd overlay list"))?.let { State(it.groupValues[1], mode()) }

        fun use(overlay: String, mode: String) {
            DeviceAutomation.shell("cmd overlay enable-exclusive --category $overlay")
            awaitThat("Android's navigation mode is $mode") { mode() == mode }
        }

        private fun mode(): String = DeviceAutomation.shell("settings get secure navigation_mode").trim()
    }

    private companion object {
        /** Every activity that shows a screen of Kestrel's on the whole display: the conversation, the settings and Customizations. */
        val FULL_SCREEN_ACTIVITIES = listOf(ConversationActivity::class.java, MainActivity::class.java, CustomizationsActivity::class.java)
        const val HALF = 0.5f
        const val WAIT_NANOS = 10_000_000_000L
        const val POLL_MILLIS = 100L

        fun awaitThat(what: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + WAIT_NANOS
            while (!condition() && System.nanoTime() < deadline) Thread.sleep(POLL_MILLIS)
            assertTrue(what, condition())
        }
    }
}
