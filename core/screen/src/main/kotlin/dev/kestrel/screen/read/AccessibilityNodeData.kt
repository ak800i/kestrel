package dev.kestrel.screen.read

import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import dev.kestrel.screen.act.ScrollActions
import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScrollAxis
import dev.kestrel.screen.model.SliderPercent
import dev.kestrel.screen.model.WindowKind
import kotlin.math.ceil
import kotlin.math.floor

/** Reads a snapshot's data from one of Android's accessibility nodes. */
internal class AccessibilityNodeData(val info: AccessibilityNodeInfo) : NodeData {
    override val packageName: String? get() = info.packageName?.toString()
    override val className: String? get() = info.className?.toString()
    override val text: String? get() = info.shownText()
    override val contentDescription: String? get() = info.contentDescription?.toString()
    override val hint: String? get() = info.hintText?.toString()
    override val supplementalDescription: String? get() = info.supplementalDescriptionCompat()
    override val stateDescription: String? get() = info.stateDescription?.toString()
    override val viewId: String? get() = info.viewIdResourceName
    override val bounds: IntRect get() = Rect().also(info::getBoundsInScreen).toIntRect()
    override val visible: Boolean get() = info.isVisibleToUser
    override val enabled: Boolean get() = info.isEnabled
    override val clickable: Boolean get() = info.isClickable
    override val longClickable: Boolean get() = info.isLongClickable
    override val editable: Boolean get() = info.isEditable
    override val checkable: Boolean get() = info.isCheckable
    override val checked: Boolean get() = info.isCheckedCompat()
    override val scrollable: Boolean get() = info.isScrollable
    override val focused: Boolean get() = info.isFocused
    override val selected: Boolean get() = info.isSelected
    override val password: Boolean get() = info.isPassword
    override val phone: Boolean get() = info.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_PHONE
    override val dataSensitive: Boolean get() = Build.VERSION.SDK_INT >= 34 && info.isAccessibilityDataSensitive
    override val hasRange: Boolean get() = info.rangeInfo != null
    override val slider: Boolean
        get() = info.isEnabled && hasRange && info.actionList.any { it.id in SLIDER_ACTIONS }
    override val sliderPercent: Int?
        get() = if (!slider) null else info.rangeInfo?.let { SliderPercent.of(it.min, it.max, it.current) }
    override val actions: Set<ElementAction> get() = info.actionList.mapNotNullTo(mutableSetOf()) { STANDARD_ACTIONS[it.id] }
    override val tooltip: String? get() = info.tooltipText?.toString()
    override val scrollAxis: ScrollAxis?
        get() = if (!info.isScrollable) {
            null
        } else {
            val offered = info.actionList.mapTo(HashSet()) { it.id }
            ScrollActions.elementAxis(ScrollActions.axis(offered, className, info.collectionInfo?.rowCount, info.collectionInfo?.columnCount))
        }
    override val listRow: Int? get() = info.collectionItemInfo?.rowIndex

    // A list of one column or one row counts its items in the other dimension; a grid's rows are no count of items.
    override val listCount: Int?
        get() = info.collectionInfo?.let { collection ->
            when {
                collection.columnCount == 1 && collection.rowCount >= 0 -> collection.rowCount
                collection.rowCount == 1 && collection.columnCount >= 0 -> collection.columnCount
                else -> null
            }
        }
    override val childCount: Int get() = info.childCount

