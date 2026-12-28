package dev.kestrel.agent.testing

import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollAxis
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary

/**
 * Builds a one-window snapshot for the JVM tests of `:core:agent` (design D27), with elements at given rows of a
 * 1080 × 2400 screen. Each element's key is `package|viewId|label|class|position`, as on the phone: the
 * position counts the look-alikes before it, so the key is unique within a snapshot, and a
 * test can find an element again by its label. Only the parts that a test names are set.
 */
class ScreenBuilder(private val packageName: String, private val windowTitle: String? = null, private val windowId: Int = 1) {
    private val elements = mutableListOf<ScreenElement>()

    /** A text without an action, at [top] (pixels); returns its index for [parent]. */
    fun text(label: String, top: Int, viewId: String? = null, parent: Int? = null, className: String = "android.widget.TextView"): Int =
        add(label, top, viewId, parent, className)

    fun button(
        label: String?,
        top: Int,
        viewId: String? = null,
        parent: Int? = null,
        className: String = "android.widget.Button",
        left: Int = 40,
        right: Int = 1040,
        suggestedName: String? = null,
    ): Int = add(
        label, top, viewId, parent, className, clickable = true, left = left, right = right, suggestedName = suggestedName,
        actions = setOf(ElementAction.CLICK),
    )

    /** An icon button that only its content description names, such as "Navigate up". */
    fun icon(description: String, top: Int, viewId: String? = null, parent: Int? = null, left: Int = 40, right: Int = 140): Int =
        add(
            description, top, viewId, parent, "android.widget.ImageButton", clickable = true, left = left, right = right, description = description,
            actions = setOf(ElementAction.CLICK),
        )

    fun field(hint: String, value: String?, top: Int, viewId: String? = null, focused: Boolean = false, password: Boolean = false): Int =
        add(
            label = value?.takeIf { it.isNotEmpty() } ?: hint, top = top, viewId = viewId, parent = null, className = "android.widget.EditText",
            editable = true, focused = focused, password = password, text = if (password) null else value, hint = hint,
            actions = setOf(ElementAction.CLICK, ElementAction.SET_TEXT),
        )

    fun switch(label: String, checked: Boolean, top: Int, viewId: String? = null): Int =
        add(
            label, top, viewId, null, "android.widget.Switch", clickable = true, checkable = true, checked = checked,
            actions = setOf(ElementAction.CLICK),
        )

    /** A vertical list, which can scroll down, and up unless it shows its top ([atTop]), as a RecyclerView offers its scrolls. */
    fun list(label: String?, top: Int, bottom: Int, viewId: String? = null, atTop: Boolean = false): Int =
        add(
            label, top, viewId, null, "androidx.recyclerview.widget.RecyclerView", scrollable = true, bottom = bottom,
            scrollAxis = ScrollAxis.VERTICAL,
            actions = if (atTop) setOf(ElementAction.SCROLL_FORWARD) else setOf(ElementAction.SCROLL_FORWARD, ElementAction.SCROLL_BACKWARD),
        )

    /**
     * A list inside a scrolling [parent] that scrolls without saying which way, as a RecyclerView inside a coordinator layout
     * does, whose container offers the scrolls instead.
     */
    fun innerList(top: Int, bottom: Int, parent: Int, viewId: String? = null): Int =
        add(null, top, viewId, parent, "androidx.recyclerview.widget.RecyclerView", scrollable = true, bottom = bottom)

    /**
     * A sideways pager, as ViewPager2's RecyclerView is, which offers to turn to the next page when [next] and back to the one
     * before when [previous].
     */
    fun pager(label: String?, top: Int, bottom: Int, next: Boolean, previous: Boolean = false): Int =
        add(
            label, top, null, null, "androidx.recyclerview.widget.RecyclerView", scrollable = true, bottom = bottom,
            scrollAxis = ScrollAxis.HORIZONTAL,
            actions = setOfNotNull(ElementAction.SCROLL_FORWARD.takeIf { next }, ElementAction.SCROLL_BACKWARD.takeIf { previous }),
        )

    /** A vertical scrolling container around a list, which offers to scroll down only when [down] and always to scroll up. */
    fun container(label: String?, top: Int, bottom: Int, viewId: String? = null, down: Boolean = false): Int =
        add(
            label, top, viewId, null, "android.widget.ScrollView", scrollable = true, bottom = bottom, scrollAxis = ScrollAxis.VERTICAL,
            actions = if (down) setOf(ElementAction.SCROLL_FORWARD, ElementAction.SCROLL_BACKWARD) else setOf(ElementAction.SCROLL_BACKWARD),
        )

    /** A clickable row of a list; [checked] makes it checkable, as a picker's row is once it is picked. */
    fun row(label: String, top: Int, parent: Int, viewId: String? = null, checked: Boolean? = null): Int =
        add(
            label, top, viewId, parent, "android.view.ViewGroup", clickable = true, checkable = checked != null, checked = checked == true,
            actions = setOf(ElementAction.CLICK),
        )

