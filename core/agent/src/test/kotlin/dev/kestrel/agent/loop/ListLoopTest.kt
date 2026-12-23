package dev.kestrel.agent.loop

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan 9B, Task 15: `repeat`'s loop over list items, its identities, reconciliation, bounds and cancellation. */
class ListLoopTest {
    /** One item of the fixture list: its texts, a state and whether its control does anything. */
    private data class Item(var title: String, val note: String? = null, var checked: Boolean = false, val dead: Boolean = false, val blank: Boolean = false)

    /**
     * A list app as the loop sees it: [items] in order, [window] rows visible from [offset]. Each row holds its title, its
     * note, a checkbox and a "Delete" button; [onAct] is what the operation does to the item, and [after] runs after it, as
     * an app that reorders or grows its list does.
     */
    private class FakeList(
        val items: MutableList<Item>,
        val window: Int = 8,
        val onAct: FakeList.(Item) -> Unit,
        val after: FakeList.() -> Unit = {},
    ) : LoopScreen {
        var offset = 0
        var steps = Int.MAX_VALUE
        var stopAfter: Int? = null
        var actions = 0
        val acted = mutableListOf<Item>()

        // Whether the screen can place its rows, as a list with positions or with measured drags can.
        var placed = false

        override suspend fun read(): ScreenSnapshot = snapshot()

        override fun list(snapshot: ScreenSnapshot): Int? = 0.takeIf { snapshot.elements.isNotEmpty() }

        override fun places(snapshot: ScreenSnapshot, list: Int): List<Int>? = if (placed) rowOrder(snapshot).indices.map { offset + it } else null

        override suspend fun act(snapshot: ScreenSnapshot, control: Int): LoopScreen.Acted {
            val row = snapshot.elements[control].parent.takeIf { it != 0 } ?: control
            val item = items[offset + rowOrder(snapshot).indexOf(row)]
            acted += item
            actions++
            steps--
            if (!item.dead) onAct(item)
            after()
            return LoopScreen.Acted(ran = true)
        }

        override suspend fun scroll(snapshot: ScreenSnapshot, list: Int): LoopStop? {
            steps--
            if (offset + window >= items.size) return LoopStop.LIST_END
            offset = minOf(offset + window - 1, maxOf(0, items.size - window))
            return null
        }

        override suspend fun back() = Unit

        override suspend fun interrupted(): LoopStop? = LoopStop.CANCELLED.takeIf { stopAfter != null && actions >= stopAfter!! }

        override fun stepsLeft(): Int = steps

        override fun elapsedMillis(): Long = 0

        private fun rowOrder(snapshot: ScreenSnapshot): List<Int> = snapshot.elements.indices.filter { snapshot.elements[it].parent == 0 }

        fun snapshot(): ScreenSnapshot {
            if (offset > maxOf(0, items.size - window)) offset = maxOf(0, items.size - window)
            val elements = mutableListOf(element(0, null, IntRect(0, 0, 1000, 2000), className = "androidx.recyclerview.widget.RecyclerView", scrollable = true))
            items.drop(offset).take(window).forEachIndexed { position, item ->
                val top = position * 200
                val row = elements.size
                elements += element(row, 0, IntRect(0, top, 1000, top + 200), clickable = true)
                // A row that shows nothing yet, as a row half outside the list's edge does.
                if (item.blank) return@forEachIndexed
                elements += element(elements.size, row, IntRect(0, top, 600, top + 100), text = item.title)
                item.note?.let { elements += element(elements.size, row, IntRect(0, top + 100, 600, top + 200), text = it) }
                elements += element(elements.size, row, IntRect(600, top, 800, top + 200), className = "android.widget.CheckBox", checkable = true, checked = item.checked, clickable = true)
                elements += element(elements.size, row, IntRect(800, top, 1000, top + 200), description = "Delete", className = "android.widget.ImageButton", clickable = true)
            }
            return ScreenSnapshot(0, listOf(WindowSummary(1, WindowKind.APPLICATION, PACKAGE, null, IntRect(0, 0, 1000, 2000), active = true, focused = true)), elements)
        }

        private fun element(
            index: Int,
            parent: Int?,
            bounds: IntRect,
            text: String? = null,
            description: String? = null,
            className: String = "android.widget.TextView",
            clickable: Boolean = false,
            checkable: Boolean = false,
            checked: Boolean = false,
            scrollable: Boolean = false,
        ) = ScreenElement(
            key = "$PACKAGE|$index|${text ?: description ?: className}",
            windowId = 1,
            parent = parent,
            packageName = PACKAGE,
            className = className,
            text = text,
            contentDescription = description,
            label = text ?: description,
            bounds = bounds,
            clickable = clickable,
            checkable = checkable,
            checked = checked,
            scrollable = scrollable,
        )

        companion object {
            const val PACKAGE = "com.example.list"
        }
    }

    private fun marked(total: Int, marks: Set<Int>) = MutableList(total) { Item("Item $it", note = if (it in marks) "marked" else "plain") }

    private val remove: FakeList.(Item) -> Unit = { items.remove(it) }

