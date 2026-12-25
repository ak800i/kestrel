package dev.kestrel.screen.act

/**
 * When Kestrel's newest gestures ran, on [clock]'s scale (design spec, section 14.1): each from its dispatch until
 * [GestureRunner.SETTLE_MILLIS] after Android reported its end, or after its planned end when that is later. The touch
 * watcher asks [ranAt] with the time of a touch's own event, so that a touch of Kestrel's gesture that a busy phone
 * delivers late is still Kestrel's. Any thread may call it.
 */
internal class GestureTimes(private val clock: () -> Long) {
    private val windows = ArrayDeque<LongArray>()

    /** A gesture is dispatched now; it runs until [ended]. */
    @Synchronized
    fun started() {
        windows.addLast(longArrayOf(clock(), Long.MAX_VALUE))
        while (windows.size > KEPT) windows.removeFirst()
    }

    /** The gesture that [started] last has ended, and was planned to end at [plannedEnd]. */
    @Synchronized
    fun ended(plannedEnd: Long) {
        windows.lastOrNull()?.let { it[1] = maxOf(clock(), plannedEnd) + GestureRunner.SETTLE_MILLIS }
    }

    /** Whether one of Kestrel's gestures ran at [time]. */
    @Synchronized
    fun ranAt(time: Long): Boolean = windows.any { time >= it[0] && time < it[1] }

    private companion object {
        // Kestrel runs its gestures one at a time, so a late touch belongs to one of the newest few.
        const val KEPT = 8
    }
}
