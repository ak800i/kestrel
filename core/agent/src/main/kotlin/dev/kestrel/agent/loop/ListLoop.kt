package dev.kestrel.agent.loop

import dev.kestrel.commands.text.Normalizer
import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.ScrollAxis

/**
 * What one operation of `repeat` does to the row that it acts on (plan 9B, Task 15, I11 and R2-6): the row leaves the list
 * ([REMOVE]), a state of the row changes, such as checked or starred ([STATE]), a text of the row changes ([EDIT]), or
 * nothing in the row changes because the action opens something and the loop comes back ([OPEN_AND_RETURN]).
 */
enum class RowEffect(val wire: String) {
    READ("read"),
    REMOVE("remove"),
    STATE("state"),
    EDIT("edit"),
    OPEN_AND_RETURN("open-and-return"),
}

/**
 * Where a loop that acts on rows begins (plan 9B, A76): at the list's top ([TOP]), so that it covers the whole list, or at the
 * rows that show ([HERE]), as to go on after a loop that stopped at its count or a bound. A read always begins where it shows.
 */
enum class LoopStart(val wire: String) {
    TOP("top"),
    HERE("here"),
}

/** Why a loop stopped, by its fixed word in the loop's record. */
enum class LoopStop(val wire: String) {
    COUNT("count"),
    STOP_TEXT("stop-text"),
    LIST_END("list-end"),
    NO_PROGRESS("no-progress"),
    AMBIGUOUS("ambiguous"),
    BOUND("bound"),
    CANCELLED("cancelled"),
    PAUSED("paused"),
    STEERING("new input arrived"),
    REFUSED("refused"),
    LIST_GONE("list-gone"),
}

/** One row of a list as the loop reads it: its element's index, its [key] ([RowKey]), its control and its state. */
data class LoopRow(val index: Int, val key: String?, val control: Int?, val checked: Boolean?, val texts: List<String>) {
    override fun toString(): String = "LoopRow(index=$index, key=${key != null}, control=$control, checked=$checked)"
}

/**
 * The identity of an item (plan 9B, Task 15, I11 and R2-6): the row's own texts and content descriptions that the
 * operation does not change, folded, without the control's label and without positions. A [RowEffect.STATE] operation
 * leaves out the state's own indicator (a checkable element's text and its state description); an [RowEffect.EDIT]
 * leaves out the control that it edits. Null when no text is left: the row's identity cannot be established.
 */
object RowKey {
    fun of(snapshot: ScreenSnapshot, row: Int, effect: RowEffect, control: Int?): String? {
        val elements = snapshot.elements
        val parts = (listOf(row) + ListRows.descendants(snapshot, row)).filter { index ->
            val element = elements[index]
            index != control && !(effect == RowEffect.EDIT && control != null && control in ScreenTree.ancestors(snapshot, index))
        }.flatMap { index ->
            val element = elements[index]
            val stateful = effect == RowEffect.STATE && element.checkable
            listOfNotNull(element.text.takeIf { !stateful }, element.contentDescription)
        }.map(Normalizer::normalize).filter { it.isNotBlank() }.distinct()
        return parts.joinToString(" | ").takeIf { it.isNotEmpty() }
    }
}

/** The rows of a list: the visible elements whose parent is the list, in reading order. */
object ListRows {
    fun of(snapshot: ScreenSnapshot, list: Int, effect: RowEffect, control: String?): List<LoopRow> {
        val elements = snapshot.elements
        val bounds = elements[list].bounds
        return elements.indices.filter { elements[it].parent == list && bounds.intersect(elements[it].bounds) != null }
            .sortedWith(compareBy({ elements[it].bounds.top }, { elements[it].bounds.left }))
            .map { row ->
                val inside = listOf(row) + descendants(snapshot, row)
                val acted = if (effect == RowEffect.READ) null else control(snapshot, inside, control)
                val state = inside.firstOrNull { elements[it].checkable }?.let { elements[it].checked }
                val texts = inside.flatMap { listOfNotNull(elements[it].text, elements[it].contentDescription) }
                LoopRow(row, RowKey.of(snapshot, row, effect, acted), acted, state, texts)
            }
    }

    /** Every element inside [row], at any depth. */
    fun descendants(snapshot: ScreenSnapshot, row: Int): List<Int> =
        snapshot.elements.indices.filter { it != row && row in ScreenTree.ancestors(snapshot, it) }

