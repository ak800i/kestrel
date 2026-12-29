package dev.kestrel.app

import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Kestrel's screens follow Android's dark mode, and their text and the system bars' icons stay readable in both. */
@RunWith(RobolectricTestRunner::class)
class KestrelLookTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun contrast(one: Color, other: Color): Float {
        val (dark, light) = listOf(one.compositeOver(other).luminance(), other.luminance()).sorted()
        return (light + 0.05f) / (dark + 0.05f)
    }

    @Test
    fun theTextThatKestrelDrawsIsReadableInBothSchemes() {
        for (night in listOf(false, true)) {
            val colors = KestrelLook.colors(night)
            val pairs = mapOf(
                "text" to (colors.onBackground to colors.background),
                "a card" to (colors.onSurfaceVariant to colors.surfaceContainerHighest),
                "a code block" to (colors.onSurface to colors.surfaceVariant),
                "a text button" to (colors.primary to colors.background),
                "a button" to (colors.onPrimary to colors.primary),
                "an error" to (colors.error to colors.background),
            )
            for ((what, pair) in pairs) assertTrue("$what, night=$night: ${contrast(pair.first, pair.second)}", contrast(pair.first, pair.second) >= 4.5f)
        }
    }

    // What a screen draws in Android's mode: whether its background is dark, its bars' icons and its plain text fit it.
    private fun checkTheScreen(night: Boolean) {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            var text = Color.Unspecified
            var background = Color.Unspecified
            scenario.onActivity { activity ->
                activity.setKestrelContent {
                    text = LocalContentColor.current
                    background = MaterialTheme.colorScheme.background
                }
            }
            compose.waitForIdle()
            scenario.onActivity { activity ->
                assertEquals(night, background.luminance() < 0.5f)
                assertEquals(background.toArgb(), (activity.window.decorView.background as ColorDrawable).color)
                assertTrue("the text's contrast is ${contrast(text, background)}", contrast(text, background) >= 7f)
                val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                assertEquals(!night, bars.isAppearanceLightStatusBars)
                assertEquals(!night, bars.isAppearanceLightNavigationBars)
            }
        }
    }

    @Test
    @Config(qualifiers = "notnight")
    fun aLightPhoneGetsALightScreen() = checkTheScreen(night = false)

    @Test
    @Config(qualifiers = "night")
    fun aDarkPhoneGetsADarkScreenWithLightText() = checkTheScreen(night = true)

    @Test
    fun theBarsIconsFollowTheBackgroundThatIsDrawn() {
        assertTrue(KestrelLook.darkBarIconsOver(Color.White))
        assertFalse(KestrelLook.darkBarIconsOver(Color.Black))
    }
}