    // The locations of all the text's characters (the texts asked are a few characters long), in screen coordinates; a
    // character that is not on the screen has no box. An answer without the locations' key did not answer (TextBox.Unanswered).
    override fun textBox(): TextBox {
        val length = info.text?.length ?: return TextBox.None
        if (length == 0 || LOCATIONS !in info.availableExtraData) return TextBox.None
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, 0)
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, length)
        }
        if (!info.refreshWithExtraData(LOCATIONS, arguments)) return TextBox.None
        val boxes = try {
            val extras = info.extras
            if (!extras.containsKey(LOCATIONS)) return TextBox.Unanswered
            extras.getParcelableArray(LOCATIONS, RectF::class.java)
        } catch (e: RuntimeException) {
            // The extras come from the app, and reading them can fail.
            null
        } ?: return TextBox.None
        val union = RectF()
        for (box in boxes) if (box != null && !box.isEmpty) union.union(box)
        return if (union.isEmpty) {
            TextBox.None
        } else {
            TextBox.Found(IntRect(floor(union.left).toInt(), floor(union.top).toInt(), ceil(union.right).toInt(), ceil(union.bottom).toInt()))
        }
    }

    override fun child(index: Int): NodeData? = info.getChild(index)?.let(::AccessibilityNodeData)

    private companion object {
        const val LOCATIONS = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY

        val STANDARD_ACTIONS = mapOf(
            AccessibilityAction.ACTION_CLICK.id to ElementAction.CLICK,
            AccessibilityAction.ACTION_LONG_CLICK.id to ElementAction.LONG_CLICK,
            AccessibilityAction.ACTION_FOCUS.id to ElementAction.FOCUS,
            AccessibilityAction.ACTION_SET_TEXT.id to ElementAction.SET_TEXT,
            AccessibilityAction.ACTION_SCROLL_FORWARD.id to ElementAction.SCROLL_FORWARD,
            AccessibilityAction.ACTION_SCROLL_BACKWARD.id to ElementAction.SCROLL_BACKWARD,
            AccessibilityAction.ACTION_SCROLL_UP.id to ElementAction.SCROLL_UP,
            AccessibilityAction.ACTION_SCROLL_DOWN.id to ElementAction.SCROLL_DOWN,
            AccessibilityAction.ACTION_SCROLL_LEFT.id to ElementAction.SCROLL_LEFT,
            AccessibilityAction.ACTION_SCROLL_RIGHT.id to ElementAction.SCROLL_RIGHT,
            AccessibilityAction.ACTION_EXPAND.id to ElementAction.EXPAND,
            AccessibilityAction.ACTION_COLLAPSE.id to ElementAction.COLLAPSE,
            AccessibilityAction.ACTION_DISMISS.id to ElementAction.DISMISS,
        )

        val SLIDER_ACTIONS = setOf(
            AccessibilityAction.ACTION_SET_PROGRESS.id,
            AccessibilityAction.ACTION_SCROLL_FORWARD.id,
            AccessibilityAction.ACTION_SCROLL_BACKWARD.id,
        )
    }
}

/** Reads a snapshot's data from one of Android's accessibility windows. */
internal class AccessibilityWindowData(private val info: AccessibilityWindowInfo) : WindowData {
    override val id: Int get() = info.id
    override val kind: WindowKind
        get() = when (info.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> WindowKind.APPLICATION
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> WindowKind.INPUT_METHOD
            AccessibilityWindowInfo.TYPE_SYSTEM -> WindowKind.SYSTEM
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> WindowKind.SPLIT_SCREEN_DIVIDER
            else -> WindowKind.OTHER
        }
    override val isOverlay: Boolean
        get() = info.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
            info.type == AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY
    override val title: String? get() = info.title?.toString()
    override val bounds: IntRect get() = Rect().also(info::getBoundsInScreen).toIntRect()
    override val layer: Int get() = info.layer
    override val active: Boolean get() = info.isActive
    override val focused: Boolean get() = info.isFocused
    override val root: NodeData? get() = info.root?.let(::AccessibilityNodeData)
}

internal fun Rect.toIntRect() = IntRect(left, top, right, bottom)

/** Android 16 replaced the yes-or-no checked state with one that can also be "partly checked". */
private fun AccessibilityNodeInfo.isCheckedCompat(): Boolean =
    if (Build.VERSION.SDK_INT >= 36) {
        checked == AccessibilityNodeInfo.CHECKED_STATE_TRUE
    } else {
        @Suppress("DEPRECATION")
        isChecked
    }

/**
 * Android 16 added the supplemental description to the node. Apps that set it through androidx on older versions, such
 * as WebView, put it into the node's extras instead.
 */
private fun AccessibilityNodeInfo.supplementalDescriptionCompat(): String? {
    if (Build.VERSION.SDK_INT >= 36) supplementalDescription?.let { return it.toString() }
    // The extras come from the app, and reading them can fail, for example on a value that cannot be unparcelled.
    return try {
        extras.getCharSequence(SUPPLEMENTAL_DESCRIPTION_KEY)?.toString()
    } catch (e: RuntimeException) {
        null
    }
}

private const val SUPPLEMENTAL_DESCRIPTION_KEY = "androidx.view.accessibility.AccessibilityNodeInfoCompat.SUPPLEMENTAL_DESCRIPTION_KEY"

/**
 * The node's text, or null while a text field shows its hint: Android then reports the hint as the text and sets
 * `isShowingHintText`, and an empty field must not seem to contain its hint.
 */
internal fun AccessibilityNodeInfo.shownText(): String? = if (isShowingHintText) null else text?.toString()