    /**
     * The list whose rows a loop on [list] of [snapshot] works on (plan 9B, A85): [list] itself, unless it is a scrolling
     * container that is no list view itself, such as a coordinator layout, around exactly one list in its window that scrolls
     * itself up and down; then that inner list, whose rows are the items. The container's own scroll range is not the list's:
     * a read of the container ended where the container offered no scroll on, while the list inside it went on.
     */
    fun rowsList(snapshot: ScreenSnapshot, list: Int): Int {
        val element = snapshot.elements[list]
        if (isListView(element)) return list
        return descendants(snapshot, list).filter { index ->
            val inner = snapshot.elements[index]
            inner.windowId == element.windowId && isListView(inner) && scrolls(inner) && inner.scrollAxis != ScrollAxis.HORIZONTAL
        }.singleOrNull() ?: list
    }

    private fun isListView(element: ScreenElement): Boolean = element.className?.let { "RecyclerView" in it || "ListView" in it } == true

    // The control within a row: the element whose own label is [label], or with none the row itself or its first
    // clickable element.
    private fun control(snapshot: ScreenSnapshot, inside: List<Int>, label: String?): Int? {
        val elements = snapshot.elements
        if (label != null) {
            val wanted = Normalizer.normalize(label)
            return inside.firstOrNull { index -> listOfNotNull(elements[index].label, elements[index].contentDescription).any { Normalizer.normalize(it) == wanted } }
        }
        return inside.firstOrNull { elements[it].clickable || elements[it].longClickable }
    }

    /**
     * Whether [list] can scroll back towards its top: it offers a scroll up, or a backward scroll and no horizontal axis, as a
     * list that gives no axis does, such as a recipe list that offered its backward scroll only once it was scrolled down.
     */
    fun canScrollUp(list: ScreenElement): Boolean =
        ElementAction.SCROLL_UP in list.actions || (list.scrollAxis != ScrollAxis.HORIZONTAL && ElementAction.SCROLL_BACKWARD in list.actions)

    /** Whether [list] can scroll on towards its end, by the same rule as [canScrollUp]. */
    fun canScrollDown(list: ScreenElement): Boolean =
        ElementAction.SCROLL_DOWN in list.actions || (list.scrollAxis != ScrollAxis.HORIZONTAL && ElementAction.SCROLL_FORWARD in list.actions)

    /**
     * Whether the list [list] of [snapshot] shows its end, so that a scroll could only show nothing new (plan 9B, A78). The list
     * decides only with the scrolling container around it: the list offers no scroll on, while it offers one back or does not
     * scroll at all, and no ancestor in its window that scrolls up and down offers a scroll on or scrolls without saying
     * which way, as a scroll's own target resolves to the nearest one that can. A list that does not scroll itself must show
     * each of its rows inside its window's bounds. An end that the list's own count contradicts ([contradicted]) is no end.
     */
    fun showsEnd(snapshot: ScreenSnapshot, list: Int): Boolean {
        val element = snapshot.elements[list]
        if (canScrollDown(element) || (scrolls(element) && !canScrollUp(element))) return false
        val containers = ScreenTree.ancestors(snapshot, list).map { snapshot.elements[it] }
            .filter { it.windowId == element.windowId && it.scrollAxis != ScrollAxis.HORIZONTAL }
        if (containers.any { canScrollDown(it) || (scrolls(it) && !canScrollUp(it)) }) return false
        if (!scrolls(element) && !rowsInsideWindow(snapshot, list)) return false
        return !contradicted(snapshot, list)
    }

    /**
     * Whether the list [list] of [snapshot] shows its top, by the same rule as [showsEnd] towards the other edge (plan 9B, A79):
     * the list offers no scroll back, while it offers one on or does not scroll at all; no ancestor in its window that scrolls
     * up and down offers a scroll back or scrolls without saying which way; and a list that does not scroll itself shows each
     * of its rows inside its window's bounds.
     */
    fun showsTop(snapshot: ScreenSnapshot, list: Int): Boolean {
        val element = snapshot.elements[list]
        if (canScrollUp(element) || (scrolls(element) && !canScrollDown(element))) return false
        val containers = ScreenTree.ancestors(snapshot, list).map { snapshot.elements[it] }
            .filter { it.windowId == element.windowId && it.scrollAxis != ScrollAxis.HORIZONTAL }
        if (containers.any { canScrollUp(it) || (scrolls(it) && !canScrollDown(it)) }) return false
        return scrolls(element) || rowsInsideWindow(snapshot, list)
    }

