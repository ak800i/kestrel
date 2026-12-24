package dev.kestrel.screen.act

import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.graphics.Path
import android.view.ViewConfiguration

/** Builds Kestrel's gestures. Coordinates are screen pixels (design spec, section 9.3). */
internal object Gestures {
    private const val TAP_MILLIS = 50L
    private const val SWIPE_MILLIS = 500L

    // Fast enough that the list flings on after the finger lifts: a swipe of 0.4 of a list in 50 ms moves at 10,000 px/s and more.
    private const val FLING_MILLIS = 50L
    private const val DRAG_MOVE_MILLIS = 600L
    private const val PINCH_MILLIS = 600L
    private const val SLIDE_MILLIS = 1_000L
    private const val SLIDE_REST_MILLIS = 400L

    /** How much longer than Android's touch-and-hold delay a long press lasts. */
    private const val LONG_PRESS_MARGIN_MILLIS = 400L

    fun tap(x: Int, y: Int): GestureDescription = gesture(StrokeDescription(point(x, y), 0, TAP_MILLIS))

    fun longPress(x: Int, y: Int): GestureDescription = gesture(StrokeDescription(point(x, y), 0, longPressMillis()))

    fun swipe(from: ScreenPoint, to: ScreenPoint, durationMillis: Long = SWIPE_MILLIS): GestureDescription =
        gesture(StrokeDescription(line(from, to), 0, durationMillis))

    /** A swipe that lifts at full speed, so that the list flings on by itself, many pages for one gesture. */
    fun fling(from: ScreenPoint, to: ScreenPoint): GestureDescription = swipe(from, to, FLING_MILLIS)

    // Finish at 17 px/s instead of releasing at swipe speed. A stationary continuation can end immediately.
    fun readPage(from: ScreenPoint, to: ScreenPoint): Array<GestureDescription> {
        val slow = ScreenPoint(to.x, to.y + 4)
        val move = StrokeDescription(line(from, slow), 0, SWIPE_MILLIS, true)
        val end = move.continueStroke(line(slow, to), 0, 240, false)
        return arrayOf(gesture(move), gesture(end))
    }

    /**
     * A drag is a long press that continues into a move, so it is dispatched in two parts. Android ends a
     * continuing stroke at its last change of position, so the press drifts slowly by [driftPixels], less than a
     * touch slop, to last its whole time.
     */
    fun drag(from: ScreenPoint, to: ScreenPoint, driftPixels: Int): Array<GestureDescription> {
        val pressed = ScreenPoint(from.x + driftPixels, from.y)
        val hold = StrokeDescription(line(from, pressed), 0, longPressMillis(), true)
        val move = hold.continueStroke(line(pressed, to), 0, DRAG_MOVE_MILLIS, false)
        return arrayOf(gesture(hold), gesture(move))
    }

    /**
     * A slide: a move from [from] to [to], then a rest that drifts by [driftPixels], less than a touch slop, before the
     * finger lifts, so that a list follows the finger and does not fling. Android ends a continuing stroke at its last
     * change of position, so the rest drifts to last its whole time.
     */
    fun slide(from: ScreenPoint, to: ScreenPoint, driftPixels: Int): Array<GestureDescription> {
        val rested = ScreenPoint(to.x + driftPixels, to.y)
        val move = StrokeDescription(line(from, to), 0, SLIDE_MILLIS, true)
        val rest = move.continueStroke(line(to, rested), 0, SLIDE_REST_MILLIS, false)
        return arrayOf(gesture(move), gesture(rest))
    }

    /** Two fingers that move apart ([endSpan] larger than [startSpan]) or together, side by side around [center]. */
    fun pinch(center: ScreenPoint, startSpan: Int, endSpan: Int): GestureDescription {
        fun finger(side: Int) = StrokeDescription(
            line(ScreenPoint(center.x + side * startSpan / 2, center.y), ScreenPoint(center.x + side * endSpan / 2, center.y)),
            0,
            PINCH_MILLIS,
        )
        return GestureDescription.Builder().addStroke(finger(-1)).addStroke(finger(1)).build()
    }

    /** The owner can make Android's touch-and-hold delay as long as 1.5 s in the accessibility settings. */
    private fun longPressMillis(): Long = ViewConfiguration.getLongPressTimeout() + LONG_PRESS_MARGIN_MILLIS

    private fun point(x: Int, y: Int) = Path().apply { moveTo(x.toFloat(), y.toFloat()) }

    private fun line(from: ScreenPoint, to: ScreenPoint) = Path().apply {
        moveTo(from.x.toFloat(), from.y.toFloat())
        lineTo(to.x.toFloat(), to.y.toFloat())
    }

    private fun gesture(stroke: StrokeDescription): GestureDescription = GestureDescription.Builder().addStroke(stroke).build()
}