    private suspend fun run(list: FakeList, effect: RowEffect, control: String?, match: String?, count: Int? = null): LoopRecord =
        ListLoop(LoopSpec(effect, control, match, count, stopText = null), list).run()

    // Behaviour 1: on a list of 40 rows with 6 marked, "remove every marked row" handles 6 and stops at the list's end; with
    // a count of 3 it stops at 3.
    @Test
    fun everyMarkedRowIsRemovedAndACountStopsTheLoop() = runTest {
        val marks = setOf(1, 7, 12, 20, 33, 39)
        val all = FakeList(marked(40, marks), onAct = remove)

        val record = run(all, RowEffect.REMOVE, "Delete", "marked")

        assertEquals(6, record.handled.size)
        assertEquals(LoopStop.LIST_END to true, record.stop to record.listEnd)
        assertTrue(all.items.none { it.note == "marked" })
        assertEquals(34, all.items.size)

        val three = FakeList(marked(40, marks), onAct = remove)
        val counted = run(three, RowEffect.REMOVE, "Delete", "marked", count = 3)
        assertEquals(LoopStop.COUNT to 3, counted.stop to counted.handled.size)
        assertEquals(3, three.items.count { it.note == "marked" })
    }

    // Fix round 4: a read acts on no row, so a row that shows no text yet, as a row at the list's edge does, needs no
    // identity; the read goes on to the list's end and acts only by scrolling.
    @Test
    fun aReadGoesPastARowWithoutTextToTheListsEnd() = runTest {
        val items = MutableList(20) { Item("Item $it") }.apply { set(7, Item("", blank = true)) }
        val list = FakeList(items, onAct = remove)

        val record = run(list, RowEffect.READ, null, null)

        assertEquals(LoopStop.LIST_END to true, record.stop to record.listEnd)
        assertEquals(0, list.actions)
        assertEquals(20, list.items.size)
    }

    // Behaviour 2: a control that does nothing ends the loop after 8 actions without progress.
    @Test
    fun aControlThatDoesNothingEndsTheLoopAfterEightActions() = runTest {
        val items = mutableListOf(Item("A", "marked", dead = true), Item("B", "marked", dead = true), Item("C", "plain"))
        val list = FakeList(items, onAct = remove)

        val record = run(list, RowEffect.REMOVE, "Delete", "marked")

        assertEquals(LoopStop.NO_PROGRESS, record.stop)
        assertEquals(LoopSpec.WITHOUT_PROGRESS, list.actions)
        assertFalse(record.listEnd)
    }

    // Behaviour 5 (I11): two marked rows with the same texts are both removed for every row, each by the key's count; with
    // a count of one, one is.
    @Test
    fun duplicateRowsAreEachRemovedByTheirKeysCount() = runTest {
        fun twins() = mutableListOf(Item("Milk", "marked"), Item("Bread", "plain"), Item("Milk", "marked"))
        val both = FakeList(twins(), onAct = remove)

        val record = run(both, RowEffect.REMOVE, "Delete", "marked")

        assertEquals(2, record.handled.size)
        assertEquals(listOf("Bread"), both.items.map { it.title })
        val one = FakeList(twins(), onAct = remove)
        assertEquals(LoopStop.COUNT to 1, run(one, RowEffect.REMOVE, "Delete", "marked", count = 1).let { it.stop to it.handled.size })
    }

    // Behaviour 5a (R2-6): three equal rows whose rows shift up after each removal are each removed once; a removal that also
    // changes a row that does not match is not proved, and the loop stops ambiguous.
    @Test
    fun equalRowsThatShiftUpAreRemovedByCountAndAnUnprovedChangeStopsTheLoop() = runTest {
        val shift = FakeList(MutableList(3) { Item("Milk", "marked") }.apply { add(Item("Bread", "plain")) }, onAct = remove)

        val record = run(shift, RowEffect.REMOVE, "Delete", "marked")

        assertEquals(3, record.handled.size)
        assertEquals(3, shift.acted.size)
        assertEquals(listOf("Bread"), shift.items.map { it.title })

        val messy = FakeList(mutableListOf(Item("Milk", "marked"), Item("Bread", "plain"), Item("Eggs", "plain"), Item("Milk", "marked")), onAct = {
            items.remove(it)
            items.firstOrNull { other -> other.title == "Eggs" }?.title = "Ham"
        })
        assertEquals(LoopStop.AMBIGUOUS, run(messy, RowEffect.REMOVE, "Delete", "marked").stop)
    }

    // Behaviour 5b (R2-6): two equal rows that swap places after each state action are told apart by their new state, and
    // the done one is never acted on again.
    @Test
    fun equalRowsThatSwapAreToldApartByTheirState() = runTest {
        val swap = FakeList(mutableListOf(Item("Call mom", "marked"), Item("Call mom", "marked"), Item("Pay rent", "plain")), onAct = { it.checked = !it.checked }, after = {
            items.add(0, items.removeAt(1))
        })

        val record = run(swap, RowEffect.STATE, null, "marked")

        assertEquals(2, record.handled.size)
        assertEquals(2, swap.acted.map(System::identityHashCode).toSet().size)
        assertTrue(swap.items.filter { it.note == "marked" }.all { it.checked })
    }

