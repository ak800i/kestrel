package dev.kestrel.screen.act

import org.junit.Assert.assertEquals
import org.junit.Test

/** A slider's percent and the value of a percent (design D19 of sub-project 6). */
class SliderMathTest {
    // A View SeekBar of [width] pixels whose track leaves [inset] pixels at each end, from 0 to [max], at [value]. On
    // Android 14 and later ([holds]) a finger that lands within the thumb's reach keeps the thumb where it is and moves it
    // by as far as it goes; otherwise, and on older Android, the thumb jumps to where the finger lifts.
    private class SeekBar(val width: Int, val inset: Int, val max: Int, var value: Int, val holds: Boolean) {
        fun stroke(stroke: SliderMath.Stroke) {
            val track = (width - 2 * inset).toFloat()
            var offset = if (holds) value.toFloat() / max - (stroke.fromX - inset) / track else 0f
            if (kotlin.math.abs(offset * track) > inset) offset = 0f
            value = Math.round(((stroke.toX - inset) / track + offset).coerceIn(0f, 1f) * max)
        }
    }

    private fun set(bar: SeekBar, target: Int): Int {
        val strokes = SliderMath.Strokes(0, bar.width, 0f, bar.max.toFloat(), target.toFloat())
        val before = bar.value
        val press = strokes.first()
        bar.stroke(press)
        if (bar.value == target) return target
        strokes.drag(press, before.toFloat(), bar.value.toFloat())?.let(bar::stroke)
        return bar.value
    }

    // Release 1.2.3: on kestrel-api37 (Android 17) the fixture's SeekBar, 996 pixels wide with 42 at each end, went from 50
    // to 28 for 30 %, and a second press beside the thumb did not move it; a drag from where the first press lifted does,
    // on old and new Android alike, for a range of 100 and for one of 8 levels such as One UI's Font size.
    @Test
    fun theStrokesSetTheSliderExactlyWhetherItsThumbHoldsUnderTheFingerOrJumps() {
        for (holds in listOf(true, false)) {
            for ((width, inset) in listOf(996 to 42, 1036 to 26, 940 to 56)) {
                for ((max, steps) in listOf(100 to listOf(50 to 30, 30 to 0, 0 to 100, 50 to 52), 7 to listOf(2 to 7, 7 to 0, 0 to 3, 3 to 5))) {
                    for ((from, to) in steps) {
                        assertEquals("holds=$holds $width/$inset $max: $from to $to", to, set(SeekBar(width, inset, max, from, holds), to))
                    }
                }
            }
        }
    }

    @Test
    fun aValueIsRoundedOnlyForWholeNumbers() {
        assertEquals(30f, SliderMath.value(0f, 100f, 30, integer = true), 0f)
        assertEquals(19661f, SliderMath.value(0f, 65535f, 30, integer = true), 0f)
        assertEquals(0.3f, SliderMath.value(0f, 1f, 30, integer = false), 0.0001f)
        assertEquals(1f, SliderMath.value(0f, 1f, 140, integer = false), 0f)
    }

    // Plan 9B, A85: a press near the end of the brightness slider (0 to 65,535) read back as 100 %, so set_slider took it as
    // set, and the brightness stayed below its maximum. A press short of an end is not yet set, and set-progress goes on.
    @Test
    fun aSliderAskedForAnEndIsSetOnlyAtThatEnd() {
        val done = ActionResult.Done(ActionMethod.ACTION)
        assertEquals(ActionResult.Failed("The slider stopped at 99 %."), SliderMath.readBack(gone = false, after = SliderMath.Range(0f, 65535f, 65300f, integer = true), percent = 100, moved = true))
        assertEquals(ActionResult.Failed("The slider stopped at 1 %."), SliderMath.readBack(gone = false, after = SliderMath.Range(0f, 65535f, 300f, integer = true), percent = 0, moved = true))
        assertEquals(done, SliderMath.readBack(gone = false, after = SliderMath.Range(0f, 65535f, 65535f, integer = true), percent = 100, moved = true))
        assertEquals(done, SliderMath.readBack(gone = false, after = SliderMath.Range(0f, 65535f, 0f, integer = true), percent = 0, moved = true))
    }

    @Test
    fun aSliderIsSetWithin2PointsOrAtTheWholeNumberNearestThePercentAndOneThatLeftIsNoLongerOnTheScreen() {
        val done = ActionResult.Done(ActionMethod.ACTION)
        // Settings' Font size has 7 positions, 0 to 6: 2 (33 %) is the nearest to 30 % and to 35 %, but not to 50 %.
        val fontSize = SliderMath.Range(0f, 6f, 2f, integer = true)
        assertEquals(done, SliderMath.readBack(gone = false, after = fontSize, percent = 30, moved = true))
        assertEquals(done, SliderMath.readBack(gone = false, after = fontSize, percent = 35, moved = true))
        assertEquals(ActionResult.Failed("The slider stopped at 33 %."), SliderMath.readBack(gone = false, after = fontSize, percent = 50, moved = true))
        // A range of fractions keeps the 2 points.
        assertEquals(ActionResult.Failed("The slider stopped at 33 %."), SliderMath.readBack(gone = false, after = SliderMath.Range(0f, 1f, 0.33f, integer = false), percent = 30, moved = true))
        assertEquals(done, SliderMath.readBack(gone = false, after = SliderMath.Range(0f, 1f, 0.32f, integer = false), percent = 30, moved = true))
        // Set-progress answers false when the slider already holds the value.
        val atHalf = SliderMath.Range(0f, 100f, 50f, integer = true)
        assertEquals(done, SliderMath.readBack(gone = false, after = atHalf, percent = 50, moved = false))
        assertEquals(ActionResult.Failed("The slider didn't move."), SliderMath.readBack(gone = false, after = atHalf, percent = 30, moved = false))
        assertEquals(ActionResult.Failed("It's no longer on the screen."), SliderMath.readBack(gone = true, after = null, percent = 30, moved = true))
        assertEquals(ActionResult.Failed("It isn't a slider."), SliderMath.readBack(gone = false, after = null, percent = 30, moved = true))
        assertEquals(ActionResult.Failed("It isn't a slider."), SliderMath.readBack(gone = false, after = SliderMath.Range(5f, 5f, 5f, integer = true), percent = 30, moved = true))
    }
}
