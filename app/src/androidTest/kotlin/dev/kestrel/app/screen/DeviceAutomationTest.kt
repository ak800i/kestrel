package dev.kestrel.app.screen

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kestrel.devicetest.DeviceAutomation
import dev.kestrel.screen.overlay.CardQuestion
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The device tests' one UiAutomation ([DeviceAutomation]; plan 8F's gate 94): a shell command that any test sends through
 * it leaves Kestrel's accessibility service on and the rule's interactive windows readable, so the next card's buttons are
 * found, as every later test of the run needs.
 */
@RunWith(AndroidJUnit4::class)
class DeviceAutomationTest {
    @get:Rule
    val screen = ScreenServiceRule()

    @Test
    fun aShellCommandOfAnyDeviceTestKeepsKestrelsServiceAndTheCardsButtonsReadable() = runBlocking {
        screen.open("ViewsActivity", "Views fixture")

        DeviceAutomation.shell("true")

        val answer = async { screen.session.ask(CardQuestion(1, "Send a test message?", listOf("Confirm", "Cancel"), more = "More")) { SystemClock.uptimeMillis() } }
        try {
            val confirm = withTimeoutOrNull(5_000) {
                var found = screen.overlayButton("Confirm")
                while (found == null) {
                    delay(100)
                    found = screen.overlayButton("Confirm")
                }
                found
            }
            assertNotNull("The card's Confirm button could not be read after a shell command", confirm)
        } finally {
            answer.cancel()
        }
    }
}
