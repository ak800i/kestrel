package dev.kestrel.app.screen

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.screen.read.keyguardLocked
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Kestrel's one reader of the keyguard ([keyguardLocked]), which closing the shade and the screen readings of `:app` both
 * use, on the swipe lock screen of the clean twin.
 */
@RunWith(AndroidJUnit4::class)
class KeyguardTest {
    @get:Rule
    val screen = ScreenServiceRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun theReaderSeesTheLockScreenAndItsDismissal() = runBlocking {
        screen.onTheLockScreen { assertTrue("The reader did not see the lock screen", context.keyguardLocked()) }

        val unlocked = withTimeoutOrNull(5_000) { while (context.keyguardLocked()) delay(100) } != null
        assertTrue("The reader still saw the lock screen 5 s after its dismissal", unlocked)
    }
}
