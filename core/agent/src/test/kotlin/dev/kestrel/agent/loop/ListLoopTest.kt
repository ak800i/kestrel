package dev.kestrel.agent.loop

import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollAxis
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

        // The axis that the list reports, if any.
        var axis: ScrollAxis? = ScrollAxis.VERTICAL

        // Whether the screen can place its rows, as a list with positions or with measured drags can.
        var placed = false

        // Whether the rows carry the list's positions, and the list its count of items, as a list's collection info gives them.
        var positioned = false
        var counted = false

        // A count that the list reports and never updates, as a list whose collection info lags behind its rows.
        var staleCount: Int? = null

        // Whether the list itself does not scroll and a scrolling container around it does, as a plain list in a ScrollView.
        var inScrollingParent = false
        var scrolls = 0
        var scrollsUp = 0

        private val listIndex get() = if (inScrollingParent) 1 else 0

        override suspend fun read(): ScreenSnapshot = snapshot()

        override fun list(snapshot: ScreenSnapshot): Int? = listIndex.takeIf { snapshot.elements.size > it }

        override fun places(snapshot: ScreenSnapshot, list: Int): List<Int>? = if (placed) rowOrder(snapshot).indices.map { offset + it } else null

        // The control deletes its own row when it is the row's "Delete" button, as the safety check rates that label.
        override fun deletion(snapshot: ScreenSnapshot, control: Int, row: Int): Deletion =
            if (snapshot.elements[control].contentDescription == "Delete") Deletion.ROW else Deletion.NONE

        override suspend fun act(snapshot: ScreenSnapshot, target: RowTarget): LoopScreen.Acted {
            val control = target.row.control!!
            val row = snapshot.elements[control].parent.takeIf { it != listIndex } ?: control
            val item = items[offset + rowOrder(snapshot).indexOf(row)]
            acted += item
            actions++
            steps--
            if (!item.dead) onAct(item)
            after()
            return LoopScreen.Acted(ran = true)
        }

        // A scroll that moved the list says so, as a measured drag does, also between two equal pages.
        override var moved = false

        override suspend fun scroll(snapshot: ScreenSnapshot, list: Int): LoopStop? {
            steps--
            scrolls++
            moved = false
            if (offset + window >= items.size) return LoopStop.LIST_END
            offset = minOf(offset + window - 1, maxOf(0, items.size - window))
            moved = true
            return null
        }

        override suspend fun scrollUp(snapshot: ScreenSnapshot, list: Int): LoopStop? {
            steps--
            scrollsUp++
            if (offset == 0) return LoopStop.LIST_END
            offset = maxOf(0, offset - (window - 1))
            return null
        }

        override suspend fun back() = Unit

        override suspend fun interrupted(): LoopStop? = LoopStop.CANCELLED.takeIf { stopAfter != null && actions >= stopAfter!! }

        override fun stepsLeft(): Int = steps

        override fun elapsedMillis(): Long = 0

        private fun rowOrder(snapshot: ScreenSnapshot): List<Int> = snapshot.elements.indices.filter { snapshot.elements[it].parent == listIndex }

        fun snapshot(): ScreenSnapshot {
            if (offset > maxOf(0, items.size - window)) offset = maxOf(0, items.size - window)
            // The list offers a scroll back while rows lie above it and one on while rows lie below it, and it scrolls only when
            // it offers one, as a RecyclerView reports them; in a scrolling parent, the parent offers them and the list none.
            val scrolls = setOfNotNull(ElementAction.SCROLL_BACKWARD.takeIf { offset > 0 }, ElementAction.SCROLL_FORWARD.takeIf { offset + window < items.size })
            val count = staleCount ?: items.size.takeIf { counted }
            val elements = if (inScrollingParent) {
                mutableListOf(
                    element(0, null, IntRect(0, 0, 1000, 2000), className = "android.widget.ScrollView", scrollable = scrolls.isNotEmpty(), actions = scrolls),
                    element(1, 0, IntRect(0, 0, 1000, 2000), className = "android.widget.ListView", listCount = count),
                )
            } else {
                mutableListOf(
                    element(
                        0, null, IntRect(0, 0, 1000, 2000), className = "androidx.recyclerview.widget.RecyclerView", scrollable = scrolls.isNotEmpty(), actions = scrolls,
                        listCount = count,
                    ),
                )
            }
            items.drop(offset).take(window).forEachIndexed { position, item ->
                val top = position * 200
                val row = elements.size
                elements += element(row, listIndex, IntRect(0, top, 1000, top + 200), clickable = true, listRow = (offset + position).takeIf { positioned })
                // A row that shows nothing yet, as a row half outside the list's edge does.
                if (item.blank) return@forEachIndexed
                elements += element(elements.size, row, IntRect(0, top, 600, top + 100), text = item.title)
                item.note?.let { elements += element(elements.size, row, IntRect(0, top + 100, 600, top + 200), text = it) }
                elements += element(elements.size, row, IntRect(600, top, 700, top + 200), className = "android.widget.CheckBox", checkable = true, checked = item.checked, clickable = true)
                elements += element(elements.size, row, IntRect(700, top, 800, top + 200), description = "Rename", className = "android.widget.ImageButton", clickable = true)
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
            actions: Set<ElementAction> = emptySet(),
            listRow: Int? = null,
            listCount: Int? = null,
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
            scrollAxis = axis.takeIf { scrollable },
            actions = actions,
            listRow = listRow,
            listCount = listCount,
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

    // Behaviour 2: a control that does nothing ends the loop after 8 actions without progress; a delete that shows no effect is
    // never tapped again (A78), so a dead delete stops the loop after its one tap.
    @Test
    fun aControlThatDoesNothingEndsTheLoopAfterEightActions() = runTest {
        val items = mutableListOf(Item("A", "marked", dead = true), Item("B", "marked", dead = true), Item("C", "plain"))
        val list = FakeList(items, onAct = { it.checked = !it.checked })

        val record = run(list, RowEffect.STATE, null, "marked")

        assertEquals(LoopStop.NO_PROGRESS, record.stop)
        assertEquals(LoopSpec.WITHOUT_PROGRESS, list.actions)
        assertFalse(record.listEnd)

        val dead = FakeList(items, onAct = remove)
        val stopped = run(dead, RowEffect.REMOVE, "Delete", "marked")
        assertEquals(LoopStop.AMBIGUOUS to 1, stopped.stop to dead.actions)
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

        val record = run(rename, RowEffect.EDIT, "Rename", "marked")

        assertEquals(2, record.handled.size)
        assertEquals(listOf("Milk (done)", "Bread", "Eggs (done)"), rename.items.map { it.title })
        assertEquals(LoopStop.LIST_END, record.stop)

        val bare = FakeList(mutableListOf(Item("", blank = true)), onAct = { it.title = "x" })
        val stopped = ListLoop(LoopSpec(RowEffect.OPEN_AND_RETURN, null, null, null, null), bare).run()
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
        assertEquals(LoopStop.AMBIGUOUS to ListLoop.UNPLACED, stopped.stop to stopped.detail)
        assertEquals(1, unplaced.acted.size)
    }

    // A76: a loop that acts on rows starts at the list's top, so a matching row above the screen that the call began on is
    // handled too, as after a read that left the list at its end; a read starts where the list shows.
    @Test
    fun aLoopThatActsOnRowsStartsAtTheListsTop() = runTest {
        val list = FakeList(marked(12, setOf(1, 10)), window = 4, onAct = remove).apply { offset = 8 }

        val record = run(list, RowEffect.REMOVE, "Delete", "marked")

        assertEquals(LoopStop.LIST_END to 2, record.stop to record.handled.size)
        assertEquals(3, record.rewound)
        assertTrue(list.items.none { it.note == "marked" })

        // A list that gives no axis scrolls back as a vertical one does; a sideways list's backward scroll is no way up.
        val unknown = FakeList(marked(12, setOf(1, 10)), window = 4, onAct = remove).apply {
            offset = 8
            axis = null
        }
        assertEquals(3 to 2, run(unknown, RowEffect.REMOVE, "Delete", "marked").let { it.rewound to it.handled.size })
        val sideways = FakeList(marked(12, setOf(1, 10)), window = 4, onAct = remove).apply {
            offset = 8
            axis = ScrollAxis.HORIZONTAL
        }
        assertEquals(0 to 1, run(sideways, RowEffect.REMOVE, "Delete", "marked").let { it.rewound to it.handled.size })

        // A loop that goes on from the rows that show leaves the rows above it alone.
        val here = FakeList(marked(12, setOf(1, 10)), window = 4, onAct = remove).apply { offset = 8 }
        val continued = ListLoop(LoopSpec(RowEffect.REMOVE, "Delete", "marked", null, null, LoopStart.HERE), here).run()
        assertEquals(0 to 1, continued.rewound to continued.handled.size)
        val read = FakeList(marked(12, emptySet()), window = 4, onAct = remove).apply { offset = 8 }
        assertEquals(0, run(read, RowEffect.READ, null, null).rewound)
    }

    // A77, finding 1: after a removal an equal row can slide into view, so the visible rows look as before. A destructive loop
    // never deletes again on that guess, with or without the list's count, which another item may have lowered (A79): it
    // stops ambiguous after one delete.
    @Test
    fun aRemovalThatAnEqualRowReplacesIsNeverRepeatedOnAGuess() = runTest {
        fun milk() = MutableList(3) { Item("Milk", "marked") }
        val uncounted = FakeList(milk(), window = 2, onAct = remove)

        val stopped = run(uncounted, RowEffect.REMOVE, "Delete", "marked", count = 1)

        assertEquals(1, uncounted.acted.size)
        assertEquals(LoopStop.AMBIGUOUS to 0, stopped.stop to stopped.handled.size)

        val counted = FakeList(milk(), window = 2, onAct = remove).apply { this.counted = true }
        val record = run(counted, RowEffect.REMOVE, "Delete", "marked", count = 2)
        assertEquals(1, counted.acted.size)
        assertEquals(LoopStop.AMBIGUOUS to 0, record.stop to record.handled.size)
        assertEquals(2, counted.items.size)
    }

    // A77, finding 2: an opened place remembers the row that it showed. A list that puts a new row at its top after a return,
    // or that swaps two rows, shows another row at an opened place, and the loop stops instead of opening a row twice.
    @Test
    fun aListWhoseOrderChangesAfterAnOpeningStopsInsteadOfOpeningARowTwice() = runTest {
        fun recipes() = listOf("Soup", "Pie", "Salad", "Stew").map { Item(it, "card") }.toMutableList()
        var added = false
        val shifted = FakeList(recipes(), onAct = {}, after = {
            if (!added) items.add(0, Item("Bread", "card")).also { added = true }
        }).apply { placed = true }

        val shift = run(shifted, RowEffect.OPEN_AND_RETURN, null, null)

        assertEquals(LoopStop.AMBIGUOUS to 1, shift.stop to shifted.acted.size)

        val swapped = FakeList(recipes(), onAct = {}, after = { items.add(0, items.removeAt(1)) }).apply { placed = true }
        val swap = run(swapped, RowEffect.OPEN_AND_RETURN, null, null)
        assertEquals(swapped.acted.size, swapped.acted.map(System::identityHashCode).toSet().size)
        assertEquals(LoopStop.AMBIGUOUS to 1, swap.stop to swapped.acted.size)
    }

    // A77, finding 3: equal pages that follow each other show no movement by their texts. Without positions the rewind
    // stops rather than take a page in the middle for the top and claim the list's end; with positions it reaches the top
    // and the matching row above.
    @Test
    fun equalPagesStopARewindThatCannotShowItsMovement() = runTest {
        fun milk() = MutableList(9) { if (it == 0) Item("Bread", "marked") else Item("Milk", "plain") }
        val unpositioned = FakeList(milk(), window = 2, onAct = remove).apply { offset = 7 }

        val stopped = run(unpositioned, RowEffect.REMOVE, "Delete", "marked")

        assertEquals(LoopStop.NO_PROGRESS to false, stopped.stop to stopped.listEnd)
        assertEquals(0, unpositioned.acted.size)

        val positioned = FakeList(milk(), window = 2, onAct = remove).apply {
            offset = 7
            this.positioned = true
        }
        val record = run(positioned, RowEffect.REMOVE, "Delete", "marked")
        assertEquals(LoopStop.LIST_END to 1, record.stop to record.handled.size)
        assertEquals(7, record.rewound)
    }

    // A77, finding 4: without places, an opened row counts as done only on the page that it was opened on, unchanged since.
    // An equal row met alone on a later page may be another item, and the loop stops instead of passing it by.
    @Test
    fun anEqualRowMetAgainAfterAScrollWithoutPlacesStopsTheLoop() = runTest {
        val items = listOf("Milk", "Soup", "Pie", "Salad", "Stew", "Milk", "Bread").map { Item(it, "card") }.toMutableList()
        val list = FakeList(items, window = 3, onAct = {})

        val record = run(list, RowEffect.OPEN_AND_RETURN, null, "Milk")

        assertEquals(LoopStop.AMBIGUOUS to 1, record.stop to list.acted.size)
        assertFalse(record.listEnd)
    }

    // A77, Part B: a list that shows its end by its own report, offering no scroll on, ends the loop without a scroll that
    // could only show nothing new.
    @Test
    fun aListThatShowsItsEndNeedsNoFurtherScroll() = runTest {
        val list = FakeList(MutableList(20) { Item("Item $it") }, onAct = remove)

        val record = run(list, RowEffect.READ, null, null)

        assertEquals(LoopStop.LIST_END to true, record.stop to record.listEnd)
        assertEquals(2, list.scrolls)
    }

    // A78: a list whose count lags behind its rows reports the same count after a delete, and an equal row slides into the
    // removed row's place, so the rows look as before. The delete is never tapped again: one tap, and the loop stops as
    // ambiguous, under the count of one that it was asked for.
    @Test
    fun aStaleCountAfterADeleteNeverLeadsToASecondDelete() = runTest {
        val list = FakeList(MutableList(3) { Item("Milk", "marked") }, window = 2, onAct = remove).apply { staleCount = 3 }

        val record = run(list, RowEffect.REMOVE, "Delete", "marked", count = 1)

        assertEquals(1, list.acted.size)
        assertEquals(2, list.items.size)
        assertEquals(LoopStop.AMBIGUOUS to 0, record.stop to record.handled.size)
    }

    // A78: a list that shows all of its rows and adds an equal row after a delete, as an app that loads more rows does, looks as
    // before; the loop deletes once and stops rather than take the equal row for the one that it deleted.
    @Test
    fun aListReplenishedByAnEqualRowIsDeletedFromOnce() = runTest {
        val list = FakeList(mutableListOf(Item("Milk", "marked"), Item("Bread", "plain")), onAct = {
            items.remove(it)
            items += Item("Milk", "marked")
        })

        val record = run(list, RowEffect.REMOVE, "Delete", "marked", count = 1)

        assertEquals(1, list.acted.size)
        assertEquals(LoopStop.AMBIGUOUS to 0, record.stop to record.handled.size)
    }

    // A78: a list that does not scroll inside a parent that does shows neither all of its rows nor its end. A read scrolls on
    // to the end that the parent reports, and a removal that an equal row replaces deletes once.
    @Test
    fun aListInsideAScrollingParentShowsNeitherItsEndNorAllItsRows() = runTest {
        val read = FakeList(MutableList(20) { Item("Item $it") }, onAct = remove).apply { inScrollingParent = true }

        val record = run(read, RowEffect.READ, null, null)

        assertEquals(LoopStop.LIST_END to true, record.stop to record.listEnd)
        assertEquals(2, read.scrolls)

        val removal = FakeList(MutableList(3) { Item("Milk", "marked") }, window = 2, onAct = remove).apply { inScrollingParent = true }
        val removed = run(removal, RowEffect.REMOVE, "Delete", "marked", count = 1)
        assertEquals(1, removal.acted.size)
        assertEquals(LoopStop.AMBIGUOUS to 0, removed.stop to removed.handled.size)
    }

    // A78: whether an action deletes comes from its control, as the safety check rates it, never from the declared effect. A
    // delete declared as an edit, a state or an opening is refused before it runs.
    @Test
    fun aDeletingControlDeclaredAsAnotherEffectIsRefusedBeforeItRuns() = runTest {
        for (effect in listOf(RowEffect.EDIT, RowEffect.STATE, RowEffect.OPEN_AND_RETURN)) {
            val list = FakeList(marked(4, setOf(1, 2)), onAct = remove)

            val record = run(list, effect, "Delete", "marked")

            assertEquals(effect.wire, 0, list.acted.size)
            assertEquals(effect.wire, LoopStop.REFUSED, record.stop)
        }
    }

    // A79, finding 3: a count that drops because another item left the list, as a sync removes one, proves no removal of the
    // acted row. The row that its delete did not remove is never tapped again, also under a count of two.
    @Test
    fun aCountThatDropsForAnotherItemProvesNoRemoval() = runTest {
        val list = FakeList(marked(12, setOf(0, 1)), window = 4, onAct = { items.removeAt(items.lastIndex) }).apply { counted = true }

        val record = run(list, RowEffect.REMOVE, "Delete", "marked", count = 2)

        assertEquals(1, list.acted.size)
        assertEquals(LoopStop.AMBIGUOUS to 0, record.stop to record.handled.size)
    }

    // A79, finding 3: a row that scrolls out of view after its delete left the screen, not the list. Only rows that shift by
    // exactly one row into its place while the list stays where it was prove the removal, so the loop stops after one tap.
    @Test
    fun aRowThatScrollsOutOfViewProvesNoRemoval() = runTest {
        val list = FakeList(marked(10, setOf(0, 2)), window = 4, onAct = { offset += 1 })

        val record = run(list, RowEffect.REMOVE, "Delete", "marked", count = 2)

        assertEquals(1, list.acted.size)
        assertEquals(LoopStop.AMBIGUOUS to 0, record.stop to record.handled.size)
    }

    // A78: a list whose count says that more items exist than the positions of its rows reach does not show its end, whatever
    // its scroll actions say; a read scrolls on instead of ending there.
    @Test
    fun anEndThatTheListsCountContradictsIsNotTheEnd() = runTest {
        val list = FakeList(MutableList(6) { Item("Item $it") }, onAct = remove).apply {
            positioned = true
            staleCount = 9
        }

        val record = run(list, RowEffect.READ, null, null)

        assertEquals(1, list.scrolls)
        assertEquals(LoopStop.NO_PROGRESS to false, record.stop to record.listEnd)
    }
}
