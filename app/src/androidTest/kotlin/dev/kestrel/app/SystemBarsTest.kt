package dev.kestrel.app

import android.app.Activity
import android.content.Intent
import android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
import android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.conversation.screen.ConversationActivity
import dev.kestrel.app.customization.screen.CustomizationsActivity
import dev.kestrel.devicetest.DeviceAutomation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Kestrel's full-screen activities draw edge to edge, under transparent system bars, so the bars' icons must stay readable
 * over Kestrel's own screens in Android's light and dark mode alike (release 1.2.1: in dark mode the owner's phone drew
 * white icons over Kestrel's light screens). Kestrel's look is light in both modes, so each of these activities asks
 * Android for dark status-bar and navigation-bar icons (`APPEARANCE_LIGHT_*`) in both. Each test puts the UI mode back.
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
    }

    @Test
    fun theBarsDrawDarkIconsOverKestrelsScreensInLightMode() = checkEveryScreen(night = false)

    @Test
    fun theBarsDrawDarkIconsOverKestrelsScreensInDarkMode() = checkEveryScreen(night = true)

    private fun checkEveryScreen(night: Boolean) {
        NightMode.set(if (night) NightMode.YES else NightMode.NO)
        awaitNightMode(night)
        for (screen in FULL_SCREEN_ACTIVITIES) {
            ActivityScenario.launch<Activity>(Intent(context, screen)).use { scenario ->
                scenario.onActivity { activity ->
                    val name = screen.simpleName
                    assertEquals("$name runs in the night mode of the test", night, activity.resources.configuration.isNightModeActive)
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

    // Android hands a new UI mode to the process as a configuration change, which comes a moment after the command.
    private fun awaitNightMode(night: Boolean) {
        val deadline = System.nanoTime() + NIGHT_MODE_WAIT_NANOS
        while (context.resources.configuration.isNightModeActive != night && System.nanoTime() < deadline) Thread.sleep(POLL_MILLIS)
        assertTrue("Android's night mode is ${if (night) "on" else "off"}", context.resources.configuration.isNightModeActive == night)
    }

    /** Android's night mode, as `cmd uimode night` reads and sets it for the shell. */
    private object NightMode {
        const val YES = "yes"
        const val NO = "no"
        private val RESTORABLE = setOf(YES, NO, "auto")

        // The command answers "Night mode: no"; a custom schedule could not be put back by its name, so the test refuses it.
        fun read(): String {
            val mode = DeviceAutomation.shell("cmd uimode night").trim().substringAfter("Night mode: ")
            check(mode in RESTORABLE) { "Android's night mode '$mode' could not be put back after the test" }
            return mode
        }

        fun set(mode: String) {
            DeviceAutomation.shell("cmd uimode night $mode")
        }
    }

    private companion object {
        /** Every activity that shows a screen of Kestrel's on the whole display: the conversation, the settings and Customizations. */
        val FULL_SCREEN_ACTIVITIES = listOf(ConversationActivity::class.java, MainActivity::class.java, CustomizationsActivity::class.java)
        const val NIGHT_MODE_WAIT_NANOS = 10_000_000_000L
        const val POLL_MILLIS = 100L
    }
}
