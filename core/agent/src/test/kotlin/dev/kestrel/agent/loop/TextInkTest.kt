package dev.kestrel.agent.loop

import dev.kestrel.agent.loop.InkBox.Companion.BLUE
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

    // Plan 9B's A71: on kestrel-aw, Android's pointer location drew the last scroll's trail, a line one pixel wide, through a
    // struck title of 811 × 99 pixels whose glyphs took rows 56 to 95 and whose strike rows 74 and 75. Where the trail ended
    // inside the box, the text's line ran from row 0 to row 95, its middle from 24 to 71, and the strike was not found; where
    // it ran through the box, the strike lay on the middle's last row and was found. Ink that runs past the box's top or
    // bottom edge is not the text's alone, so such a line is never read.
    @Test
    fun aLineDrawnAcrossTheTextPastItsBoxGivesNoAnswer() {
        fun struckTitle() = InkBox(WHITE, TITLE_WIDTH, TITLE_HEIGHT).text(GREY, letters = 28, down = TITLE_DOWN).strike(GREY, letters = 28, down = TITLE_DOWN)
        assertEquals(seen(TextMark.STRUCK), read(struckTitle()))
        assertEquals(Reading.Unclear(TextInk.Why.CUT), read(struckTitle().trail(BLUE, TRAIL_X, 0, TITLE_DOWN + 36)))
        assertEquals(Reading.Unclear(TextInk.Why.CUT), read(struckTitle().trail(BLUE, TRAIL_X, 0, TITLE_HEIGHT - 1)))
        assertEquals(Reading.Unclear(TextInk.Why.CUT), read(struckTitle().trail(BLUE, TRAIL_X, TITLE_DOWN + 20, TITLE_HEIGHT - 1)))
    }

    // A struck text that the box's edge cuts below its strike, as a list's edge cuts a row, shows no line, which is not the
    // same as having none. A cut through dense glyphs already leaves the border uneven; these cut through a few stems.
    @Test
    fun aTextCutByTheBoxsEdgeGivesNoAnswer() {
        assertEquals(Reading.Unclear(TextInk.Why.CUT), read(InkBox(WHITE, height = 30).text(GREY, letters = 3).strike(GREY, letters = 3)))
        assertEquals(Reading.Unclear(TextInk.Why.CUT), read(InkBox(WHITE).text(GREY, letters = 3, down = 20).strike(GREY, letters = 3, down = 20)))
    }

    // A neighbour's glyphs that the box's edge cuts, such as a description below a date, are left out, and the text is read.
    @Test
    fun aNeighboursGlyphsCutByTheBoxsEdgeAreLeftOut() {
        assertEquals(seen(TextMark.RED), read(InkBox(WHITE, height = 72).text(RED, letters = 3).text(GREY, letters = 3, down = 50)))
        assertEquals(seen(TextMark.STRUCK), read(InkBox(WHITE, height = 72).text(GREY, letters = 6).strike(GREY, letters = 6).text(GREY, letters = 3, down = 50)))
        assertEquals(seen(), read(InkBox(WHITE, height = 72).trail(BLUE, TRAIL_X, 0, 8).text(GREY, down = 10)))
    }

    // Plan 9B's A75: in androidworld-run-20261223-101144 the first row's title box, 809 × 99 pixels with its glyphs in rows
    // 55 to 95, began on the list's top edge, where the app bar's edge line filled the box's whole top row. Only 551 per
    // mille of the border matched the background, and the title stayed unchecked on every page; a box 6 pixels lower read
    // normally. A uniform line along any edge of the box is not the text's background.
    @Test
    fun aUniformLineAlongAnEdgeOfTheBoxIsNotItsBackground() {
        fun title() = InkBox(WHITE, TITLE_WIDTH, TITLE_HEIGHT).text(GREY, letters = 28, down = TITLE_DOWN + 5)
        assertEquals(seen(), read(title().row(APP_BAR_EDGE, 0)))
        assertEquals(seen(), read(title().row(APP_BAR_EDGE, 0).row(SHADOW, 1)))
        assertEquals(seen(TextMark.STRUCK), read(title().strike(GREY, letters = 28, down = TITLE_DOWN + 5).row(APP_BAR_EDGE, 0)))
        assertEquals(seen(TextMark.RED), read(InkBox(WHITE, TITLE_WIDTH, TITLE_HEIGHT).text(RED, letters = 28, down = TITLE_DOWN + 5).row(APP_BAR_EDGE, TITLE_HEIGHT - 1)))
        assertEquals(seen(), read(InkBox(WHITE).text(GREY).column(APP_BAR_EDGE, 0).column(APP_BAR_EDGE, 239)))
        // A line of the background's own colour stays, so glyphs that start one row below the top are not cut.
        assertEquals(seen(), read(InkBox(WHITE).text(GREY, down = -5)))
        // Only a thin edge is left out: a bar of four lines over the text leaves the box without one background.
        val bar = (0..3).fold(title()) { box, y -> box.row(APP_BAR_EDGE, y) }
        assertEquals(Reading.Unclear(TextInk.Why.BACKGROUND), read(bar))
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
        const val APP_BAR_EDGE = 0xFFC8C8C8.toInt()
        const val SHADOW = 0xFFE6E6E6.toInt()

        // The measured title: its box, the rows above its glyphs, and a column of its text.
        const val TITLE_WIDTH = 811
        const val TITLE_HEIGHT = 99
        const val TITLE_DOWN = 50
        const val TRAIL_X = 101
    }
}
