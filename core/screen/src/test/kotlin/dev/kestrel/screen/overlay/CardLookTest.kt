package dev.kestrel.screen.overlay

import android.graphics.Color
import android.widget.Button
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The question card follows Android's dark mode, and its words stay readable in both modes (spec 9.4). */
@RunWith(RobolectricTestRunner::class)
class CardLookTest {
    // The contrast of [text], which may be translucent, over [background].
    private fun contrast(text: Int, background: Int): Float {
        val share = Color.alpha(text) / 255f
        fun mixed(part: (Int) -> Int) = (part(text) * share + part(background) * (1 - share)).toInt()
        val drawn = Color.rgb(mixed(Color::red), mixed(Color::green), mixed(Color::blue))
        val (dark, light) = listOf(Color.luminance(drawn), Color.luminance(background)).sorted()
        return (light + 0.05f) / (dark + 0.05f)
    }

    private fun checkTheCard(night: Boolean) {
        val look = CardLook.of(RuntimeEnvironment.getApplication())

        assertEquals(night, Color.luminance(look.background) < 0.5f)
        assertTrue("the question: ${contrast(look.text, look.background)}", contrast(look.text, look.background) >= 7f)
        assertTrue("the line below it: ${contrast(look.quietText, look.background)}", contrast(look.quietText, look.background) >= 4.5f)
        val label = Button(look.context).currentTextColor
        assertEquals("the buttons are of the card's own theme", night, Color.luminance(label) > 0.5f)
    }

    @Test
    @Config(qualifiers = "notnight")
    fun aLightPhoneGetsALightCard() = checkTheCard(night = false)

    @Test
    @Config(qualifiers = "night")
    fun aDarkPhoneGetsADarkCard() = checkTheCard(night = true)
}
