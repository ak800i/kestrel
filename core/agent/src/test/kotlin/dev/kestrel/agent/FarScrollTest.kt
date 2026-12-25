package dev.kestrel.agent

import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A far scroll of a list that ignores touches (plan 9B, A88b). OpenTracks' introduction turns its pages only by its Next
 * button and by the pager's own scroll action, and ignores every swipe: in androidworld-targeted-stale-20261225-064250 both
 * of its runs began with a far scroll there, whose fling moved nothing and cost one of their ten steps.
 */
class FarScrollTest {
    private fun intro(page: Int, pages: Int): ScreenSnapshot = ScreenBuilder.screen("com.example.tracks") {
        pager("Introduction", 128, 2300, next = page < pages, previous = page > 1)
        text("Introduction page $page", 900)
        icon("Next", 1933)
    }

    private fun harness(first: ScreenSnapshot) = Harness(
        first,
        listOf(
            call("scroll", "Introduction", null, null, "direction" to "right", "far" to true, "reason" to "Reach the end", "category" to "reading"),
            call("fail", null, null, null, "reason" to "Stop."),
        ),
    )

    // The pager moves only by its own scroll, never by a gesture: a fling changes nothing.
    private fun Harness.turnsOnlyByItsAction(next: ScreenSnapshot) =
        screen.on({ action, _ -> action is ScreenAction.Scroll && !action.fling && action.direction == Direction.RIGHT }) { next }

    @Test
    fun aFarScrollOfAListThatIgnoresTheFlingMovesItOnePageByItsOwnScroll() = runTest {
        val harness = harness(intro(1, 2))
        harness.turnsOnlyByItsAction(intro(2, 2))

        val report = harness.run("Open my tracks")

        assertEquals(listOf(true, false), harness.screen.actions.filterIsInstance<ScreenAction.Scroll>().map { it.fling })
        val result = harness.requestText(1)
        assertTrue(result, "Introduction page 2" in result)
        assertTrue(result, "one page by its own scroll" in result)
        assertEquals(2, report.steps)
    }

    // At the pager's last page it offers no scroll that way, so the fling alone is sent and the result says that nothing changed.
    @Test
    fun aFarScrollOfAListThatOffersNoScrollThatWaySendsOnlyTheFling() = runTest {
        val harness = harness(intro(2, 2))
        harness.turnsOnlyByItsAction(intro(1, 2))

        harness.run("Open my tracks")

        assertEquals(listOf(true), harness.screen.actions.filterIsInstance<ScreenAction.Scroll>().map { it.fling })
        val result = harness.requestText(1)
        assertTrue(result, "nothing changed" in result && "one page by its own scroll" !in result)
    }
}