    /**
     * Whether the list's own collection info contradicts an end on [snapshot] (plan 9B, A78): it counts more items than the
     * positions of its rows reach, or, for a list that does not scroll and gives no positions, than it shows rows.
     */
    fun contradicted(snapshot: ScreenSnapshot, list: Int): Boolean {
        val element = snapshot.elements[list]
        val count = element.listCount?.takeIf { it > 0 } ?: return false
        val rows = of(snapshot, list, RowEffect.READ, null)
        val reached = rows.mapNotNull { snapshot.elements[it.index].listRow }.maxOrNull()?.plus(1) ?: rows.size.takeIf { !scrolls(element) } ?: return false
        return reached < count
    }

    private fun rowsInsideWindow(snapshot: ScreenSnapshot, list: Int): Boolean {
        val window = snapshot.windows.firstOrNull { it.id == snapshot.elements[list].windowId }?.bounds ?: return false
        return of(snapshot, list, RowEffect.READ, null).all { window.contains(snapshot.elements[it.index].bounds) }
    }

    private fun scrolls(list: ScreenElement): Boolean = list.scrollable || list.actions.any { it in SCROLLS }

    private val SCROLLS = setOf(
        ElementAction.SCROLL_FORWARD, ElementAction.SCROLL_BACKWARD, ElementAction.SCROLL_UP, ElementAction.SCROLL_DOWN,
        ElementAction.SCROLL_LEFT, ElementAction.SCROLL_RIGHT,
    )

    /** Whether [element] is a list that the loop can read: it scrolls or holds rows. */
    fun isList(element: ScreenElement): Boolean = element.scrollable || isListView(element)
}

/** What the loop asked for: its operation's [effect], the [match] that a row must hold (every row when null), and its bounds. */
data class LoopSpec(
    val effect: RowEffect,
    val control: String?,
    val match: String?,
    val count: Int?,
    val stopText: String?,
    val start: LoopStart = LoopStart.TOP,
    val maxActions: Int = MAX_ACTIONS,
    val maxMillis: Long = MAX_MILLIS,
) {
    override fun toString(): String = "LoopSpec(effect=$effect, control=${control != null}, match=${match != null}, count=$count, stop=${stopText != null}, start=$start)"

    /** Whether [row] is one that the loop acts on: it holds the match as whole words, or every row when there is none. */
    fun matches(row: LoopRow): Boolean = match == null || row.texts.any { holdsWords(it, match) }

    companion object {
        /** Whether [text] holds [part], both folded as the safety check reads a screen's text. */
        fun holds(text: String, part: String): Boolean = Normalizer.normalize(text).contains(Normalizer.normalize(part))

        /**
         * Whether [text] holds the words of [part] whole and in a row, both folded as the safety check reads a screen's text,
         * so that a match "Ana" never finds "Diana".
         */
        fun holdsWords(text: String, part: String): Boolean {
            val wanted = Normalizer.words(part).takeIf { it.isNotEmpty() } ?: return false
            val words = Normalizer.words(text)
            return (0..words.size - wanted.size).any { start -> wanted.indices.all { words[start + it] == wanted[it] } }
        }

        /** At most this many actions per call (I11). */
        const val MAX_ACTIONS = 100

        /** At most this much working time per call (I11). */
        const val MAX_MILLIS = 10 * 60 * 1000L

        /** The loop stops after this many actions without a handled item. */
        const val WITHOUT_PROGRESS = 8

        /** A handled item without an identity, which a count proved (R2-6). */
        const val UNKEYED = "(a row without text)"
    }
}

/**
 * The row that one action of a loop is for (plan 9B, A79): the [row] that the loop chose on its screen, by its key and texts,
 * under the loop's [spec], and what the safety check rated its action to delete there ([deletion]). A list's rows share the
 * view IDs and labels of their controls, so a control found again by its key can belong to another row once the list
 * changed, and a selection that the app made since can turn a row's delete into a delete of the selection; the action needs
 * its control to belong to that row still, and the same rating for the row that holds it now.
 */
class RowTarget(private val spec: LoopSpec, val row: LoopRow, val deletion: Deletion) {
    /**
     * The row of [list] on [snapshot] whose control is the element with [controlKey], while it has the chosen row's key and
     * texts and matches the loop's match; else null.
     */
    fun heldBy(snapshot: ScreenSnapshot, list: Int, controlKey: String): LoopRow? {
        val control = snapshot.elements.indexOfFirst { it.key == controlKey }.takeIf { it >= 0 } ?: return null
        val now = ListRows.of(snapshot, list, spec.effect, spec.control).firstOrNull { it.control == control } ?: return null
        return now.takeIf { it.key == row.key && it.texts == row.texts && spec.matches(it) }
    }

