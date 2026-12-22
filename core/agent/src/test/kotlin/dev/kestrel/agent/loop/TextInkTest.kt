package dev.kestrel.agent.loop

import dev.kestrel.agent.loop.InkBox.Companion.DARK
import dev.kestrel.agent.loop.InkBox.Companion.GREY
import dev.kestrel.agent.loop.InkBox.Companion.LIGHT
import dev.kestrel.agent.loop.InkBox.Companion.RED
import dev.kestrel.agent.loop.InkBox.Companion.WHITE
import dev.kestrel.agent.loop.TextInk.Reading
import org.junit.Assert.assertEquals
import org.junit.Test

/** The local reading of a text box's pixels (spec 11.6): what the app drew, or no answer when the text cannot be isolated. */
class TextInkTest {
    @Test
    fun plainTextHasNoMark() {
        assertEquals(seen(), read(InkBox(WHITE).text(GREY)))
        assertEquals(seen(), read(InkBox(DARK).text(LIGHT)))
    }

    @Test
    fun redTextIsRedInALightAndADarkTheme() {
        assertEquals(seen(TextMark.RED), read(InkBox(WHITE).text(RED)))
        assertEquals(seen(TextMark.RED), read(InkBox(DARK).text(DARK_RED)))
    }

    @Test
    fun orangeAmberAndPinkAreNotRed() {
        for (colour in listOf(ORANGE, AMBER, PINK, LIGHT_PINK)) {
            assertEquals(Integer.toHexString(colour), seen(), read(InkBox(WHITE).text(colour)))
        }
    }

    @Test
    fun anAntiAliasedStrikeIsAStrikeInALightAndADarkTheme() {
        assertEquals(seen(TextMark.STRUCK), read(InkBox(WHITE).text(GREY).strike(GREY)))
        assertEquals(seen(TextMark.STRUCK), read(InkBox(DARK).text(LIGHT).strike(LIGHT)))
    }

    @Test
    fun aHighlightedRowIsItsOwnBackground() {
        assertEquals(seen(), read(InkBox(HIGHLIGHT).text(GREY)))
        assertEquals(seen(TextMark.STRUCK), read(InkBox(HIGHLIGHT).text(GREY).strike(GREY)))
    }

    @Test
    fun aColouredBackgroundIsNoInk() {
        assertEquals(seen(), read(InkBox(PEACH).text(GREY)))
        assertEquals(seen(TextMark.RED), read(InkBox(PEACH).text(RED)))
    }

    @Test
    fun aCompoundIconIsNeitherTheTextsColourNorABreakInItsStrike() {
        assertEquals(seen(), read(InkBox(WHITE).icon(RED).text(GREY, from = TEXT_AFTER_ICON, letters = 3)))
        assertEquals(seen(TextMark.STRUCK), read(InkBox(WHITE).icon(GREY).text(GREY, from = TEXT_AFTER_ICON).strike(GREY, from = TEXT_AFTER_ICON)))
    }

    @Test
    fun aRectangleDrawnAroundTheTextOrAPartlyHighlightedBoxGivesNoAnswer() {
        assertEquals(Reading.Unclear(TextInk.Why.BOXED), read(InkBox(WHITE).text(GREY, letters = 4).outline(RED)))
        assertEquals(Reading.Unclear(TextInk.Why.BACKGROUND), read(InkBox(WHITE).fill(HIGHLIGHT, 0, 120).text(GREY)))
    }

    private fun seen(vararg marks: TextMark) = Reading.Seen(marks.toSet())

    private fun read(box: InkBox): Reading = TextInk.read(box.pixels, box.width)

    private companion object {
        const val TEXT_AFTER_ICON = 48
        const val DARK_RED = 0xFFFF6B6B.toInt()
        const val ORANGE = 0xFFFB8C00.toInt()
        const val AMBER = 0xFFFFB300.toInt()
        const val PINK = 0xFFE91E63.toInt()
        const val LIGHT_PINK = 0xFFF48FB1.toInt()
        const val HIGHLIGHT = 0xFFBBDEFB.toInt()
        const val PEACH = 0xFFFFE0B2.toInt()
    }
}
