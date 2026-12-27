package dev.kestrel.app.conversation.screen

import org.junit.Assert.assertEquals
import org.junit.Test

/** When the owner's scroll asks for a page of the transcript's window (spec 22.2.4; plan 8B). */
class EdgeWatchTest {
    // Reaching the top asks once; the page that came keeps the item in sight, far from the edge, so nothing more is asked
    // until the owner scrolls up to the edge again.
    @Test
    fun theEdgeBeforeAsksOncePerApproach() {
        val watch = EdgeWatch()

        val seen = listOf(
            ListView(10, 20, 100), ListView(2, 12, 100), ListView(1, 11, 100), ListView(0, 10, 100),
            ListView(101, 111, 200), ListView(3, 13, 200),
        ).map { watch.seen(it, before = 100L, after = null) }

        assertEquals(listOf(null, WindowEdge.START, null, null, null, WindowEdge.START), seen)
        // A list opens at its top before it follows its newest item, which asks nothing; one that shows all its items asks.
        assertEquals(null, EdgeWatch().seen(ListView(0, 10, 100), before = 100L, after = null))
        assertEquals(WindowEdge.START, EdgeWatch().seen(ListView(0, 5, 6), before = 100L, after = null))
    }

    // The end asks once per approach too, and a list without edges asks nothing.
    @Test
    fun theEdgeAfterAsksOncePerApproachAndAWindowWithoutEdgesAsksNothing() {
        val watch = EdgeWatch()

        val seen = listOf(ListView(80, 97, 100), ListView(81, 98, 100), ListView(80, 97, 200), ListView(180, 197, 200))
            .map { watch.seen(it, before = null, after = 200L) }

        assertEquals(listOf(WindowEdge.END, null, null, WindowEdge.END), seen)
        assertEquals(null, EdgeWatch().seen(ListView(0, 5, 6), before = null, after = null))
    }

    // An ended command's steps stand in one row, so a page of them gives the list no new item: the edge asks for the next one.
    @Test
    fun aPageThatGaveNoNewItemAsksForTheNextOne() {
        val watch = EdgeWatch()
        val list = ListView(0, 10, 12)

        assertEquals(null, watch.seen(list, before = 300L, after = null))
        watch.seen(ListView(5, 11, 12), before = 300L, after = null)
        assertEquals(WindowEdge.START, watch.seen(list, before = 300L, after = null))
        assertEquals(null, watch.seen(ListView(1, 11, 12), before = 300L, after = null))
        assertEquals(WindowEdge.START, watch.seen(list, before = 200L, after = null))
        assertEquals(null, watch.seen(ListView(0, 10, 40), before = 100L, after = null))
    }
}