    override fun toString(): String = "RowTarget(row=$row, deletion=$deletion)"
}

/** What a delete of a loop's action would remove, by the safety check's scope of the delete (plan 9B, A79). */
enum class Deletion {
    /** The action deletes nothing. */
    NONE,

    /** It deletes the one row that holds its control. */
    ROW,

    /** It deletes something else: a selection of rows, the open item, or what Kestrel cannot tell. */
    OTHER,
}

/**
 * How the loop reaches the screen (plan 9B, Task 15): the newest snapshot and the list's index in it, one action on a row's
 * control that the safety check decides ([act], false when it refused or stopped it), a scroll of the list (null when it
 * moved, otherwise the stop reason), Back, and the checks between two actions.
 */
interface LoopScreen {
    suspend fun read(): ScreenSnapshot?

    fun list(snapshot: ScreenSnapshot): Int?

    /** One action on the control of [target]'s row, which must still belong to that row when it runs (plan 9B, A79). */
    suspend fun act(snapshot: ScreenSnapshot, target: RowTarget): Acted

    /**
     * What an action on [control], inside the row [row] of the loop's list, deletes, as the safety check rates it from the
     * control and its screen, the rating that also asks the owner to confirm a delete; never from the effect that the call
     * declared (plan 9B, A78), and with the delete's scope (A79).
     */
    fun deletion(snapshot: ScreenSnapshot, control: Int, row: Int): Deletion

    suspend fun scroll(snapshot: ScreenSnapshot, list: Int): LoopStop?

    /** The loop ends on [snapshot], which shows the end of [list] by the list's own report, without another scroll. */
    suspend fun ended(snapshot: ScreenSnapshot, list: Int) = Unit

    val moved: Boolean get() = false

    /**
     * One scroll of [list] towards its top, before the loop acts on rows: null when the list moved, [LoopStop.LIST_END] when
     * it did not, or another stop.
     */
    suspend fun scrollUp(snapshot: ScreenSnapshot, list: Int): LoopStop? = LoopStop.LIST_END

    /**
     * Where each row of [list] on [snapshot] lies in the list, in the order of [ListRows.of], so that equal rows that an
     * operation leaves unchanged stay apart ([RowPlaces]); null when Kestrel cannot place them.
     */
    fun places(snapshot: ScreenSnapshot, list: Int): List<Int>? = null

    suspend fun back()

    suspend fun interrupted(): LoopStop?

    fun stepsLeft(): Int

    fun elapsedMillis(): Long

    /** What an action did: it ran, or the safety check or a pause stopped it ([stop]). */
    data class Acted(val ran: Boolean, val stop: LoopStop? = null)
}

/**
 * The loop's record: the handled items by their keys, the stop's reason, whether the list's end was reached, the actions, and
 * how many of them scrolled the list up to its top before the loop acted on rows ([rewound]).
 */
data class LoopRecord(val handled: List<String>, val stop: LoopStop, val listEnd: Boolean, val actions: Int, val detail: String? = null, val rewound: Int = 0) {
    override fun toString(): String = "LoopRecord(handled=${handled.size}, stop=$stop, listEnd=$listEnd, actions=$actions, rewound=$rewound)"
}

/**
 * What a loop that acts on rows knows of the rows that it did (plan 9B, A77): the keys that an operation made or did, the
 * places of the opened rows with the key that each showed, the keys opened on the page that shows while it shows unchanged,
 * and the state that a state operation sets. A call that goes on from the rows that show takes it over from the call right
 * before it on the same list ([LoopStart.HERE]); every other call starts with none.
 */
class LoopMemory {
    // The keys that an operation made or did: an edited row's new key, a key whose rows now show the new state, an opened key.
    internal val doneKeys = mutableMapOf<String, Int>()

    // The places in the list of the rows that were opened, each with the key that it showed then ([LoopScreen.places]).
    internal val opened = mutableMapOf<Int, String>()

    // For rows without places: the keys opened on the page that shows, which hold only while that page shows unchanged.
    internal val openedHere = mutableMapOf<String, Int>()
    internal var page: List<String?>? = null
    internal var target: Boolean? = null

    override fun toString(): String = "LoopMemory(done=${doneKeys.size}, opened=${opened.size}, openedHere=${openedHere.size})"
}

