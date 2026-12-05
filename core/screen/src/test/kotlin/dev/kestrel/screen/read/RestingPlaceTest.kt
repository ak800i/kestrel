package dev.kestrel.screen.read

import dev.kestrel.screen.model.IntRect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where Android rests an app's window (fix 95 of plan 8F, review): the whole screen for an app that draws edge to edge,
 * as on kestrel-api37, or inside the system bars and the display cutout on any of the edges, for an app that does not,
 * as on the A71's Android 13 with its 3-button navigation bar, or an app that targets an API level below 35.
 */
class RestingPlaceTest {
    // A portrait phone of 1080 x 2400 with a status bar of 80 px, a 3-button navigation bar of 126 px and a cutout at the top.
    private val portrait = RestingPlace(
        IntRect(0, 0, 1080, 2400),
        listOf(EdgeInsets(0, 80, 0, 126), EdgeInsets(0, 80, 0, 0), EdgeInsets(0, 80, 0, 126)),
    )

    // The same phone in landscape: the cutout on the left, the status bar at the top and the navigation bar on the right.
    private val landscape = RestingPlace(
        IntRect(0, 0, 2400, 1080),
        listOf(EdgeInsets(0, 80, 126, 0), EdgeInsets(80, 0, 0, 0), EdgeInsets(80, 80, 126, 0)),
    )

    @Test
    fun aWindowRestsOnTheWholeScreen() {
        assertTrue(portrait.holds(IntRect(0, 0, 1080, 2400)))
        assertTrue(landscape.holds(IntRect(0, 0, 2400, 1080)))
    }

    @Test
    fun aWindowThatStaysClearOfTheNavigationBarRests() {
        assertTrue(portrait.holds(IntRect(0, 0, 1080, 2274)))
    }

    @Test
    fun aWindowThatStaysClearOfTheStatusAndNavigationBarsRests() {
        assertTrue(portrait.holds(IntRect(0, 80, 1080, 2274)))
    }

    @Test
    fun aWindowInLandscapeThatStaysClearOfASideCutoutAndTheNavigationBarRests() {
        assertTrue(landscape.holds(IntRect(80, 0, 2274, 1080)))
        assertTrue(landscape.holds(IntRect(80, 80, 2274, 1080)))
    }

    @Test
    fun aWindowAtAMidwayPointOfItsSlideDoesNotRest() {
        // Where kestrel-api37 listed opening and closing chats (fix 95), and the same slides of a window inside the bars.
        assertFalse(portrait.holds(IntRect(73, 0, 1153, 2400)))
        assertFalse(portrait.holds(IntRect(-32, 0, 1047, 2400)))
        assertFalse(portrait.holds(IntRect(26, 0, 1080, 2400)))
        assertFalse(portrait.holds(IntRect(0, 53, 1080, 2453)))
        assertFalse(portrait.holds(IntRect(73, 80, 1153, 2274)))
        assertFalse(portrait.holds(IntRect(0, 133, 1080, 2327)))
        assertFalse(landscape.holds(IntRect(153, 0, 2347, 1080)))
    }

    @Test
    fun aDialogDoesNotRestWhereAnAppsWindowDoes() {
        assertFalse(portrait.holds(IntRect(100, 900, 980, 1500)))
    }
}
