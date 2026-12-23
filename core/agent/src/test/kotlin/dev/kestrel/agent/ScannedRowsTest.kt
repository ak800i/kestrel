package dev.kestrel.agent

import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollMotion
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
        val result = measured(ScrollMotion(1200, 1200))
        assertTrue(result, "no overlap" in result)
    }

    @Test
    fun aFlingPastTheEndOfTheDragIsNotOneMeasuredPage() = runTest {
        val result = measured(ScrollMotion(300, 250))
        assertTrue(result, "farther than the drag" in result)
    }

    @Test
    fun anEventThatDisagreesWithEvenOneRowIsNotProof() = runTest {
        val result = measured(ScrollMotion(300, 750), changed = true)
        assertTrue(result, "bounds" in result)
    }

    @Test
    fun clippedRowsAndAMovingToolbarUseTheSameDisplacement() = runTest {
        val a = listOf(Item(null, "A"), Item(null, "B"), Item(null, "C"), Item(null, "D"))
        val b = listOf(Item(null, "B"), Item(null, "C"), Item(null, "D", "Friday"), Item(null, "E"))
        val result = read(a, b, motions = listOf(ScrollMotion(350, 500)), clipped = true)
        assertTrue(result, "5 rows in reading order" in result && "Row 4: \"D\" [formatting not checked] · \"Friday\"" in result)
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
        val harness = Harness(
            page(0),
            listOf(
                call("repeat", null, null, null, "list" to mapOf("label" to "Tasks"), "effect" to "read", "reason" to "read all", "category" to "reading"),
                call("fail", null, null, null, "reason" to "Read only."),
            ),
        )
        val next = ArrayDeque(pages.indices.drop(1))
        harness.screen.outcome = { action ->
            ActionOutcome(done = true, motion = if (action is ScreenAction.Scroll && action.measure) next.firstOrNull()?.let { motions.getOrNull(it - 1) } else null)
        }
        harness.screen.on({ action, _ -> action is ScreenAction.Scroll && next.isNotEmpty() }) { page(next.removeFirst()) }
        harness.run("How many tasks are there?")
        return harness.requestText(1).substringAfter("Result (step").substringBefore("\nEarlier screen")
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
    }
}