/**
 * `repeat`'s loop over list items (plan 9B, Task 15; Coati 3.4): from the list's top, unless it only reads or goes on from the
 * rows that show ([rewind]), it finds the control in the first matching unhandled row, acts, and records the item only when
 * the list read again shows the operation's effect, matched by keys, never by positions ([reconcile]); it scrolls when no
 * unhandled match is visible, and stops at the count, the stop text, the list's end, after [LoopSpec.WITHOUT_PROGRESS]
 * actions without a handled item, when the change cannot be attributed to one item ([LoopStop.AMBIGUOUS]), at its bounds or
 * the task's step budget, and at once on a cancel or a pause. Two visible rows with the same key are never told apart by
 * their order on the screen: a [RowEffect.REMOVE] treats them as one key with a count, a [RowEffect.STATE] or
 * [RowEffect.EDIT] tells them apart by what the operation did to them, and an [RowEffect.OPEN_AND_RETURN], which changes no
 * row, by their places in the list ([LoopScreen.places]) together with the keys that those places showed. Each row gets at
 * most one removal's tap: unless the rows read again prove that the acted row left its place ([RowRemoval]), the loop stops as
 * ambiguous rather than tap again, and a control that deletes ([LoopScreen.deletion]) runs only under [RowEffect.REMOVE] and
 * only on its own row.
 */
class ListLoop(private val spec: LoopSpec, private val screen: LoopScreen, private val memory: LoopMemory = LoopMemory()) {
    private val handled = mutableListOf<String>()
    private var actions = 0
    private var rewound = 0
    private var withoutProgress = 0

