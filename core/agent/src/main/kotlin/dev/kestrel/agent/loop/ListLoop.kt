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

    /** Whether [element] is a list that the loop can read: it scrolls or holds rows. */
    fun isList(element: ScreenElement): Boolean = element.scrollable || element.className?.let { "RecyclerView" in it || "ListView" in it } == true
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

    companion object {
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
 * How the loop reaches the screen (plan 9B, Task 15): the newest snapshot and the list's index in it, one action on a row's
 * control that the safety check decides ([act], false when it refused or stopped it), a scroll of the list (null when it
 * moved, otherwise the stop reason), Back, and the checks between two actions.
 */
interface LoopScreen {
    suspend fun read(): ScreenSnapshot?

    fun list(snapshot: ScreenSnapshot): Int?

    suspend fun act(snapshot: ScreenSnapshot, control: Int): Acted

    suspend fun scroll(snapshot: ScreenSnapshot, list: Int): LoopStop?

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
 * `repeat`'s loop over list items (plan 9B, Task 15; Coati 3.4): from the list's top, unless it only reads ([rewind]), it finds the
 * control in the first matching unhandled row,
 * acts, and records the item only when the list read again shows the operation's effect, matched by keys, never by
 * positions ([reconcile]); it scrolls when no unhandled match is visible, and stops at the count, the stop text, the
 * list's end, after [LoopSpec.WITHOUT_PROGRESS] actions without a handled item, when the change cannot be attributed to
 * one item ([LoopStop.AMBIGUOUS]), at its bounds or the task's step budget, and at once on a cancel or a pause. Two
 * visible rows with the same key are never told apart by their order on the screen: a [RowEffect.REMOVE] treats them as
 * one key with a count, a [RowEffect.STATE] or [RowEffect.EDIT] tells them apart by what the operation did to them, and an
 * [RowEffect.OPEN_AND_RETURN], which changes no row, by their places in the list ([LoopScreen.places]).
 */
class ListLoop(private val spec: LoopSpec, private val screen: LoopScreen) {
    private val handled = mutableListOf<String>()

    // The keys that an operation made, which are done: an edited row's new key, or a key whose rows now show the new state.
    private val doneKeys = mutableMapOf<String, Int>()

    // The places in the list of the rows that were opened ([LoopScreen.places]).
    private val opened = mutableSetOf<Int>()
    private var target: Boolean? = null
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
            if (spec.stopText != null && rows.any { row -> row.texts.any { holds(it, spec.stopText) } }) return record(LoopStop.STOP_TEXT, listEnd)
            // An opened row comes back unchanged, so its place in the list tells it from an equal row.
            val places = if (spec.effect == RowEffect.OPEN_AND_RETURN) screen.places(before, list)?.takeIf { it.size == rows.size } else null
            // A read acts on no row, so no row is a candidate and none needs an identity, not even one that shows no text.
            val candidates = if (spec.effect == RowEffect.READ) emptyList() else rows.indices.filter { matches(rows[it]) && !done(rows[it], rows, places?.get(it)) }
            val at = candidates.firstOrNull()
            if (at == null) {
                actions++
                screen.scroll(before, list)?.let { return record(it, listEnd = it == LoopStop.LIST_END) }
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
            // Without their places, equal rows that an opening operation leaves unchanged cannot be told apart once one of them was handled.
            if (key != null && spec.effect == RowEffect.OPEN_AND_RETURN && place == null && (doneKeys[key] ?: 0) > 0) {
                return record(LoopStop.AMBIGUOUS, listEnd, "equal rows cannot be told apart after one of them was opened")
            }
            val control = next.control ?: return record(LoopStop.AMBIGUOUS, listEnd, "a matching row has no control to act on")
            actions++
            val acted = screen.act(before, control)
            if (!acted.ran) return record(acted.stop ?: LoopStop.REFUSED, listEnd)
            var after = screen.read() ?: return record(LoopStop.LIST_GONE, listEnd)
            if (spec.effect == RowEffect.OPEN_AND_RETURN && screen.list(after) == null) {
                screen.back()
                after = screen.read() ?: return record(LoopStop.LIST_GONE, listEnd)
            }
            val reconciled = if (key == null) proven(before, after, next) else reconcile(before, after, key, next)
            when (reconciled) {
                Reconciled.HANDLED -> {
                    handled += key ?: LoopSpec.UNKEYED
                    place?.let(opened::add)
                    withoutProgress = 0
                }
                Reconciled.NONE -> if (++withoutProgress >= LoopSpec.WITHOUT_PROGRESS) return record(LoopStop.NO_PROGRESS, listEnd)
                Reconciled.AMBIGUOUS -> return record(LoopStop.AMBIGUOUS, listEnd, "the change after acting on a row cannot be attributed to one item")
            }
        }
    }

    private enum class Reconciled { HANDLED, NONE, AMBIGUOUS }

    // A loop that acts on rows works on the whole list, so it first scrolls the list to its top while the list can scroll up:
    // a row above the screen that the call began on was otherwise never visited, while the record said that the list's end was
    // reached (plan 9B, A76). Null when the list's top shows, or else the loop's record.
    private suspend fun rewind(started: Long): LoopRecord? {
        while (true) {
            screen.interrupted()?.let { return record(it, false) }
            if (actions >= spec.maxActions || screen.elapsedMillis() - started >= spec.maxMillis || screen.stepsLeft() <= 0) return record(LoopStop.BOUND, false)
            val before = screen.read() ?: return record(LoopStop.LIST_GONE, false)
            val list = screen.list(before) ?: return record(LoopStop.LIST_GONE, false)
            if (!ListRows.canScrollUp(before.elements[list])) return null
            actions++
            when (val stop = screen.scrollUp(before, list)) {
                null -> Unit
                LoopStop.LIST_END -> return null
                else -> return record(stop, false)
            }
            val after = screen.read() ?: return record(LoopStop.LIST_GONE, false)
            if (keys(after) == keys(before)) return null
            rewound++
        }
    }

    // The list read again after the action, matched by keys (R2-6).
    private fun reconcile(before: ScreenSnapshot, after: ScreenSnapshot, key: String, row: LoopRow): Reconciled {
        val list = screen.list(after) ?: return Reconciled.AMBIGUOUS
        val was = ListRows.of(before, screen.list(before)!!, spec.effect, spec.control)
        val now = ListRows.of(after, list, spec.effect, spec.control)
        val wasCounts = was.mapNotNull { it.key }.groupingBy { it }.eachCount()
        val nowCounts = now.mapNotNull { it.key }.groupingBy { it }.eachCount()
        return when (spec.effect) {
            RowEffect.READ -> error("Reading scrolls without acting on a row")
            RowEffect.REMOVE -> {
                val dropped = (wasCounts[key] ?: 0) - (nowCounts[key] ?: 0)
                // Rows that moved in at the list's edge are no change; a row that left without being the acted one is.
                val othersLost = wasCounts.any { (other, count) -> other != key && (nowCounts[other] ?: 0) < count && !leftAtEdge(was, now, other) }
                when {
                    dropped == 1 && !othersLost -> Reconciled.HANDLED
                    dropped == 0 && !othersLost -> Reconciled.NONE
                    else -> Reconciled.AMBIGUOUS
                }
            }
            RowEffect.STATE -> {
                val wasOn = was.filter { it.key == key }.map { it.checked }
                val nowOn = now.filter { it.key == key }.map { it.checked }
                val flipped = row.checked?.let { !it }
                if (flipped == null || wasOn.size != nowOn.size) return Reconciled.AMBIGUOUS
                val gained = nowOn.count { it == flipped } - wasOn.count { it == flipped }
                val othersChanged = was.filter { it.key != key }.any { other -> now.filter { it.key == other.key }.none { it.checked == other.checked } }
                when {
                    gained == 1 && !othersChanged -> {
                        target = flipped
                        doneKeys[key] = (doneKeys[key] ?: 0) + 1
                        Reconciled.HANDLED
                    }
                    gained == 0 && !othersChanged -> Reconciled.NONE
                    else -> Reconciled.AMBIGUOUS
                }
            }
            RowEffect.EDIT -> {
                val dropped = (wasCounts[key] ?: 0) - (nowCounts[key] ?: 0)
                val made = nowCounts.filter { (other, count) -> count > (wasCounts[other] ?: 0) }
                when {
                    dropped == 1 && made.size == 1 && made.values.single() - (wasCounts[made.keys.single()] ?: 0) == 1 -> {
                        doneKeys[made.keys.single()] = (doneKeys[made.keys.single()] ?: 0) + 1
                        Reconciled.HANDLED
                    }
                    dropped == 0 && made.isEmpty() -> Reconciled.NONE
                    else -> Reconciled.AMBIGUOUS
                }
            }
            RowEffect.OPEN_AND_RETURN -> if (now.mapNotNull { it.key }.toSet().containsAll(was.mapNotNull { it.key }.toSet())) {
                doneKeys[key] = (doneKeys[key] ?: 0) + 1
                Reconciled.HANDLED
            } else {
                Reconciled.AMBIGUOUS
            }
        }
    }

    // Safe progress proved without an item's identity (R2-6): for a removal, the matching rows dropped by exactly one and no
    // other row changed; for a state, the matching rows in the new state rose by exactly one and no other row's state changed.
    private fun proven(before: ScreenSnapshot, after: ScreenSnapshot, row: LoopRow): Reconciled {
        val list = screen.list(after) ?: return Reconciled.AMBIGUOUS
        val was = ListRows.of(before, screen.list(before)!!, spec.effect, spec.control)
        val now = ListRows.of(after, list, spec.effect, spec.control)
        val othersWas = was.filterNot(::matches).map { it.key to it.checked }
        val othersNow = now.filterNot(::matches).map { it.key to it.checked }
        val othersSame = othersNow.containsAll(othersWas.filter { other -> other != othersWas.firstOrNull() && other != othersWas.lastOrNull() })
        return when (spec.effect) {
            RowEffect.REMOVE -> when (was.count(::matches) - now.count(::matches)) {
                1 -> if (othersSame) Reconciled.HANDLED else Reconciled.AMBIGUOUS
                0 -> if (othersSame) Reconciled.NONE else Reconciled.AMBIGUOUS
                else -> Reconciled.AMBIGUOUS
            }
            RowEffect.STATE -> {
                val flipped = row.checked?.let { !it } ?: return Reconciled.AMBIGUOUS
                when (now.filter(::matches).count { it.checked == flipped } - was.filter(::matches).count { it.checked == flipped }) {
                    1 -> if (othersWas == othersNow) Reconciled.HANDLED.also { target = flipped } else Reconciled.AMBIGUOUS
                    0 -> if (othersWas == othersNow) Reconciled.NONE else Reconciled.AMBIGUOUS
                    else -> Reconciled.AMBIGUOUS
                }
            }
            else -> Reconciled.AMBIGUOUS
        }
    }

    // A key that left the visible part of the list at its top or bottom edge, as rows do when the list moves.
    private fun leftAtEdge(was: List<LoopRow>, now: List<LoopRow>, key: String): Boolean =
        was.firstOrNull()?.key == key || was.lastOrNull()?.key == key || now.isEmpty()

    // Whether a row with [row]'s key is done: a state row that shows the new state, an occurrence that an edit made, or an
    // opened row, by its [place] when Kestrel knows it and else counted per key, so that equal rows are told apart by what
    // was done to them.
    private fun done(row: LoopRow, rows: List<LoopRow>, place: Int?): Boolean {
        val key = row.key ?: return false
        return when (spec.effect) {
            RowEffect.READ -> error("A read has no candidates")
            RowEffect.REMOVE -> false
            RowEffect.STATE -> target != null && row.checked == target
            RowEffect.EDIT -> (doneKeys[key] ?: 0) > 0 && rows.count { it.key == key } <= (doneKeys[key] ?: 0)
            RowEffect.OPEN_AND_RETURN -> if (place != null) place in opened else (doneKeys[key] ?: 0) >= rows.count { it.key == key }
        }
    }

    private fun matches(row: LoopRow): Boolean = spec.match == null || row.texts.any { holds(it, spec.match) }

    private fun holds(text: String, part: String): Boolean = Normalizer.normalize(text).contains(Normalizer.normalize(part))

    private fun keys(snapshot: ScreenSnapshot): List<String?> =
        screen.list(snapshot)?.let { list -> ListRows.of(snapshot, list, spec.effect, spec.control).map { it.key } }.orEmpty()

    private fun record(stop: LoopStop, listEnd: Boolean, detail: String? = null) = LoopRecord(handled.toList(), stop, listEnd, actions, detail, rewound)

    override fun toString(): String = "ListLoop(spec=$spec, handled=${handled.size}, actions=$actions)"
}
