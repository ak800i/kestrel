package dev.kestrel.screen.model

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A slider's value as a whole percent of its range, and when it counts as a percent asked for (design D19 of sub-project
 * 6): the snapshot shows the first, and set_slider and the completion check use the second.
 */
object SliderPercent {
    /** How many points away from the percent asked for a slider may stop and still count as set, between its ends. */
    const val TOLERANCE = 2

    /**
     * [current] as a whole percent of [min] to [max], from 0 to 100; null for a range without width. Only an end itself
     * shows as 0 or 100: a value short of an end shows 1 or 99, so that no one reads a slider near its end as at it.
     */
    fun of(min: Float, max: Float, current: Float): Int? {
        if (!(max > min)) return null
        return when {
            current >= max -> 100
            current <= min -> 0
            else -> ((current - min) / (max - min) * 100f).roundToInt().coerceIn(1, 99)
        }
    }

    /**
     * Whether a slider that shows [shown] percent counts as set to [asked] percent: within [TOLERANCE] points between the
     * ends, and at an end only at that end, because an end asked for, such as the maximum, is a value of its own.
     */
    fun holds(shown: Int, asked: Int): Boolean = if (asked <= 0 || asked >= 100) shown == asked.coerceIn(0, 100) else abs(shown - asked) <= TOLERANCE
}