    // Behaviour 5c (R2-6): an edit that renames each matching row keeps its identity by its unchanged texts and the row that
    // it made is not handled again; a matching row with no text left after the edited control has no identity, and the loop
    // stops ambiguous before acting on it.
    @Test
    fun anEditThatRenamesTheRowIsNotHandledAgainAndARowWithoutTextStopsTheLoop() = runTest {
        val rename = FakeList(mutableListOf(Item("Milk", "marked"), Item("Bread", "plain"), Item("Eggs", "marked")), onAct = { it.title = it.title + " (done)" })

        val record = run(rename, RowEffect.EDIT, "Delete", "marked")

        assertEquals(2, record.handled.size)
        assertEquals(listOf("Milk (done)", "Bread", "Eggs (done)"), rename.items.map { it.title })
        assertEquals(LoopStop.LIST_END, record.stop)

        val bare = FakeList(mutableListOf(Item("", null)), onAct = { it.title = "x" })
        val stopped = ListLoop(LoopSpec(RowEffect.OPEN_AND_RETURN, "Delete", null, null, null), bare).run()
        assertEquals(LoopStop.AMBIGUOUS to 0, stopped.stop to bare.actions)
    }

    // Behaviour 6 (I11): a list that reorders after each action has no row handled twice and none missed.
    @Test
    fun aReorderedListHandlesEachRowOnce() = runTest {
        val items = MutableList(10) { Item("Task $it", if (it % 2 == 0) "marked" else "plain") }
        // The whole list is visible, as a reordering within a screen is; a reordering that moves rows out of view is ambiguous.
        val list = FakeList(items, window = 10, onAct = { it.checked = true }, after = { items.reverse() })

        val record = run(list, RowEffect.STATE, null, "marked")

        assertEquals(5, record.handled.size)
        assertEquals(5, list.acted.map(System::identityHashCode).toSet().size)
        assertTrue(items.filter { it.note == "marked" }.all { it.checked })
    }

    // Behaviour 7 (I11): a marked row that appears during the loop is handled; a list that grows without end stops at the bound.
    @Test
    fun aGrowingListIsHandledAndOneThatNeverEndsStopsAtTheBound() = runTest {
        var added = false
        val grows = FakeList(mutableListOf(Item("A", "marked"), Item("B", "plain")), onAct = remove, after = {
            if (!added) {
                items += Item("C", "marked")
                added = true
            }
        })
        assertEquals(2, run(grows, RowEffect.REMOVE, "Delete", "marked").handled.size)

        var n = 0
        val endless = FakeList(mutableListOf(Item("X0", "marked")), onAct = remove, after = { items += Item("X${++n}", "marked") })
        val record = ListLoop(LoopSpec(RowEffect.REMOVE, "Delete", "marked", null, null, maxActions = 20), endless).run()
        assertEquals(LoopStop.BOUND, record.stop)
        assertEquals(20, endless.actions)
    }

    // Behaviour 8 (I11): a stop between two actions ends the loop before the next; each action counts one step, and a loop
    // started with 5 steps left acts at most 5 times.
    @Test
    fun aStopEndsTheLoopAndTheStepsLeftBoundIt() = runTest {
        val stopped = FakeList(marked(10, (0..9).toSet()), onAct = remove).apply { stopAfter = 2 }
        val record = run(stopped, RowEffect.REMOVE, "Delete", "marked")
        assertEquals(LoopStop.CANCELLED to 2, record.stop to stopped.actions)

        val budget = FakeList(marked(10, (0..9).toSet()), onAct = remove).apply { steps = 5 }
        val bounded = run(budget, RowEffect.REMOVE, "Delete", "marked")
        assertEquals(LoopStop.BOUND to 5, bounded.stop to budget.actions)
    }

    // A76: an opened row comes back unchanged, so equal rows are told apart by their places in the list, also a row that two
    // pages show; without places, the loop stops at the second equal row rather than open the first one again.
    @Test
    fun equalRowsThatAnOpeningLeavesUnchangedAreEachOpenedOnceByTheirPlaces() = runTest {
        fun recipes() = listOf("Soup", "Pie", "Salad", "Milk", "Milk", "Stew", "Milk", "Bread").map { Item(it, "card") }.toMutableList()
        val placed = FakeList(recipes(), window = 4, onAct = {}).apply { this.placed = true }

        val record = run(placed, RowEffect.OPEN_AND_RETURN, null, "Milk")

        assertEquals(LoopStop.LIST_END to 3, record.stop to record.handled.size)
        assertEquals(3, placed.acted.map(System::identityHashCode).toSet().size)
        assertEquals(3, placed.acted.size)

        val unplaced = FakeList(recipes(), window = 4, onAct = {})
        val stopped = run(unplaced, RowEffect.OPEN_AND_RETURN, null, "Milk")
        assertEquals(LoopStop.AMBIGUOUS to "equal rows cannot be told apart after one of them was opened", stopped.stop to stopped.detail)
        assertEquals(1, unplaced.acted.size)
    }
}
