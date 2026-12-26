package dev.kestrel.screen.act

import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollActionsTest {
    private val forward = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
    private val backward = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
    private val up = android.R.id.accessibilityActionScrollUp
    private val down = android.R.id.accessibilityActionScrollDown
    private val right = android.R.id.accessibilityActionScrollRight
    private val pageUp = android.R.id.accessibilityActionPageUp
    private val pageDown = android.R.id.accessibilityActionPageDown
    private val pageRight = android.R.id.accessibilityActionPageRight

    @Test
    fun theDirectionalActionsTellTheAxis() {
        assertEquals(ScrollAxis.VERTICAL, ScrollActions.axis(setOf(forward, down), "android.widget.ScrollView", null, null))
        assertEquals(ScrollAxis.HORIZONTAL, ScrollActions.axis(setOf(forward, right), "android.widget.HorizontalScrollView", null, null))
        assertEquals(ScrollAxis.BOTH, ScrollActions.axis(setOf(down, right), "android.webkit.WebView", null, null))
    }

    @Test
    fun withoutDirectionalActionsTheClassOrTheShapeOfTheListTellsTheAxis() {
        assertEquals(ScrollAxis.HORIZONTAL, ScrollActions.axis(setOf(forward), "androidx.viewpager.widget.ViewPager", null, null))
        assertEquals(ScrollAxis.HORIZONTAL, ScrollActions.axis(setOf(forward), "android.support.v4.view.ViewPager", null, null))
        assertEquals(ScrollAxis.HORIZONTAL, ScrollActions.axis(setOf(forward), "androidx.recyclerview.widget.RecyclerView", 1, 12))
        assertEquals(ScrollAxis.VERTICAL, ScrollActions.axis(setOf(forward), "androidx.recyclerview.widget.RecyclerView", 12, 1))
        assertEquals(ScrollAxis.UNKNOWN, ScrollActions.axis(setOf(forward), "androidx.recyclerview.widget.RecyclerView", 12, 3))
        assertEquals(ScrollAxis.UNKNOWN, ScrollActions.axis(setOf(forward, backward), "android.view.View", null, null))
    }

    @Test
    fun flutterAndComposeListsTellTheirAxisInTheirOwnWays() {
        assertEquals(ScrollAxis.VERTICAL, ScrollActions.axis(setOf(forward), "android.widget.ScrollView", null, null))
        assertEquals(ScrollAxis.HORIZONTAL, ScrollActions.axis(setOf(forward), "android.view.View", 0, 8))
        assertEquals(ScrollAxis.VERTICAL, ScrollActions.axis(setOf(forward), "android.view.View", 8, 0))
        assertEquals(ScrollAxis.HORIZONTAL, ScrollActions.axis(setOf(forward), "android.view.View", 1, -1))
        assertEquals(ScrollAxis.VERTICAL, ScrollActions.axis(setOf(forward), "android.view.View", -1, 1))
    }

    @Test
    fun forwardAndBackwardAreUsedOnlyAlongAKnownAxis() {
        assertEquals(listOf(down, pageDown, forward), ScrollActions.forDirection(ScrollDirection.DOWN, ScrollAxis.VERTICAL))
        assertEquals(listOf(down, pageDown), ScrollActions.forDirection(ScrollDirection.DOWN, ScrollAxis.HORIZONTAL))
        assertEquals(listOf(right, pageRight, forward), ScrollActions.forDirection(ScrollDirection.RIGHT, ScrollAxis.HORIZONTAL))
        assertEquals(listOf(right, pageRight), ScrollActions.forDirection(ScrollDirection.RIGHT, ScrollAxis.UNKNOWN))
        assertEquals(listOf(up, pageUp, backward), ScrollActions.forDirection(ScrollDirection.UP, ScrollAxis.VERTICAL))
        assertEquals(listOf(up, pageUp), ScrollActions.forDirection(ScrollDirection.UP, ScrollAxis.UNKNOWN))
        assertEquals(listOf(down, pageDown), ScrollActions.forDirection(ScrollDirection.DOWN, ScrollAxis.BOTH))
    }

    @Test
    fun aSidewaysSwipeCrossesOnlyAListThatMovesSideways() {
        assertTrue(ScrollActions.movesAlong(ScrollAxis.HORIZONTAL, ScrollDirection.RIGHT))
        assertFalse(ScrollActions.movesAlong(ScrollAxis.VERTICAL, ScrollDirection.RIGHT))
        assertFalse(ScrollActions.movesAlong(ScrollAxis.UNKNOWN, ScrollDirection.LEFT))
        assertTrue(ScrollActions.movesAlong(ScrollAxis.UNKNOWN, ScrollDirection.DOWN))
        assertFalse(ScrollActions.movesAlong(ScrollAxis.HORIZONTAL, ScrollDirection.DOWN))
        assertTrue(ScrollActions.movesAlong(ScrollAxis.BOTH, ScrollDirection.LEFT))
    }

    @Test
    fun anElementShowsOnlyAKnownSingleAxis() {
        assertEquals(dev.kestrel.screen.model.ScrollAxis.VERTICAL, ScrollActions.elementAxis(ScrollAxis.VERTICAL))
        assertEquals(dev.kestrel.screen.model.ScrollAxis.HORIZONTAL, ScrollActions.elementAxis(ScrollAxis.HORIZONTAL))
        assertEquals(null, ScrollActions.elementAxis(ScrollAxis.BOTH))
        assertEquals(null, ScrollActions.elementAxis(ScrollAxis.UNKNOWN))
    }

    @Test
    fun aFirefoxPageScrollsWithItsRootAndARegionOfItWithASwipe() {
        assertEquals(forward, FirefoxPages.rootAction(ScrollDirection.DOWN, inRegion = false))
        assertEquals(backward, FirefoxPages.rootAction(ScrollDirection.UP, inRegion = false))
        assertEquals(null, FirefoxPages.rootAction(ScrollDirection.DOWN, inRegion = true))
        assertEquals(null, FirefoxPages.rootAction(ScrollDirection.RIGHT, inRegion = false))
    }

    // A78: a fling resolves its target as a scroll does. Left on a list that moves up and down, whose rows a sideways swipe can
    // archive, nothing scrolls, so no gesture is sent; a sideways pager around the list takes the fling instead, and up on the
    // list itself scrolls the list.
    @Test
    fun aSidewaysFlingOnAVerticalListResolvesToNothingButItsPager() {
        val list = ScrollActions.Candidate(enabled = true, scrollable = true, offered = setOf(forward, backward), axis = ScrollAxis.VERTICAL)
        val pager = ScrollActions.Candidate(enabled = true, scrollable = true, offered = setOf(forward, backward), axis = ScrollAxis.HORIZONTAL)
        val plain = ScrollActions.Candidate(enabled = true, scrollable = false, offered = emptySet(), axis = ScrollAxis.UNKNOWN)

        assertEquals(null, ScrollActions.resolve(listOf(list, plain), ScrollDirection.LEFT))
        assertEquals(ScrollActions.Resolved(2, backward), ScrollActions.resolve(listOf(list, plain, pager), ScrollDirection.LEFT))
        assertEquals(ScrollActions.Resolved(0, backward), ScrollActions.resolve(listOf(list, plain, pager), ScrollDirection.UP))
    }
}
