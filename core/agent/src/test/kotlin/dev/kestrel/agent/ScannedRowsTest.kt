package dev.kestrel.agent

import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 11.4: `repeat`'s read joins its pages into one numbered list only by the list's own row positions, and says so when
 * it cannot.
 */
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

    // The result of a read of [pages], one after another, which ends at the last one.
    private suspend fun read(vararg pages: List<Item>): String {
        val harness = Harness(
            tasks(pages.first()),
            listOf(
                call("repeat", null, null, null, "list" to mapOf("label" to "Tasks"), "effect" to "read", "reason" to "read all", "category" to "reading"),
                call("fail", null, null, null, "reason" to "Read only."),
            ),
        )
        val next = ArrayDeque(pages.drop(1))
        harness.screen.on({ action, _ -> action is ScreenAction.Scroll && next.isNotEmpty() }) { tasks(next.removeFirst()) }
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
