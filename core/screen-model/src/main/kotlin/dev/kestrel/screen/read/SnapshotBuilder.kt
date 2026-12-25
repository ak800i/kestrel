package dev.kestrel.screen.read

import dev.kestrel.screen.model.ClippedNode
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.SystemUiIds
import dev.kestrel.screen.model.TextBounds
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary

/** Builds a [ScreenSnapshot] from the windows on the screen (design spec, section 9.2). */
class SnapshotBuilder(
    private val clock: () -> Long = System::currentTimeMillis,
    /** The monotonic clock of the text boxes' budget, in nanoseconds. */
    private val elapsedNanos: () -> Long = System::nanoTime,
    private val systemUi: SystemUiIds = SystemUiIds.DEFAULT,
) {
    /**
     * A snapshot, together with the node behind each element, so that actions can use the live nodes, each window's
     * [anchors], what its [textBoxes] cost, and whether the active app is still [loading].
     */
    class Result(val snapshot: ScreenSnapshot, val nodes: Map<String, NodeData>, val anchors: Map<Int, List<Anchor>>, val textBoxes: TextBoxCost, val loading: Boolean)

    /** How many text boxes a snapshot asked the apps for, and how long that took in all. */
    class TextBoxCost(val requests: Int, val millis: Long) {
        override fun toString(): String = "TextBoxCost(requests=$requests, millis=$millis)"

        companion object {
            val NONE = TextBoxCost(0, 0)
        }
    }

    /**
     * One of the first three visible children of a window's root, with its bounds in the window when the snapshot was
     * built, for the place check of a window without actionable elements (design spec, section 9.2).
     */
    class Anchor(val node: NodeData, val bounds: IntRect)

    private class WindowRead(val window: WindowData) {
        private val activeApp = window.active && window.kind == WindowKind.APPLICATION
        val anchors = mutableListOf<Anchor>()
        val clipped = mutableListOf<ClippedNode>()
        var loading = false

        fun visible(node: NodeData, depth: Int, bounds: IntRect) {
            if (depth == 1 && anchors.size < MAX_ANCHORS) anchors += Anchor(node, bounds)
            if (activeApp && node.className == "android.widget.ProgressBar" && !node.hasRange) loading = true
        }
    }

    fun build(windows: List<WindowData>): Result {
        val drafts = mutableListOf<Draft>()
        val summaries = mutableListOf<WindowSummary>()
        val anchors = mutableMapOf<Int, List<Anchor>>()
        var loading = false
        for (window in windows.filterNot { it.isOverlay }.sortedByDescending { it.layer }) {
            val root = window.root
            val read = WindowRead(window)
            if (root != null) {
                visit(root, read, depth = 0, parent = null, out = drafts)
                anchors[window.id] = read.anchors
                if (read.loading) loading = true
            }
            summaries += WindowSummary(
                id = window.id,
                kind = window.kind,
                packageName = root?.packageName,
                title = window.title,
                bounds = window.bounds,
                layer = window.layer,
                active = window.active,
                focused = window.focused,
                clipped = read.clipped,
            )
        }
        val keys = Keys()
        val read = drafts.map { it.toElement(keys.next(it)) }
        val (elements, cost) = withTextBounds(read, drafts)
        val nodes = elements.indices.associate { elements[it].key to drafts[it].node }
        return Result(ScreenSnapshot(clock(), summaries, elements), nodes, anchors, cost, loading)
    }

    /**
     * [elements] with the text boxes of the candidates ([TextBounds.candidates]), asked after the walk, in reading order,
     * until [TextBounds.MAX_REQUESTS] requests or [TextBounds.BUDGET_MILLIS] have passed (spec 12.6). Each request is one
     * round trip to the app's UI thread, which Android itself waits for up to its own timeout, so a request under way at
     * the budget's end still ends first; no further one starts. A request that the app did not answer
     * ([TextBox.Unanswered]) is asked once more, as a request of its own. An element without a text box keeps its view's
     * box for the gap rule, which can only join more. A box of one side of an adjacent pair alone is sound too: it can
     * only widen the measured gap towards the real one.
     */
    private fun withTextBounds(elements: List<ScreenElement>, drafts: List<Draft>): Pair<List<ScreenElement>, TextBoxCost> {
        val candidates = TextBounds.candidates(elements)
        if (candidates.isEmpty()) return elements to TextBoxCost.NONE
        val started = elapsedNanos()
        val budget = TextBounds.BUDGET_MILLIS * NANOS_PER_MILLI
        val boxes = HashMap<Int, IntRect>()
        var requests = 0
        candidates@ for (index in candidates) {
            for (ask in 1..ASKS_PER_TEXT) {
                if (requests >= TextBounds.MAX_REQUESTS || elapsedNanos() - started >= budget) break@candidates
                requests++
                when (val box = drafts[index].node.textBox()) {
                    is TextBox.Found -> boxes[index] = box.bounds
                    TextBox.None -> Unit
                    TextBox.Unanswered -> continue
                }
                break
            }
        }
        val measured = elements.mapIndexed { index, element -> boxes[index]?.let { element.copy(textBounds = it) } ?: element }
        return measured to TextBoxCost(requests, (elapsedNanos() - started) / NANOS_PER_MILLI)
    }

    /**
     * Adds the elements of [node]'s subtree to [out], and the first visible children of the window's root to [anchors],
     * and returns up to three texts from the subtree, its own first.
     */
    private fun visit(
        node: NodeData,
        read: WindowRead,
        depth: Int,
        parent: Int?,
        out: MutableList<Draft>,
    ): List<String> {
        if (!node.visible || depth > MAX_DEPTH || out.size >= MAX_ELEMENTS) {
            node.viewId?.let { read.clipped += ClippedNode(it, out.size) }
            return emptyList()
        }
        // The text keeps its line breaks, and a field's value also those at its ends; a label, which names the element and
        // builds its key, is one line.
        val text = when {
            node.password -> null
            node.editable -> Labels.value(node.text)
            else -> Labels.text(node.text)
        }
        val name = Labels.clean(node.contentDescription) ?: Labels.clean(node.supplementalDescription) ?: Labels.clean(node.hint)
        // A text field is named by its description, supplemental description or hint, never by what was typed into it.
        val ownLabel = if (node.editable) name else Labels.clean(text) ?: name
        val bounds = node.bounds.intersect(read.window.bounds)
        if (bounds != null) read.visible(node, depth, bounds) else node.viewId?.let { read.clipped += ClippedNode(it, out.size) }
        // A slider counts as actionable, so that it gets a number, also without a name of its own.
        val actionable = node.clickable || node.longClickable || node.editable || node.checkable || node.slider
        val described = ownLabel != null || Labels.clean(node.stateDescription) != null
        val index = if (bounds != null && (actionable || node.scrollable || described || tileGroup(node))) {
            out += Draft(node, read.window.id, parent, bounds, text, ownLabel)
            out.lastIndex
        } else {
            null
        }
        val pieces = mutableListOf<String>()
        ownLabel?.let(pieces::add)
        for (i in 0 until node.childCount) {
            val child = node.child(i) ?: continue
            for (piece in visit(child, read, depth + 1, index ?: parent, out)) {
                if (pieces.size < MAX_LABEL_PIECES) pieces += piece
            }
        }
        // A tappable row without text of its own is named after the text inside it, as in Voice Access; an actionable
        // element inside it takes its own presses, so its text names it alone, as in the observation (ObservationBuilder).
        if (index != null && ownLabel == null && actionable) out[index].innerLabel = Labels.join(pieces)
        return if (actionable || node.scrollable) emptyList() else pieces
    }

    // A SystemUI tile group stays an element, because One UI's tiles have no view ID of their own and are known only as the
    // outermost clickable elements inside one (SystemUiIds.tileGroupIds; plan 9C, Task 19).
    private fun tileGroup(node: NodeData): Boolean = node.packageName == SystemUiIds.PACKAGE && systemUi.isTileGroup(node.viewId)

    private class Draft(
        val node: NodeData,
        val windowId: Int,
        val parent: Int?,
        val bounds: IntRect,
        val text: String?,
        val ownLabel: String?,
    ) {
        var innerLabel: String? = null
        val label: String? get() = ownLabel ?: innerLabel

        fun toElement(key: String) = ScreenElement(
            key = key,
            windowId = windowId,
            parent = parent,
            packageName = node.packageName,
            className = node.className,
            text = text,
            contentDescription = Labels.clean(node.contentDescription),
            hint = Labels.clean(node.hint),
            supplementalDescription = Labels.clean(node.supplementalDescription),
            stateDescription = Labels.clean(node.stateDescription),
            viewId = node.viewId,
            label = label,
            suggestedName = if (label == null) Labels.suggestedName(node.viewId) else null,
            bounds = bounds,
            actions = node.actions,
            enabled = node.enabled,
            clickable = node.clickable,
            longClickable = node.longClickable,
            editable = node.editable,
            checkable = node.checkable,
            checked = node.checked,
            scrollable = node.scrollable,
            focused = node.focused,
            selected = node.selected,
            password = node.password,
            phone = node.phone,
            dataSensitive = node.dataSensitive,
            slider = node.slider,
            tooltip = Labels.clean(node.tooltip),
            scrollAxis = node.scrollAxis,
            sliderPercent = if (node.slider) node.sliderPercent else null,
            listRow = node.listRow,
            listCount = node.listCount,
        )
    }

    /**
     * Builds keys of the form `package|viewId|label|class|position` from the element's package, the part of its view
     * ID after `:id/`, its label cut to 40 characters and its class name without the package. Look-alikes are elements
     * whose first four parts are the same, and the position counts the look-alikes before the element under the same
     * parent in the same window. Look-alikes under different parents, such as the "Delete" buttons of a list's rows,
     * can get the same key, so a key that is already taken gets the suffix `~n`, where n counts the elements with that
     * key across the whole snapshot: the second one gets `~2`, the third `~3`, and so on.
     */
    private class Keys {
        private val siblings = mutableMapOf<Triple<Int, Int?, String>, Int>()
        private val used = mutableMapOf<String, Int>()

        fun next(draft: Draft): String {
            // A text field's key uses only its own description, supplemental description or hint, because the texts
            // inside a field, such as a placeholder or a character counter, can change while the owner types.
            val name = if (draft.node.editable) draft.ownLabel else draft.label
            val base = listOf(
                draft.node.packageName.orEmpty(),
                draft.node.viewId?.substringAfter(":id/").orEmpty(),
                name?.let { Labels.shorten(it, KEY_LABEL_LENGTH) }.orEmpty(),
                draft.node.className?.substringAfterLast('.').orEmpty(),
            ).joinToString("|")
            val group = Triple(draft.windowId, draft.parent, base)
            val position = siblings.getOrDefault(group, 0)
            siblings[group] = position + 1
            val key = "$base|$position"
            // Similar elements under different parents would get the same key, so later ones get a suffix.
            val seen = used.getOrDefault(key, 0) + 1
            used[key] = seen
            return if (seen == 1) key else "$key~$seen"
        }
    }

    private companion object {
        const val MAX_DEPTH = 100
        const val MAX_ELEMENTS = 2_000
        const val MAX_LABEL_PIECES = 3
        const val KEY_LABEL_LENGTH = 40
        const val MAX_ANCHORS = 3
        const val NANOS_PER_MILLI = 1_000_000L

        // A text box's request and, when the app did not answer it, the one more ([TextBox.Unanswered]).
        const val ASKS_PER_TEXT = 2
    }
}