    suspend fun run(): LoopRecord {
        val started = screen.elapsedMillis()
        var listEnd = false
        if (spec.effect != RowEffect.READ && spec.start == LoopStart.TOP) rewind(started)?.let { return it }
        while (true) {
            screen.interrupted()?.let { return record(it, listEnd) }
            if (spec.count != null && handled.size >= spec.count) return record(LoopStop.COUNT, listEnd)
            if (actions >= spec.maxActions || screen.elapsedMillis() - started >= spec.maxMillis) return record(LoopStop.BOUND, listEnd)
            if (screen.stepsLeft() <= 0) return record(LoopStop.BOUND, listEnd)
            val before = screen.read() ?: return record(LoopStop.LIST_GONE, listEnd)
            val list = screen.list(before) ?: return record(LoopStop.LIST_GONE, listEnd)
            val rows = ListRows.of(before, list, spec.effect, spec.control)
            if (spec.stopText != null && rows.any { row -> row.texts.any { LoopSpec.holds(it, spec.stopText) } }) return record(LoopStop.STOP_TEXT, listEnd)
            // An opened row comes back unchanged, so its place in the list tells it from an equal row.
            val places = if (spec.effect == RowEffect.OPEN_AND_RETURN) screen.places(before, list)?.takeIf { it.size == rows.size } else null
            if (spec.effect == RowEffect.OPEN_AND_RETURN) {
                // A place that was opened and now shows another row means that the list's order changed, so no place names its item.
                if (places != null && rows.indices.any { memory.opened[places[it]]?.let { key -> key != rows[it].key } == true }) {
                    return record(LoopStop.AMBIGUOUS, listEnd, REORDERED)
                }
                val shown = rows.map { it.key }
                if (shown != memory.page) {
                    memory.openedHere.clear()
                    memory.page = shown
                }
            }
            // A read acts on no row, so no row is a candidate and none needs an identity, not even one that shows no text.
            val candidates = if (spec.effect == RowEffect.READ) emptyList() else rows.indices.filter { matches(rows[it]) && !done(rows[it], rows, places?.get(it)) }
            val at = candidates.firstOrNull()
            if (at == null) {
                // A list that shows its end needs no scroll, which could only show nothing new.
                if (ListRows.showsEnd(before, list)) {
                    screen.ended(before, list)
                    return record(LoopStop.LIST_END, listEnd = true)
                }
                actions++
                memory.page = null
                screen.scroll(before, list)?.let { stop ->
                    // A scroll that moved nothing is the list's end only when the list's own count does not say that more items exist.
                    if (stop == LoopStop.LIST_END && ListRows.contradicted(before, list)) return record(LoopStop.NO_PROGRESS, listEnd, COUNT_BEYOND)
                    return record(stop, listEnd = stop == LoopStop.LIST_END)
                }
                if (spec.effect == RowEffect.READ && spec.count != null && actions >= spec.count) return record(LoopStop.COUNT, listEnd)
                val after = screen.read() ?: return record(LoopStop.LIST_GONE, listEnd)
                if (screen.list(after) == null) return record(LoopStop.LIST_GONE, listEnd)
                if (!screen.moved && keys(after) == keys(before)) return record(LoopStop.NO_PROGRESS, listEnd)
                listEnd = false
                continue
            }
            val next = rows[at]
            val place = places?.get(at)
            val key = next.key
            // Without an identity only an effect that a count proves may go on (R2-6); an edit or an opened row may not.
            if (key == null && spec.effect != RowEffect.REMOVE && spec.effect != RowEffect.STATE) {
                return record(LoopStop.AMBIGUOUS, listEnd, "a matching row has no text that identifies it")
            }
            // Without its place, a row equal to one that was opened, and not opened on this unchanged page, may be that row.
            if (key != null && spec.effect == RowEffect.OPEN_AND_RETURN && place == null && (memory.doneKeys[key] ?: 0) > 0) {
                return record(LoopStop.AMBIGUOUS, listEnd, UNPLACED)
            }
            val control = next.control ?: return record(LoopStop.AMBIGUOUS, listEnd, "a matching row has no control to act on")
            // Only a removal may delete, so a deleting control under another effect is refused before it runs (A78), and a delete
            // acts on its own row only, never on a selection of rows or on what Kestrel cannot tell (A79).
            val deletion = screen.deletion(before, control, next.index)
            when (deletion) {
                Deletion.NONE -> Unit
                Deletion.ROW -> if (spec.effect != RowEffect.REMOVE) return record(LoopStop.REFUSED, listEnd, DELETES_UNDECLARED)
                Deletion.OTHER -> return record(LoopStop.REFUSED, listEnd, if (spec.effect != RowEffect.REMOVE) DELETES_UNDECLARED else NOT_ONE_ROW)
            }
            actions++
            val acted = screen.act(before, RowTarget(spec, next, deletion))
            if (!acted.ran) return record(acted.stop ?: LoopStop.REFUSED, listEnd)
            var after = screen.read() ?: return record(LoopStop.LIST_GONE, listEnd)
            if (spec.effect == RowEffect.OPEN_AND_RETURN && screen.list(after) == null) {
                screen.back()
                after = screen.read() ?: return record(LoopStop.LIST_GONE, listEnd)
            }
            when (val reconciled = if (key == null) proven(before, after, next) else reconcile(before, after, key, next)) {
                Reconciled.Handled -> {
                    handled += key ?: LoopSpec.UNKEYED
                    if (spec.effect == RowEffect.OPEN_AND_RETURN && key != null) {
                        place?.let { memory.opened[it] = key }
                        memory.openedHere[key] = (memory.openedHere[key] ?: 0) + 1
                    }
                    withoutProgress = 0
                }
                Reconciled.None -> if (++withoutProgress >= LoopSpec.WITHOUT_PROGRESS) return record(LoopStop.NO_PROGRESS, listEnd)
                is Reconciled.Ambiguous -> return record(LoopStop.AMBIGUOUS, listEnd, reconciled.why)
            }
        }
    }

    private sealed interface Reconciled {
        data object Handled : Reconciled

        data object None : Reconciled

        data class Ambiguous(val why: String) : Reconciled
    }

    // A loop that acts on rows works on the whole list, so it first scrolls the list to its top while the list can scroll up:
    // a row above the screen that the call began on was otherwise never visited, while the record said that the list's end was
    // reached (plan 9B, A76). Each scroll must show that the list moved up, by rows with other texts or by the rows' positions;
    // the list's top shows once the list offers no scroll up. A list that still offers one after a scroll that nothing shows
    // to have moved, as when equal pages follow each other, leaves the top unknown, and the loop stops rather than claim the
    // whole list (A77). Null when the list's top shows, or else the loop's record.
    private suspend fun rewind(started: Long): LoopRecord? {
        while (true) {
            screen.interrupted()?.let { return record(it, false) }
            if (actions >= spec.maxActions || screen.elapsedMillis() - started >= spec.maxMillis || screen.stepsLeft() <= 0) return record(LoopStop.BOUND, false)
            val before = screen.read() ?: return record(LoopStop.LIST_GONE, false)
            val list = screen.list(before) ?: return record(LoopStop.LIST_GONE, false)
            if (!ListRows.canScrollUp(before.elements[list])) return null
            actions++
            when (val stop = screen.scrollUp(before, list)) {
                null, LoopStop.LIST_END -> Unit
                else -> return record(stop, false)
            }
            val after = screen.read() ?: return record(LoopStop.LIST_GONE, false)
            val now = screen.list(after) ?: return record(LoopStop.LIST_GONE, false)
            val rose = rose(before, list, after, now)
            if (rose) rewound++
            if (!ListRows.canScrollUp(after.elements[now])) return null
            if (!rose) return record(LoopStop.NO_PROGRESS, false, TOP_UNKNOWN)
        }
    }