    /**
     * A clickable row without text of its own, such as a messenger's chat row, with each of [texts] as a child: the screen
     * layer names such a row after the texts inside it, joined by spaces (`Labels.join` in `:core:screen`), while the
     * observation shows the model its texts joined by " · ".
     */
    fun namedRow(texts: List<String>, top: Int, parent: Int, viewId: String? = null, listRow: Int? = null): Int {
        val row = add(
            texts.joinToString(" "), top, viewId, parent, "android.view.ViewGroup", clickable = true, ownText = false,
            actions = setOf(ElementAction.CLICK), listRow = listRow,
        )
        texts.forEachIndexed { index, text -> add(text, top + 10 + index * 50, null, row, "android.widget.TextView", bottom = top + 50 + index * 50) }
        return row
    }

    /**
     * A container without a label or an action, such as a toolbar, from [top] to [bottom]; a list's item has the [listRow]
     * that the list gives it.
     */
    fun group(viewId: String, top: Int, bottom: Int, parent: Int? = null, className: String = "android.view.ViewGroup", listRow: Int? = null): Int =
        add(null, top, viewId, parent, className, bottom = bottom, listRow = listRow)

    /** A checkbox inside [parent], such as a task's without a [label], or a settings row's switch that bears the row's name. */
    fun checkbox(checked: Boolean, top: Int, parent: Int, className: String = "android.widget.CheckBox", label: String? = null): Int =
        add(label, top, null, parent, className, clickable = true, checkable = true, checked = checked, left = 40, right = 120, actions = setOf(ElementAction.CLICK))

    /** A tab of a tab bar, from [left] to [right], which shows its page while it is [selected]. */
    fun tab(label: String, top: Int, selected: Boolean, left: Int = 40, right: Int = 540): Int =
        add(label, top, null, null, "android.widget.TextView", clickable = true, left = left, right = right, actions = setOf(ElementAction.CLICK), selected = selected)

    /** A picture without a label. */
    fun image(top: Int, viewId: String? = null, parent: Int? = null): Int = add(null, top, viewId, parent, "android.widget.ImageView")

    /** A slider that its content description names, at [percent] of its range (design D19 of sub-project 6). */
    fun slider(label: String, percent: Int, top: Int, viewId: String? = null): Int =
        add(
            label, top, viewId, null, "android.widget.SeekBar", description = label, slider = true, sliderPercent = percent,
            actions = setOf(ElementAction.SCROLL_FORWARD, ElementAction.SCROLL_BACKWARD),
        )

    private fun add(
        label: String?,
        top: Int,
        viewId: String?,
        parent: Int?,
        className: String,
        clickable: Boolean = false,
        editable: Boolean = false,
        focused: Boolean = false,
        password: Boolean = false,
        checkable: Boolean = false,
        checked: Boolean = false,
        scrollable: Boolean = false,
        text: String? = label,
        hint: String? = null,
        description: String? = null,
        left: Int = 40,
        right: Int = 1040,
        bottom: Int = top + ROW,
        suggestedName: String? = null,
        scrollAxis: ScrollAxis? = null,
        actions: Set<ElementAction> = emptySet(),
        slider: Boolean = false,
        sliderPercent: Int? = null,
        ownText: Boolean = true,
        listRow: Int? = null,
        selected: Boolean = false,
    ): Int {
        val id = viewId?.let { "$packageName:id/$it" }
        val base = "$packageName|${viewId.orEmpty()}|${label.orEmpty().take(40)}|$className|"
        elements += ScreenElement(
            key = base + elements.count { it.key.startsWith(base) },
            windowId = windowId,
            parent = parent,
            packageName = packageName,
            className = className,
            text = when {
                editable -> text
                !ownText -> null
                else -> label.takeIf { description == null }
            },
            contentDescription = description,
            hint = hint,
            viewId = id,
            label = label,
            suggestedName = suggestedName,
            bounds = IntRect(left, top, right, bottom),
            actions = actions,
            clickable = clickable,
            editable = editable,
            checkable = checkable,
            checked = checked,
            scrollable = scrollable,
            focused = focused,
            password = password,
            scrollAxis = scrollAxis,
            slider = slider,
            sliderPercent = sliderPercent,
            listRow = listRow,
            selected = selected,
        )
        return elements.size - 1
    }

    fun build(takenAtMillis: Long = 0): ScreenSnapshot = ScreenSnapshot(
        takenAtMillis = takenAtMillis,
        windows = listOf(WindowSummary(windowId, WindowKind.APPLICATION, packageName, windowTitle, IntRect(0, 0, WIDTH, HEIGHT), active = true, focused = true)),
        elements = elements.toList(),
    )

    companion object {
        const val WIDTH = 1080
        const val HEIGHT = 2400
        const val ROW = 120

        fun screen(packageName: String, windowTitle: String? = null, build: ScreenBuilder.() -> Unit): ScreenSnapshot =
            ScreenBuilder(packageName, windowTitle).apply(build).build()
    }
}
