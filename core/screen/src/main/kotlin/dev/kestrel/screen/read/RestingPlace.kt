package dev.kestrel.screen.read

import dev.kestrel.screen.model.IntRect

/** How far a band of the screen, such as the system bars or the display cutout, reaches in from each edge, in pixels. */
data class EdgeInsets(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object {
        val NONE = EdgeInsets(0, 0, 0, 0)
    }
}

/**
 * Where Android lays out an app's window that has come to rest on the screen as it is now (design spec, section 9.2): the
 * [display]'s bounds, with each edge either at the display's edge, as for an app that draws edge to edge, or inside one
 * of the [insets] on that edge, as for an app that does not, whose window stays clear of the status bar, the navigation
 * bar or the display cutout. Each edge is judged on its own, because a window may stay clear of some bands and not of
 * others, such as the status bar but not a gesture bar, or a cutout on the side in landscape.
 *
 * A slide moves two opposite edges by the same distance, and a scale moves them toward each other, so a window at a
 * midway point of either fits this only by coincidence, when the distance carries both opposite edges onto other
 * insets of theirs at once. A window that the events named and that does not fit it waits for a transition's step
 * (section 9.2).
 */
class RestingPlace(private val display: IntRect, insets: List<EdgeInsets>) {
    private val lefts = edges(insets) { it.left }.map { display.left + it }.toSet()
    private val tops = edges(insets) { it.top }.map { display.top + it }.toSet()
    private val rights = edges(insets) { it.right }.map { display.right - it }.toSet()
    private val bottoms = edges(insets) { it.bottom }.map { display.bottom - it }.toSet()

    /** Whether a window with [bounds] lies where Android rests an app's window. */
    fun holds(bounds: IntRect): Boolean = bounds.left in lefts && bounds.top in tops && bounds.right in rights && bounds.bottom in bottoms

    override fun toString(): String = "RestingPlace(display=$display, lefts=$lefts, tops=$tops, rights=$rights, bottoms=$bottoms)"

    private fun edges(insets: List<EdgeInsets>, edge: (EdgeInsets) -> Int): List<Int> = listOf(0) + insets.map(edge)
}