    // Whether the list moved towards its top between [before] and [after]: other rows show, or its first row's position fell.
    private fun rose(before: ScreenSnapshot, list: Int, after: ScreenSnapshot, now: Int): Boolean {
        val was = ListRows.of(before, list, RowEffect.READ, null)
        val shown = ListRows.of(after, now, RowEffect.READ, null)
        if (was.map { it.key } != shown.map { it.key }) return true
        val from = was.firstOrNull()?.let { before.elements[it.index].listRow } ?: return false
        val to = shown.firstOrNull()?.let { after.elements[it.index].listRow } ?: return false
        return to < from
    }

    // The list read again after the action, matched by keys (R2-6).
    private fun reconcile(before: ScreenSnapshot, after: ScreenSnapshot, key: String, row: LoopRow): Reconciled {
        val list = screen.list(after) ?: return Reconciled.Ambiguous(UNATTRIBUTED)
        val listBefore = screen.list(before)!!
        val was = ListRows.of(before, listBefore, spec.effect, spec.control)
        val now = ListRows.of(after, list, spec.effect, spec.control)
        val wasCounts = was.mapNotNull { it.key }.groupingBy { it }.eachCount()
        val nowCounts = now.mapNotNull { it.key }.groupingBy { it }.eachCount()
        return when (spec.effect) {
            RowEffect.READ -> error("Reading scrolls without acting on a row")
            RowEffect.REMOVE -> removal(before, listBefore, was, after, list, now, row)
            RowEffect.STATE -> {
                val wasOn = was.filter { it.key == key }.map { it.checked }
                val nowOn = now.filter { it.key == key }.map { it.checked }
                val flipped = row.checked?.let { !it }
                if (flipped == null || wasOn.size != nowOn.size) return Reconciled.Ambiguous(UNATTRIBUTED)
                val gained = nowOn.count { it == flipped } - wasOn.count { it == flipped }
                val othersChanged = was.filter { it.key != key }.any { other -> now.filter { it.key == other.key }.none { it.checked == other.checked } }
                when {
                    gained == 1 && !othersChanged -> {
                        memory.target = flipped
                        memory.doneKeys[key] = (memory.doneKeys[key] ?: 0) + 1
                        Reconciled.Handled
                    }
                    gained == 0 && !othersChanged -> Reconciled.None
                    else -> Reconciled.Ambiguous(UNATTRIBUTED)
                }
            }
            RowEffect.EDIT -> {
                val dropped = (wasCounts[key] ?: 0) - (nowCounts[key] ?: 0)
                val made = nowCounts.filter { (other, count) -> count > (wasCounts[other] ?: 0) }
                when {
                    dropped == 1 && made.size == 1 && made.values.single() - (wasCounts[made.keys.single()] ?: 0) == 1 -> {
                        memory.doneKeys[made.keys.single()] = (memory.doneKeys[made.keys.single()] ?: 0) + 1
                        Reconciled.Handled
                    }
                    dropped == 0 && made.isEmpty() -> Reconciled.None
                    else -> Reconciled.Ambiguous(UNATTRIBUTED)
                }
            }
            RowEffect.OPEN_AND_RETURN -> if (now.mapNotNull { it.key }.toSet().containsAll(was.mapNotNull { it.key }.toSet())) {
                memory.doneKeys[key] = (memory.doneKeys[key] ?: 0) + 1
                Reconciled.Handled
            } else {
                Reconciled.Ambiguous(UNATTRIBUTED)
            }
        }
    }

