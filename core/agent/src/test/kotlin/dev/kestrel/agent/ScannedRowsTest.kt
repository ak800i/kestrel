package dev.kestrel.agent

import dev.kestrel.agent.loop.Follow
import dev.kestrel.agent.loop.InkBox
import dev.kestrel.agent.loop.ListPage
import dev.kestrel.agent.loop.ListRows
import dev.kestrel.agent.loop.RowEffect
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.MeasuredScroll
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollEvidence
import dev.kestrel.screen.model.ScrollMeasure
import dev.kestrel.screen.model.ScrollMotion
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 11.4: identity comes from a list's positions or from a measured scroll. */
class ScannedRowsTest {
    /** One row of a list: the position that the list gives it, its texts and its checkbox's state. */
    private data class Item(val position: Int?, val texts: List<String>, val checked: Boolean? = null) {
        constructor(position: Int?, vararg texts: String) : this(position, texts.toList())
    }

    @Test
    fun aBlockThatRepeatsAcrossTheBoundaryIsMoreRowsUnlessThePositionsAreTheSame() = runTest {
        val apart = read(listOf(Item(0, "X"), Item(1, "A"), Item(2, "B")), listOf(Item(3, "A"), Item(4, "B"), Item(5, "Y")))
        assertTrue(apart, "6 rows in reading order" in apart)
        val same = read(listOf(Item(0, "X"), Item(1, "A"), Item(2, "B")), listOf(Item(1, "A"), Item(2, "B"), Item(3, "Y")))
        assertTrue(same, "4 rows in reading order" in same)
    }

