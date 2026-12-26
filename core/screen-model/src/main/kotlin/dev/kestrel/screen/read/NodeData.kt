package dev.kestrel.screen.read

import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScrollAxis
import dev.kestrel.screen.model.WindowKind

/** What a snapshot reads from one accessibility node. Android's nodes and the tests' fake nodes provide it. */
interface NodeData {
    val packageName: String?
    val className: String?
    val text: String?
    val contentDescription: String?
    val hint: String?

    /**
     * A short description that adds to the node's text, such as a field's purpose. WebView and Chrome 157 give a form
     * field's name here, for example a text field's or a drop-down list's, and keep only a field's placeholder or help
     * text in the hint.
     */
    val supplementalDescription: String?
    val stateDescription: String?
    val viewId: String?
    val bounds: IntRect
    val visible: Boolean
    val enabled: Boolean
    val clickable: Boolean
    val longClickable: Boolean
    val editable: Boolean
    val checkable: Boolean
    val checked: Boolean
    val scrollable: Boolean
    val focused: Boolean
    val selected: Boolean
    val password: Boolean

    /** Whether the node is a field that takes a phone number: its input type has the phone class. */
    val phone: Boolean
    val dataSensitive: Boolean

    /**
     * Whether the node is a slider: an enabled node with a range that offers the set-progress, scroll-forward or
     * scroll-backward action (design spec, Appendix A, "Increment" and "Decrement"). A determinate progress bar has a
     * range but none of these actions, so it is no slider.
     */
    val slider: Boolean
    val hasRange: Boolean
    val actions: Set<ElementAction>

    /** The node's tooltip, the last of a label's sources (design D8 of sub-project 5). */
    val tooltip: String? get() = null

    /** The axis of a scrollable node, or null when Kestrel cannot tell it (design D1 and D8 of sub-project 5). */
    val scrollAxis: ScrollAxis? get() = null

    /** A slider's value as a whole percent of its range (design D19 of sub-project 6); null for a node that is no slider. */
    val sliderPercent: Int? get() = null

    /**
     * The box of the node's text in screen coordinates, the union of its characters' boxes, which the app gives through
     * the character locations of its accessibility extra data ([TextBox]). Each call is one round trip to the app, so the
     * snapshot asks only for the texts whose box could change an answer (`TextBounds.candidates`), within a cap.
     */
    fun textBox(): TextBox = TextBox.None

    /** The row of a list's item that the node is, from its collection item info, or null when it is no such item. */
    val listRow: Int? get() = null

    /** How many items the list that the node is holds, from its collection info, or null when it reports none. */
    val listCount: Int? get() = null
    val childCount: Int

    fun child(index: Int): NodeData?
}

/** What a snapshot reads from one window. */
interface WindowData {
    val id: Int
    val kind: WindowKind

    /** Accessibility and magnification overlays, including Kestrel's own, are left out of snapshots (design spec, section 9.2). */
    val isOverlay: Boolean
    val title: String?
    val bounds: IntRect
    val layer: Int
    val active: Boolean
    val focused: Boolean
    val root: NodeData?
}

/** What an app answered when the snapshot asked it for the box of a node's text ([NodeData.textBox]). */
sealed interface TextBox {
    /** The union of the text's characters' boxes, in screen coordinates. */
    data class Found(val bounds: IntRect) : TextBox

    /** The app answered, and gave no box: the node is gone, its text is not on the screen, or it gives no locations. */
    data object None : TextBox

    /**
     * The answer lacks the character locations that the request asked for, so it did not answer the request. Android's
     * AccessibilityInteractionController answers a request for a node with that node from a prefetch that is still under
     * way in the app, without the request's extra data (observed on kestrel-api37 for the first request after a snapshot's
     * walk, right after a window first showed); the same request asked again is answered.
     */
    data object Unanswered : TextBox
}