    // Safe progress proved without an item's identity (R2-6): for a removal, the rows that prove its place left (A79); for a
    // state, the matching rows in the new state rose by exactly one and no other row's state changed.
    private fun proven(before: ScreenSnapshot, after: ScreenSnapshot, row: LoopRow): Reconciled {
        val list = screen.list(after) ?: return Reconciled.Ambiguous(UNATTRIBUTED)
        val listBefore = screen.list(before)!!
        val was = ListRows.of(before, listBefore, spec.effect, spec.control)
        val now = ListRows.of(after, list, spec.effect, spec.control)
        val othersWas = was.filterNot(::matches).map { it.key to it.checked }
        val othersNow = now.filterNot(::matches).map { it.key to it.checked }

        return when (spec.effect) {
            RowEffect.REMOVE -> removal(before, listBefore, was, after, list, now, row)
            RowEffect.STATE -> {
                val flipped = row.checked?.let { !it } ?: return Reconciled.Ambiguous(UNATTRIBUTED)
                when (now.filter(::matches).count { it.checked == flipped } - was.filter(::matches).count { it.checked == flipped }) {
                    1 -> if (othersWas == othersNow) Reconciled.Handled.also { memory.target = flipped } else Reconciled.Ambiguous(UNATTRIBUTED)
                    0 -> if (othersWas == othersNow) Reconciled.None else Reconciled.Ambiguous(UNATTRIBUTED)
                    else -> Reconciled.Ambiguous(UNATTRIBUTED)
                }
            }
            else -> Reconciled.Ambiguous(UNATTRIBUTED)
        }
    }

    // A removal counts only when the rows read again prove that the acted row left its place (A79, [RowRemoval]). It is never
    // tapped again, so anything else stops the loop: rows that look as before may hide an equal row that took the removed
    // row's place, and a count that dropped may have lost another item.
    private fun removal(before: ScreenSnapshot, listBefore: Int, was: List<LoopRow>, after: ScreenSnapshot, list: Int, now: List<LoopRow>, row: LoopRow): Reconciled =
        when (RowRemoval.of(before, listBefore, was, after, list, now, row.index)) {
            RowRemoval.Verdict.REMOVED -> Reconciled.Handled
            RowRemoval.Verdict.LOOKS_THE_SAME -> Reconciled.Ambiguous(REPLACED)
            RowRemoval.Verdict.UNPROVED -> Reconciled.Ambiguous(UNPROVED_REMOVAL)
        }

    // Whether a row with [row]'s key is done: a state row that shows the new state, an occurrence that an edit made, or an
    // opened row: by its [place] when Kestrel knows it, where the place must still show the key that was opened there, and
    // else only when it was opened on the page that shows, unchanged since.
    private fun done(row: LoopRow, rows: List<LoopRow>, place: Int?): Boolean {
        val key = row.key ?: return false
        return when (spec.effect) {
            RowEffect.READ -> error("A read has no candidates")
            RowEffect.REMOVE -> false
            RowEffect.STATE -> memory.target != null && row.checked == memory.target
            RowEffect.EDIT -> (memory.doneKeys[key] ?: 0) > 0 && rows.count { it.key == key } <= (memory.doneKeys[key] ?: 0)
            RowEffect.OPEN_AND_RETURN -> if (place != null) memory.opened[place] == key else (memory.openedHere[key] ?: 0) >= rows.count { it.key == key }
        }
    }

    private fun matches(row: LoopRow): Boolean = spec.matches(row)

    private fun keys(snapshot: ScreenSnapshot): List<String?> =
        screen.list(snapshot)?.let { list -> ListRows.of(snapshot, list, spec.effect, spec.control).map { it.key } }.orEmpty()

    private fun record(stop: LoopStop, listEnd: Boolean, detail: String? = null) = LoopRecord(handled.toList(), stop, listEnd, actions, detail, rewound)

    override fun toString(): String = "ListLoop(spec=$spec, handled=${handled.size}, actions=$actions)"

    companion object {
        const val UNATTRIBUTED = "the change after acting on a row cannot be attributed to one item"
        const val REPLACED = "the rows looked the same after the delete, so either nothing was removed or an equal row took the removed row's place; a delete is never tapped again"
        const val DELETES_UNDECLARED = "the control deletes, which only the effect remove may do"
        const val NOT_ONE_ROW = "the delete would act on more than its own row, such as the rows that the list has selected, or on what Kestrel cannot tell"
        const val UNPROVED_REMOVAL = "the rows after the delete do not prove that the acted row left the list: no rows moved into its place by one row while the list stayed where it was; a delete is never tapped again"
        const val COUNT_BEYOND = "the list did not move, but its count says that more items exist than its rows reach"
        const val REORDERED = "a row that was opened is no longer in its place, so the list's order changed"
        const val UNPLACED = "a row equal to one that was opened shows, and without its place in the list it cannot be told from that row"
        const val TOP_UNKNOWN = "scrolling up showed no movement while the list still offered to scroll up, so the list's top was not reached"
    }
}