    @Test
    fun equalNeighboursAreSeparateRows() = runTest {
        val result = read(listOf(Item(0, "First"), Item(1, "First"), Item(2, "Middle")), listOf(Item(2, "Middle"), Item(3, "Tail")))
        assertTrue(result, "4 rows in reading order" in result)
        assertEquals(result, 2, Regex("""Row \d: "First"""").findAll(result).count())
    }

    @Test
    fun oneSharedRowOrNoneJoinsWhileAGapDoesNot() = runTest {
        val one = read(listOf(Item(0, "A"), Item(1, "B"), Item(2, "C")), listOf(Item(2, "C"), Item(3, "D"), Item(4, "E")))
        assertTrue(one, "5 rows in reading order" in one)
        val none = read(listOf(Item(0, "A"), Item(1, "B"), Item(2, "C")), listOf(Item(3, "D"), Item(4, "E"), Item(5, "F")))
        assertTrue(none, "6 rows in reading order" in none)
        val gap = read(listOf(Item(0, "A"), Item(1, "B"), Item(2, "C")), listOf(Item(5, "D"), Item(6, "E"), Item(7, "F")))
        assertTrue(gap, "No merged list of rows: a page did not continue the rows before it without a gap." in gap)
    }

    @Test
    fun aRowThatAPageShowsOnlyInPartIsOneRowWithAllOfItsTexts() = runTest {
        val result = read(
            listOf(Item(0, "A", "Monday"), Item(1, "B", "Tuesday"), Item(2, "C")),
            listOf(Item(2, "C", "Friday"), Item(3, "D", "Sunday")),
        )
        assertTrue(result, "4 rows in reading order" in result)
        assertTrue(result, "Row 3: \"C\" [formatting not checked] · \"Friday\" [formatting not checked]" in result)
    }

    @Test
    fun aRowWhoseStateDiffersOnTwoPagesLeavesNoMergedList() = runTest {
        val result = read(
            listOf(Item(0, listOf("A"), false), Item(1, listOf("B"), false)),
            listOf(Item(1, listOf("B"), true), Item(2, listOf("C"), false)),
        )
        assertTrue(result, "No merged list of rows: a row showed other texts or another state on another page." in result)
    }

    @Test
    fun pagesWithoutPositionsDoNotJoinHoweverTheirTextsOverlap() = runTest {
        val result = read(listOf(Item(null, "A"), Item(null, "A"), Item(null, "A")), listOf(Item(null, "A"), Item(null, "A"), Item(null, "B")))
        assertTrue(result, "No merged list of rows: the list does not give each row a position of its own." in result)
        val single = read(listOf(Item(null, "A"), Item(null, "A")))
        assertTrue(single, "2 rows in reading order" in single)
    }

    @Test
    fun measuredMovementKeepsIdenticalBlocksSeparateEvenWhenTheWholeScreenRepeats() = runTest {
        val page = listOf("A", "B", "A", "B").map { Item(null, it) }
        val result = read(page, page, page.drop(2) + Item(null, "C"), motions = listOf(ScrollMotion(600, 650), ScrollMotion(600, 650)))
        assertTrue(result, "7 rows in reading order" in result)
    }

    @Test
    fun lastMovementCanBeShorterThanTheDrag() = runTest {
        val result = measured(ScrollMotion(300, 750))
        assertTrue(result, "5 rows in reading order" in result)
    }

    @Test
    fun noOverlapIsNotEvidenceEvenWhenTheTextsRepeat() = runTest {
        assertEquals("No merged list of rows: the pages have no overlap.", merged(measured(ScrollMotion(1200, 1200))))
    }

    @Test
    fun aFlingPastTheEndOfTheDragIsNotOneMeasuredPage() = runTest {
        assertEquals("No merged list of rows: the rows moved farther than the drag.", merged(measured(ScrollMotion(300, 250))))
    }

    // Review of A74: a successful merge also says "by measured row bounds", so the reason is checked whole.
    @Test
    fun anEventThatDisagreesWithEvenOneRowIsNotProof() = runTest {
        val result = measured(ScrollMotion(300, 750), changed = true)
        assertEquals(result, "No merged list of rows: the row bounds disagree with the measured scroll.", merged(result))
        assertFalse(result, "rows in reading order" in result)
    }

    @Test
    fun clippedRowsAndAMovingToolbarUseTheSameDisplacement() = runTest {
        val a = listOf(Item(null, "A"), Item(null, "B"), Item(null, "C"), Item(null, "D"))
        val b = listOf(Item(null, "B"), Item(null, "C"), Item(null, "D", "Friday"), Item(null, "E"))
        val result = read(a, b, motions = listOf(ScrollMotion(350, 500)), clipped = true)
        assertTrue(result, "5 rows in reading order" in result && "Row 4: \"D\" [formatting not checked] · \"Friday\"" in result)
    }

    // Review of A74: the rows that two pages share need not be the newest rows read. When the list's bottom moves up by more
    // than it scrolled, the earlier page's last rows lie below the shared strip, and each row keeps its own occurrence.
    @Test
    fun aViewportThatShrinksMapsEachRowToItsOwnOccurrence() = runTest {
        val rows = List(8) { Item(null, "A") }
        val result = readScreens(scrolled(rows, 0), scrolled(rows, 300, bottom = 800), scrolled(rows, 600, bottom = 800), motions = listOf(ScrollMotion(300, 900), ScrollMotion(300, 900)))
        assertTrue(result, "4 rows in reading order" in result)
    }

    @Test
    fun aViewportThatExpandsAgainDoesNotCountItsRowsTwice() = runTest {
        val rows = List(8) { Item(null, "A") }
        val result = readScreens(scrolled(rows, 0), scrolled(rows, 300, bottom = 800), scrolled(rows, 600), motions = listOf(ScrollMotion(300, 900), ScrollMotion(300, 900)))
        assertTrue(result, "6 rows in reading order" in result)
    }

    // A list reports as visible only the rows inside its padding, while Kestrel also sees the rows in the padding. On every
    // page the reported range lies within the mapped rows, at one offset between the list's positions and the merged list's.
    @Test
    fun theLastVisibleItemMustLieWithinTheMappedRows() = runTest {
        val result = readScreens(scrolled(EIGHT, 0), scrolled(EIGHT, 300), scrolled(EIGHT, 600), motions = listOf(ScrollMotion(300, 900, 8, 1, 4), ScrollMotion(300, 900, 8, 2, 6)))
        assertEquals(result, "No merged list of rows: $RANGE.", merged(result))
    }

    @Test
    fun theFirstVisibleItemMustLieWithinTheMappedRows() = runTest {
        val result = readScreens(scrolled(EIGHT, 0), scrolled(EIGHT, 300), scrolled(EIGHT, 600), motions = listOf(ScrollMotion(300, 900, 8, 1, 4), ScrollMotion(300, 900, 8, 1, 5)))
        assertEquals(result, "No merged list of rows: $RANGE.", merged(result))
    }

    // Plan 9B's A75: on kestrel-aw, Tasks.org's list kept a row in its bottom padding on one page and none on the next, so
    // its reported last item stayed while the rows moved by one.
    @Test
    fun aRowInTheListsPaddingIsOutsideItsReportedRange() = runTest {
        val result = readScreens(scrolled(EIGHT, 0), scrolled(EIGHT, 300), scrolled(EIGHT, 600), motions = listOf(ScrollMotion(300, 900, 8, 1, 4), ScrollMotion(300, 900, 8, 2, 4)))
        assertEquals(result, "6 rows in reading order", merged(result).substringBefore(","))
    }

    // Each page's range allows one offset here, 0 on the second page and 1 on the third, but no offset holds on both.
    @Test
    fun theReportedRangesMustHoldAtOneOffsetOnEveryPage() = runTest {
        val result = readScreens(scrolled(EIGHT, 0), scrolled(EIGHT, 300), scrolled(EIGHT, 600), motions = listOf(ScrollMotion(300, 900, 8, 1, 4), ScrollMotion(300, 900, 8, 3, 6)))
        assertEquals(result, "No merged list of rows: $RANGE.", merged(result))
    }

    // The second page's first row is the merged list's second, so a list that reports item 0 visible there would place the
    // merged list's first row before its own first item.
    @Test
    fun noRowLiesBeforeTheListsFirstItem() = runTest {
        val result = readScreens(scrolled(EIGHT, 0), scrolled(EIGHT, 300), motions = listOf(ScrollMotion(300, 900, 8, 0, 3)))
        assertEquals(result, "No merged list of rows: $RANGE.", merged(result))
    }

    // The ranges place the merged list's first row at item 3 of 8, so its six rows would end past the list's last item.
    @Test
    fun theMergedRowsMustFitAfterTheirFirstItem() = runTest {
        val result = readScreens(scrolled(EIGHT, 0), scrolled(EIGHT, 300), scrolled(EIGHT, 600), motions = listOf(ScrollMotion(300, 900, 8, 4, 7), ScrollMotion(300, 900, 8, 5, 7)))
        assertEquals(result, "No merged list of rows: the pages hold more rows than the list reports.", merged(result))
    }

    @Test
    fun theItemCountMustStayTheSame() = runTest {
        val result = readScreens(scrolled(EIGHT, 0), scrolled(EIGHT, 300), scrolled(EIGHT, 600), motions = listOf(ScrollMotion(300, 900, 8, 1, 4), ScrollMotion(300, 900, 9, 2, 5)))
        assertEquals(result, "No merged list of rows: the list's item count changed.", merged(result))
    }

    @Test
    fun aMergedListHoldsNoMoreRowsThanTheListReports() = runTest {
        val rows = listOf("A", "B", "C", "D", "E").map { Item(null, it) }
        val result = readScreens(scrolled(rows, 0), scrolled(rows, 300), motions = listOf(ScrollMotion(300, 900, 4)))
        assertEquals(result, "No merged list of rows: the pages hold more rows than the list reports.", merged(result))
    }

    @Test
    fun anotherListIsNoNextPage() = runTest {
        val next = scrolled(EIGHT, 300).let { screen -> screen.copy(elements = screen.elements.map { if (it.scrollable) it.copy(bounds = it.bounds.copy(left = 60)) else it }) }
        val result = readScreens(scrolled(EIGHT, 0), next, motions = listOf(ScrollMotion(300, 900)))
        assertEquals(result, "No merged list of rows: the list changed.", merged(result))
    }

    // Plan 9B's A75: a list that moved up without scrolling its content, as when an app bar collapses, moved its rows only as
    // far as its top; a list that scrolled 300 pixels while it moved down as far kept its rows in place; and rows that
    // moved back down the screen are no next page.
    @Test
    fun rowsMoveAsFarAsTheListsContentAndTopTogether() = runTest {
        val collapsed = readScreens(scrolled(EIGHT, 0, top = 500), scrolled(EIGHT, 0), motions = listOf(ScrollMotion(0, 900)))
        assertEquals(collapsed, "4 rows in reading order", merged(collapsed).substringBefore(","))
        val withoutEvents = run(harness(scrolled(EIGHT, 0, top = 500), Drag(ScrollEvidence.Absent, scrolled(EIGHT, 0))))
        assertEquals(withoutEvents, "4 rows in reading order", merged(withoutEvents).substringBefore(","))
        val inPlace = readScreens(scrolled(EIGHT, 0), scrolled(EIGHT, 300, top = 500), motions = listOf(ScrollMotion(300, 900)))
        assertEquals(inPlace, "4 rows in reading order", merged(inPlace).substringBefore(","))
        val back = readScreens(scrolled(EIGHT, 0), scrolled(EIGHT, 100, top = 500), motions = listOf(ScrollMotion(100, 900)))
        assertEquals(back, "No merged list of rows: the rows moved backwards.", merged(back))
    }

    // The screen changed after the drag, but the list sent no scroll event, so its rows are where they were, and rows that
    // show other texts there are not the same rows.
    @Test
    fun rowsThatMovedWithoutAScrollEventAreNotTheRowsBefore() = runTest {
        val result = run(harness(scrolled(EIGHT, 0), Drag(ScrollEvidence.Absent, scrolled(EIGHT, 300))))
        assertEquals(result, "No merged list of rows: ${ListPage.KEYS}.", merged(result))
    }

    // Plan 9B's A75: on kestrel-aw, TasksIncompleteTasksOnDate's read reached Tasks.org's end, where the next drag sent no
    // scroll event and the rows stayed in place, but the list's own node had changed. The read took that screen as the one
    // that it ended on, and it joins as the last page read again.
    @Test
    fun theLastPageReadAgainWithoutAScrollEventJoinsInPlace() = runTest {
        val end = scrolled(EIGHT, 300).let { screen -> screen.copy(elements = screen.elements.map { if (it.scrollable) it.copy(actions = setOf(ElementAction.SCROLL_BACKWARD)) else it }) }
        val result = run(harness(scrolled(EIGHT, 0), Drag(ScrollEvidence.Valid(ScrollMotion(300, 900)), scrolled(EIGHT, 300)), Drag(ScrollEvidence.Absent, end)))
        assertEquals(result, "5 rows in reading order", merged(result).substringBefore(","))
        assertTrue(result, "the list's end was reached" in result)
    }

    // A drag without scroll events did not move the content, here while the list's top moved up 100 pixels, so what the list
    // reported last still holds after it.
    @Test
    fun aDragWithoutEventsKeepsWhatTheListReportedLast() = runTest {
        val drags = arrayOf(
            Drag(ScrollEvidence.Valid(ScrollMotion(300, 900, 8)), scrolled(EIGHT, 300)),
            Drag(ScrollEvidence.Absent, scrolled(EIGHT, 300, top = 100)),
            Drag(ScrollEvidence.Valid(ScrollMotion(300, 900, 9)), scrolled(EIGHT, 600, top = 100)),
        )
        val result = run(harness(scrolled(EIGHT, 0), *drags))
        assertEquals(result, "No merged list of rows: the list's item count changed.", merged(result))
    }

    // The first page's rows fill only the list's top, and the drag moved them out of the strip that both pages show.
    @Test
    fun aStripWithoutRowsOfBothPagesIsNoOverlap() = runTest {
        val result = readScreens(scrolled(EIGHT.take(2), 0), scrolled(EIGHT.drop(2).take(2), -600), motions = listOf(ScrollMotion(700, 900)))
        assertEquals(result, "No merged list of rows: the rows have no overlap.", merged(result))
    }

    // Row B reaches 50 pixels into row C on both pages, so equal bounds no longer tell which row is which.
    @Test
    fun rowsThatOverlapEachOtherAreNoProof() = runTest {
        fun overlapping(offset: Int): ScreenSnapshot = scrolled(EIGHT, offset).let { screen ->
            screen.copy(elements = screen.elements.map { if (it.text == null && it.bounds.top == 500 - offset && it.bounds.bottom == 800 - offset) it.copy(bounds = it.bounds.copy(bottom = 850 - offset)) else it })
        }
        val result = readScreens(overlapping(0), overlapping(300), motions = listOf(ScrollMotion(300, 900)))
        assertEquals(result, "No merged list of rows: the row bounds disagree with the measured scroll.", merged(result))
    }

    // The run voids the rows as soon as a drag's evidence is invalid, so the page compares itself only directly.
    @Test
    fun invalidEvidenceJoinsNoPage() {
        val first = scrolled(EIGHT, 0)
        val next = scrolled(EIGHT, 300)
        fun page(screen: ScreenSnapshot): Pair<ScreenElement, List<IntRect>> {
            val list = screen.elements.indexOfFirst { it.scrollable }
            return screen.elements[list] to ListRows.of(screen, list, RowEffect.READ, null).map { screen.elements[it.index].bounds }
        }
        val (list, rows) = page(first)
        val (nextList, nextRows) = page(next)
        val follow = ListPage(list, rows, rows.map { null }, 0, null).next(nextList, nextRows, nextRows.map { null }, MeasuredScroll(1, ScrollEvidence.Invalid(BACKWARDS), first, next))
        assertEquals(BACKWARDS, (follow as Follow.Conflict).why)
    }

    // A79 (A77's open issue): rows of one height match by their bounds at every whole number of rows, so a drag whose measured
    // distance is a row short maps each row to the item before it. The rows that both pages show whole must keep their keys.
    @Test
    fun aDragThatMeasuredARowTooLittleIsNoEvidence() {
        val first = scrolled(EIGHT, 0)
        val next = scrolled(EIGHT, 600)
        fun page(screen: ScreenSnapshot): Triple<ScreenElement, List<IntRect>, List<String?>> {
            val list = screen.elements.indexOfFirst { it.scrollable }
            val rows = ListRows.of(screen, list, RowEffect.READ, null)
            return Triple(screen.elements[list], rows.map { screen.elements[it.index].bounds }, rows.map { it.key })
        }
        val (list, rows, keys) = page(first)
        val (nextList, nextRows, nextKeys) = page(next)
        val follow = ListPage(list, rows, keys, 0, null).next(nextList, nextRows, nextKeys, MeasuredScroll(1, ScrollEvidence.Valid(ScrollMotion(300, 900)), first, next))
        assertEquals(ListPage.KEYS, (follow as? Follow.Conflict)?.why)
    }

    // Review of A74: a cut row at the page's edge may show fewer texts and no checkbox, but a row that both pages show whole
    // must show the same texts, and a text that both pages checked must show the same marks.
    @Test
    fun aRowCutAtThePagesEdgeMayShowFewerTextsOrNoCheckbox() = runTest {
        val rows = listOf("A", "B", "C", "D", "E").map { Item(null, listOf(it, "$it day"), false) }
        val fewer = readScreens(scrolled(rows, 0, bottom = 1240), scrolled(rows, 300, bottom = 1240), motions = listOf(ScrollMotion(300, 900)))
        assertTrue(fewer, "Row 4: \"D\" [formatting not checked] · \"D day\" [formatting not checked]" in fewer)
        val unchecked = readScreens(scrolled(rows, 0), scrolled(rows, 450), motions = listOf(ScrollMotion(450, 900)))
        assertEquals(unchecked, "5 rows in reading order", merged(unchecked).substringBefore(","))
        // The first page shows only 10 pixels of its last row: no text and no checkbox yet.
        val sliver = readScreens(scrolled(rows, 0, bottom = 1110), scrolled(rows, 300, bottom = 1110), motions = listOf(ScrollMotion(300, 900)))
        assertEquals(sliver, "4 rows in reading order", merged(sliver).substringBefore(","))
    }

    @Test
    fun aWholeRowWithAnotherTextCountIsAnotherRow() = runTest {
        val before = listOf("A", "B", "C", "D", "E").map { Item(null, it) }
        val after = before.map { if (it.texts.single() == "C") Item(null, "C", "Extra") else it }
        val result = readScreens(scrolled(before, 0), scrolled(after, 300), motions = listOf(ScrollMotion(300, 900)))
        assertEquals(result, "No merged list of rows: ${ListPage.KEYS}.", merged(result))
    }

    @Test
    fun aTextCheckedOnBothPagesMustShowTheSameMarks() = runTest {
        val rows = listOf("A", "B", "C", "D", "E").map { Item(null, it) }
        val harness = harness(scrolled(rows, 0), Drag(ScrollEvidence.Valid(ScrollMotion(300, 900)), scrolled(rows, 300)))
        harness.screenshots.approvals += APP to ScriptedModel.INFO.providerId
        harness.eyes.draw = { box ->
            val ink = InkBox(InkBox.WHITE, box.width, box.height)
            val label = harness.screen.current?.elements?.firstOrNull { it.bounds == box }?.text
            (if (label == "C" && harness.screen.actions.isEmpty()) ink.text(InkBox.RED) else ink.text(InkBox.GREY)).pixels
        }
        val result = run(harness)
        assertEquals(result, "No merged list of rows: a row showed other texts or another state on another page.", merged(result))
    }

    // Review of A74: a scroll event that came after the drag's evidence was read moved the screen past the page that the
    // evidence describes. The page that joins is the screen that the drag measured, never a newer one.
    @Test
    fun aPageJoinsAsTheScreenThatTheDragMeasured() = runTest {
        val drag = Drag(ScrollEvidence.Valid(ScrollMotion(300, 900)), after = scrolled(EIGHT, 300), current = scrolled(EIGHT, 600))
        val result = run(harness(scrolled(EIGHT, 0), drag, count = 1))
        assertEquals(result, "5 rows in reading order", merged(result).substringBefore(","))
    }

    // Review of A74: a drag of +601 and −1 pixels, after which the page repeated, proved no movement and no end.
    @Test
    fun contradictoryEvidenceEndsTheMergedListButNeverTheList() = runTest {
        val first = scrolled(EIGHT, 0)
        val result = run(harness(first, Drag(ScrollEvidence.Invalid(BACKWARDS), after = first)))
        assertEquals(result, "No merged list of rows: $BACKWARDS.", merged(result))
        assertTrue(result, "the list's end was not reached" in result)
    }

    @Test
    fun aDragThatStartedAfterTheListMovedIsNoEvidence() = runTest {
        val drag = Drag(ScrollEvidence.Valid(ScrollMotion(300, 900)), after = scrolled(EIGHT, 450), before = scrolled(EIGHT, 150))
        val result = run(harness(scrolled(EIGHT, 0), drag))
        assertEquals(result, "No merged list of rows: the list moved between its last page and the next drag.", merged(result))
        val offsets = readScreens(scrolled(EIGHT, 0), scrolled(EIGHT, 300), scrolled(EIGHT, 600), motions = listOf(ScrollMotion(300, 900, from = 0, to = 300), ScrollMotion(300, 900, from = 310, to = 610)))
        assertEquals(offsets, "No merged list of rows: the list moved between its last page and the next drag.", merged(offsets))
    }

    @Test
    fun onlyAListWithoutPositionsIsReadWithAMeasuredDrag() = runTest {
        val positioned = Harness(tasks(listOf(Item(0, "A"), Item(1, "B"))), readCalls())
        positioned.screen.on({ action, _ -> action is ScreenAction.Scroll && positioned.screen.actions.size == 1 }) { tasks(listOf(Item(1, "B"), Item(2, "C"))) }
        positioned.run("How many tasks are there?")
        val positionedScrolls = positioned.screen.actions.filterIsInstance<ScreenAction.Scroll>()
        assertEquals(positionedScrolls.toString(), listOf(null, null), positionedScrolls.map { it.measure })

        val unpositioned = harness(scrolled(EIGHT, 0), Drag(ScrollEvidence.Valid(ScrollMotion(300, 900)), scrolled(EIGHT, 300)))
        run(unpositioned)
        val drags = unpositioned.screen.actions.filterIsInstance<ScreenAction.Scroll>().map { it.measure }
        assertEquals(listOf(ScrollMeasure(null), ScrollMeasure(1)), drags)

        // Once the pages cannot merge, a drag would measure nothing that the read uses.
        val broken = harness(scrolled(EIGHT, 0), Drag(ScrollEvidence.Valid(ScrollMotion(1200, 1200)), scrolled(EIGHT, 1200)), Drag(null, scrolled(EIGHT, 1500)))
        run(broken)
        assertEquals(listOf(ScrollMeasure(null), null, null), broken.screen.actions.filterIsInstance<ScreenAction.Scroll>().map { it.measure })
    }

    // The step of a measured drag is judged on the screen that the drag measured: the list sent no scroll event, so a change
    // that showed only after its page was read is not the drag's.
    @Test
    fun aMeasuredDragIsJudgedOnTheScreenThatItMeasured() = runTest {
        val first = scrolled(EIGHT, 0)
        val result = run(harness(first, Drag(ScrollEvidence.Absent, after = first, current = scrolled(EIGHT, 300))))
        assertTrue(result, "it stopped: list-end; the list's end was reached" in result)
    }

    private suspend fun measured(motion: ScrollMotion, changed: Boolean = false): String {
        val items = listOf("A", "B", "C", "D", "E").map { Item(null, it) }
        return read(items.take(4), items.drop(1), motions = listOf(motion), changed = changed)
    }

    private suspend fun read(vararg pages: List<Item>, motions: List<ScrollMotion> = emptyList(), changed: Boolean = false, clipped: Boolean = false): String {
        fun page(index: Int): ScreenSnapshot {
            val snapshot = tasks(pages[index])
            if (motions.isEmpty()) return snapshot
            val top = if (clipped && index > 0) 100 else 200
            val bottom = if (clipped && index == 0) 1250 else 1400
            val shift = if (clipped && index > 0) 150 else 0
            val elements = snapshot.elements.map {
                val box = it.bounds
                val moved = when {
                    it.scrollable -> box.copy(top = top, bottom = bottom)
                    else -> box.copy(
                        top = maxOf(top, box.top - shift),
                        bottom = minOf(bottom, box.bottom - shift) - if (changed && index == 1 && box.top == 500) 3 else 0,
                    )
                }
                it.copy(bounds = moved)
            }
            return snapshot.copy(elements = elements)
        }
        return readScreens(*pages.indices.map(::page).toTypedArray(), motions = motions)
    }

    // A read of [screens], one after another; each later one is reached by a measured drag that reports its motion, and with
    // no motion for it, by a drag that Android could not measure.
    private suspend fun readScreens(vararg screens: ScreenSnapshot, motions: List<ScrollMotion>): String {
        val drags = screens.drop(1).mapIndexed { index, screen -> motions.getOrNull(index)?.let { Drag(ScrollEvidence.Valid(it), screen) } ?: Drag(null, screen) }
        return run(harness(screens.first(), *drags.toTypedArray()))
    }

    /**
     * One drag of a read: its [evidence] (none when Android could not measure it), the screen that it measured ([after]),
     * the screen that it started on ([before], the screen at the time when null), and the screen that shows afterwards
     * ([current]), which a scroll event after the measurement can move past [after].
     */
    private class Drag(val evidence: ScrollEvidence?, val after: ScreenSnapshot, val current: ScreenSnapshot = after, val before: ScreenSnapshot? = null)

    // A read that starts on [first] and moves by [drags]; a drag after the last finds the list's end.
    private fun harness(first: ScreenSnapshot, vararg drags: Drag, count: Int? = null): Harness {
        val harness = Harness(first, readCalls(count))
        val next = ArrayDeque(drags.toList())
        var id = 0L
        harness.screen.outcome = { action ->
            val start = harness.screen.current!!
            val drag = next.firstOrNull()
            val measured = (action as? ScreenAction.Scroll)?.measure?.let {
                val evidence = if (drag == null) ScrollEvidence.Absent else drag.evidence
                evidence?.let { MeasuredScroll(++id, it, drag?.before ?: start, drag?.after ?: start) }
            }
            ActionOutcome(done = true, measured = measured)
        }
        harness.screen.on({ action, _ -> action is ScreenAction.Scroll && next.isNotEmpty() }) { next.removeFirst().current }
        return harness
    }

    private suspend fun run(harness: Harness): String {
        harness.run("How many tasks are there?")
        return harness.requestText(1).substringAfter("Result (step").substringBefore("\nEarlier screen")
    }

    // The line that says whether the read's pages merged: the merged list's first line, or why there is none.
    private fun merged(result: String): String = result.lines().first { it.startsWith("No merged list of rows") || " rows in reading order" in it }

    private fun readCalls(count: Int? = null) = listOf(
        call(
            "repeat", null, null, null,
            *listOfNotNull("list" to mapOf("label" to "Tasks"), "effect" to "read", "reason" to "read all", "category" to "reading", "formatting" to true, count?.let { "count" to it }).toTypedArray(),
        ),
        call("fail", null, null, null, "reason" to "Read only."),
    )

    // [items], 300 pixels each, seen through a list from [top] to [bottom] that has scrolled [offset] pixels: Android reports
    // only the rows, checkboxes and texts that show, each clipped to the list.
    private fun scrolled(items: List<Item>, offset: Int, top: Int = 200, bottom: Int = 1400): ScreenSnapshot {
        fun shows(at: Int) = at + ScreenBuilder.ROW > top && at < bottom
        val screen = ScreenBuilder.screen(APP, "Tasks") {
            // The list keeps its key, which the builder makes from its top, wherever its top moves.
            val list = list("Tasks", 200, 2200, viewId = "tasks")
            items.forEachIndexed { index, item ->
                val rowTop = top + index * 300 - offset
                if (rowTop + 300 <= top || rowTop >= bottom) return@forEachIndexed
                val row = group("task", rowTop, rowTop + 300, parent = list, listRow = item.position)
                item.checked?.takeIf { shows(rowTop + 20) }?.let { checkbox(it, rowTop + 20, row) }
                item.texts.forEachIndexed { at, text -> if (shows(rowTop + 20 + at * 130)) text(text, rowTop + 20 + at * 130, parent = row) }
            }
        }
        return screen.copy(
            elements = screen.elements.map {
                it.copy(bounds = if (it.scrollable) it.bounds.copy(top = top, bottom = bottom) else it.bounds.copy(top = maxOf(top, it.bounds.top), bottom = minOf(bottom, it.bounds.bottom)))
            },
        )
    }

    private fun tasks(items: List<Item>): ScreenSnapshot = ScreenBuilder.screen(APP, "Tasks") {
        val list = list("Tasks", 200, 2200, viewId = "tasks")
        items.forEachIndexed { index, item ->
            val top = 200 + index * 300
            val row = group("task", top, top + 300, parent = list, listRow = item.position)
            item.checked?.let { checkbox(it, top + 20, row) }
            item.texts.forEachIndexed { at, text -> text(text, top + 20 + at * 130, parent = row) }
        }
    }

    private companion object {
        const val APP = "com.example.tasks"
        const val BACKWARDS = "the list scrolled backwards during the drag"
        const val RANGE = "the visible items that the list reports disagree with the measured scroll"
        val EIGHT = listOf("A", "B", "C", "D", "E", "F", "G", "H").map { Item(null, it) }
    }
}
