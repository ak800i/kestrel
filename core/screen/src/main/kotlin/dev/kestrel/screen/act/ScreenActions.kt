package dev.kestrel.screen.act

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.MagnificationConfig
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.FileUriExposedException
import android.util.Log
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.kestrel.screen.model.ElementAction
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.MeasuredScroll
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScrollEvidence
import dev.kestrel.screen.model.ScrollMeasure
import dev.kestrel.screen.model.SystemUiIds
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.read.AccessibilityWindowData
import dev.kestrel.screen.read.Editor
import dev.kestrel.screen.read.LiveSnapshot
import dev.kestrel.screen.read.ScreenChangeTracker
import dev.kestrel.screen.read.SnapshotCache
import dev.kestrel.screen.read.keyguardLocked
import dev.kestrel.screen.read.shownText
import dev.kestrel.screen.read.toIntRect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Kestrel's actions on the screen. Each one has a fallback (design spec, sections 9.3 and 14.3). They query and act on
 * nodes with blocking binder calls on the caller's dispatcher, so callers run them on `Dispatchers.IO`.
 */
class ScreenActions internal constructor(
    private val service: AccessibilityService,
    private val snapshots: SnapshotCache<LiveSnapshot>,
    private val gestures: GestureRunner,
    private val tracker: ScreenChangeTracker,
    private val own: OwnActions,
    // The confirmation card's bounds while it shows, else null (design D32 item 20 of sub-project 5).
    private val card: () -> IntRect?,
) {
    /** Apps that refused the set-text action or did not show the text afterwards (design spec, section 9.7). */
    private val inputMethodApps = ConcurrentHashMap.newKeySet<String>()
    private val pageLock = Mutex()
    private val drags = AtomicLong()

    // The list of the newest measured drag, whose scroll events go to its trace until the next measured drag replaces it.
    // An event older than the new drag goes to the drag before it, as a movement after that drag's page (spec 11.4).
    private class Watch(val trace: ScrollTrace, val windowId: Int, val node: AccessibilityNodeInfo, val since: Long, val before: ScrollTrace?)

    @Volatile
    private var watch: Watch? = null

    internal fun onScroll(event: AccessibilityEvent) {
        val current = watch ?: return
        if (Build.VERSION.SDK_INT < 28 || event.windowId != current.windowId || event.source != current.node) return
        val trace = if (event.eventTime >= current.since) current.trace else current.before ?: return
        trace.record(event.scrollDeltaY, event.scrollY, event.maxScrollY, event.itemCount, event.fromIndex, event.toIndex)
    }

    /**
     * Taps the element with [key]. Kestrel looks the key up in the current snapshot, never in an older one, because a
     * list may have reused an old view for another item. It uses the click action of the element or of its nearest
     * parent that handles touches. If that node has gone or refuses the click, Kestrel looks for the element again in
     * a fresh snapshot, and if nothing offers a click, it taps the element's centre. When windows above, such as the
     * keyboard, cover the centre, it taps the point of a grid of 8 by 8 points over the element that is nearest to the
     * centre and that they leave uncovered, and it fails when they cover every point of the grid. It does not tap a
     * disabled element, because a finger's touch would stop there too.
     *
     * A key names a position, not an identity. After a list has added, removed or scrolled rows, a key from an older
     * snapshot can name a look-alike element in another row, so the caller must first check that the element is still
     * the one it saw (design spec, section 9.2). With [expected], Kestrel also checks the element of every snapshot that
     * it acts on, the fresh one too, and gives [ActionResult.CHANGED] when [expected] refuses it. [guard] checks each of
     * these snapshots as a whole in the same way, such as test mode's check that the window still shows the owner's own
     * chat (fix-5c-selfchats-review M1).
     *
     * [dispatch] learns each moment that Kestrel hands the press to Android ([PressDispatch.dispatching]): right before the
     * node's action, on the caller's coroutine, or right before the fallback gesture, on the main thread in
     * [GestureRunner]'s turn. From then on the press may have reached the app, whatever the result says, also when the
     * press is cancelled or throws later, except for a gesture that Android refused or whose hand-over failed, which it is
     * told of ([PressDispatch.notDispatched]). A press that stops before it hands anything to Android, as one that a check
     * refuses or one that is cancelled while it waits for the gesture runner, tells it nothing.
     */
    suspend fun tap(
        key: String,
        expected: ((ScreenElement) -> Boolean)? = null,
        policy: PressPolicy = PressPolicy.VERIFIED,
        guard: ((ScreenSnapshot) -> Boolean)? = null,
        dispatch: PressDispatch? = null,
    ): ActionResult = press(key, AccessibilityNodeInfo.ACTION_CLICK, Gestures::tap, expected, policy, guard, dispatch)

    /** Long-presses the element with [key], in the same way as [tap]. */
    suspend fun longPress(
        key: String,
        expected: ((ScreenElement) -> Boolean)? = null,
        policy: PressPolicy = PressPolicy.VERIFIED,
        guard: ((ScreenSnapshot) -> Boolean)? = null,
        dispatch: PressDispatch? = null,
    ): ActionResult = press(key, AccessibilityNodeInfo.ACTION_LONG_CLICK, Gestures::longPress, expected, policy, guard, dispatch)

    /**
     * Taps the virtual cell with [key], such as a day of a date picker whose grid alone takes clicks, once, with a gesture
     * on the cell's own visible bounds: the cell's node has no click of its own, and the grid's click would press whatever
     * the grid takes for its focus. It presses only while the cell's node is still visible and enabled where the snapshot
     * showed it, with the same description, and [expected] accepts the element; otherwise it gives [ActionResult.CHANGED].
     * A gesture whose end Android did not report gives [ActionResult.UNCERTAIN], and nothing presses again. [dispatch]
     * learns the press's hand-over to Android as [tap]'s does.
     */
    suspend fun tapCell(key: String, expected: ((ScreenElement) -> Boolean)? = null, dispatch: PressDispatch? = null): ActionResult {
        cardOpen()?.let { return it }
        val live = snapshots.current()
        refused(live.snapshot, key, expected)?.let { return it }
        val cell = live.snapshot.element(key) ?: return NOT_ON_SCREEN
        val node = live.node(key) ?: return NOT_ON_SCREEN
        if (!cell.enabled || cell.bounds.isEmpty || !node.refresh() || !node.isVisibleToUser || !node.isEnabled ||
            node.screenBounds() != cell.bounds || node.contentDescription?.toString() != cell.contentDescription
        ) {
            return ActionResult.CHANGED
        }
        return pressed(fallbackAt(cell.bounds, live.snapshot.coversAbove(cell.windowId), Gestures::tap, dispatch))
    }

    suspend fun tapAt(x: Int, y: Int): ActionResult = pressed(gestureAt(ScreenPoint(x, y), Gestures::tap))

    suspend fun longPressAt(x: Int, y: Int): ActionResult = pressed(gestureAt(ScreenPoint(x, y), Gestures::longPress))

    /**
     * Replaces the text of the field with [key] by [text]. Kestrel uses the set-text action and reads the text
     * back. If the app refuses the action or the field does not show the text, Kestrel types through its
     * accessibility input method instead, and from then on does so for the whole app (design spec, section 9.7).
     * Kestrel does not type into a disabled field, and a field that has gone does not count as a refusal. With
     * [expected], Kestrel checks the field of every snapshot that it types into, before the set-text action and again
     * right before its input method types, and gives [ActionResult.CHANGED] when [expected] refuses it, so that a key from
     * an older snapshot never types into another field, such as one that became a password field (design D32 item 28 of
     * sub-project 5).
     */
    suspend fun setText(key: String, text: String, expected: ((ScreenElement) -> Boolean)? = null): ActionResult =
        typeInto(key, text, expected, retry = true)

    private suspend fun typeInto(key: String, text: String, expected: ((ScreenElement) -> Boolean)?, retry: Boolean): ActionResult {
        cardOpen()?.let { return it }
        val live = snapshots.current()
        val element = live.snapshot.element(key) ?: return NOT_ON_SCREEN
        if (expected != null && !expected(element)) return ActionResult.CHANGED
        val node = live.node(key) ?: return NOT_ON_SCREEN
        if (!element.editable) return ActionResult.Failed("It isn't a text field.")
        if (!element.enabled) return DISABLED
        val app = element.packageName
        if (app == null || app !in inputMethodApps) {
            val arguments = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val sent = tracker.now()
            if (node.perform(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments) && node.shows(text, element.password)) {
                return typed(ActionMethod.ACTION, sent)
            }
            if (!node.refresh()) {
                // The field has gone, so the app refused nothing: look for it again once (design spec, section 14.3).
                if (!retry) return GONE
                snapshots.invalidate()
                return typeInto(key, text, expected, retry = false)
            }
            if (!node.isEnabled) return DISABLED
            if (app != null) inputMethodApps += app
        }
        // The input method types into the field that has the focus, so the field is checked once more right before.
        if (expected != null) {
            snapshots.invalidate()
            val now = snapshots.current().snapshot.element(key)
            if (now == null || !expected(now)) return ActionResult.CHANGED
        }
        return typeWithInputMethod(element, node, text)
    }

    /**
     * Scrolls the element with [key] or, when [key] is null, a list in the top app window that has one. Kestrel uses
     * the scroll action of the element or of its nearest parent that can scroll in [direction]. Otherwise it swipes
     * across the nearest list that moves along that axis. A sideways swipe across a row can archive a message or
     * start a call, so Kestrel swipes sideways only across a list that moves sideways. Up and down, it swipes across
     * the window when no list moves that way (design spec, section 9.3). [expected] checks the element with [key] as
     * [tap] does.
     */
    suspend fun scroll(
        direction: ScrollDirection,
        key: String? = null,
        expected: ((ScreenElement) -> Boolean)? = null,
        measure: ScrollMeasure? = null,
        fling: Boolean = false,
    ): ActionResult {
        cardOpen()?.let { return it }
        val live = snapshots.current()
        val element = when (key) {
            null -> live.scrollableFor(direction)
            else -> live.snapshot.element(key) ?: return NOT_ON_SCREEN
        }
        if (key != null && element != null && expected?.invoke(element) == false) return ActionResult.CHANGED
        val node = element?.let { live.node(it.key) ?: return NOT_ON_SCREEN }
        if (measure != null && direction == ScrollDirection.DOWN && node != null && Build.VERSION.SDK_INT >= 28) {
            return readPage(live.snapshot, element, node, measure.after)
        }
        if (fling && element != null && node != null) return fling(live.snapshot, element, node, direction)
        val page = node?.firefoxPage(element.packageName)
        if (node != null && page != null) {
            // Inside a Firefox page, the root's action scrolls the whole page, and a region of the page needs a swipe (r57).
            val region = node.selfOrParent { it.isScrollable }?.node.let { it != null && it != page }
            val action = FirefoxPages.rootAction(direction, region)
            val sent = tracker.now()
            if (action != null && page.perform(action, kind = OwnActions.Kind.SCROLL)) {
                return settled(if (page == node) ActionMethod.ACTION else ActionMethod.PARENT_ACTION, sent)
            }
        }
        val target = node?.scrolling(direction)
        val action = target?.action
        val sent = tracker.now()
        if (target != null && action != null && target.node.perform(action, kind = OwnActions.Kind.SCROLL)) {
            return settled(if (target.isSelf) ActionMethod.ACTION else ActionMethod.PARENT_ACTION, sent)
        }
        val window = live.snapshot.windows.firstOrNull { it.id == element?.windowId }
            ?: live.snapshot.windows.firstOrNull { it.kind == WindowKind.APPLICATION }
        val list = target?.node?.screenBounds()
        val area = (if (list != null && window != null) list.intersect(window.bounds) else list)
            ?: window?.bounds?.takeIf { direction.isVertical }
            ?: return ActionResult.NOTHING_SCROLLS
        // A swipe that started on the keyboard or on a popup above the list would act on that instead, and a swipe
        // shorter than Android's touch slop would tap or long-press a row of the list.
        val shortest = SwipePaths.shortestScrollArea(ViewConfiguration.get(service).scaledTouchSlop)
        val clear = Uncovered.area(area, live.snapshot.coversAbove(window?.id), direction.isVertical, shortest)
            ?: return ActionResult.Failed("Too little of the list is free for a swipe.")
        val (from, to) = SwipePaths.forScroll(clear, direction)
        return gesture(listOf(from, to)) { arrayOf(Gestures.swipe(from, to)) }
    }

    /**
     * A measured drag of [list] (spec 11.4): it drags through the middle three fifths of the list's clear area, slowing before
     * it lifts, and returns the list's scroll events bound to the settled screen that Kestrel read after them. A drag that
     * continues the page of drag [after] is evidence only when the list sent no scroll event since that page.
     */
    private suspend fun readPage(snapshot: ScreenSnapshot, list: ScreenElement, node: AccessibilityNodeInfo, after: Long?): ActionResult = pageLock.withLock {
        val window = snapshot.windows.firstOrNull { it.id == list.windowId } ?: return ActionResult.GONE
        val area = list.bounds.intersect(window.bounds) ?: return ActionResult.COVERED
        val shortest = SwipePaths.shortestScrollArea(ViewConfiguration.get(service).scaledTouchSlop)
        val clear = Uncovered.area(area, snapshot.coversAbove(window.id), true, shortest) ?: return ActionResult.COVERED
        val from = ScreenPoint(clear.centerX, clear.bottom - clear.height / 5)
        val to = ScreenPoint(clear.centerX, clear.top + clear.height / 5)
        val previous = watch?.trace?.takeIf { watch?.node == node }
        val trace = ScrollTrace(drags.incrementAndGet(), from.y - to.y)
        watch = Watch(trace, window.id, node, tracker.now(), previous)
        var quiet = false
        val result = gesture(listOf(from, to), settle = { sent ->
            quiet = awaitSettled(sent)
            ActionResult.Done(ActionMethod.GESTURE)
        }) { Gestures.readPage(from, to) }
        if (result !is ActionResult.Done) {
            watch = null
            return result
        }
        val (evidence, page) = trace.bind(quiet) { snapshots.current().snapshot }
        val between = when {
            after == null -> null
            previous == null || previous.id != after -> ScrollTrace.UNWATCHED
            previous.movedSinceBound() -> ScrollTrace.MOVED_BETWEEN
            else -> null
        }
        result.copy(measured = MeasuredScroll(trace.id, between?.let(ScrollEvidence::Invalid) ?: evidence, snapshot, page))
    }

    /**
     * A fling of [list] towards [direction] (plan 9B, A77): a fast swipe across the middle of the clear area of the node that a
     * scroll of [node] that way moves ([scrolling]), which the list carries on after the finger lifts, so that one gesture
     * moves it many pages, as a loop's way back to a list's top. When nothing scrolls that way, it sends no gesture (A78): a
     * sideways fling across a list that moves up and down would swipe a row, which can archive it.
     */
    private suspend fun fling(snapshot: ScreenSnapshot, list: ScreenElement, node: AccessibilityNodeInfo, direction: ScrollDirection): ActionResult {
        val target = node.scrolling(direction) ?: return ActionResult.NOTHING_SCROLLS
        val window = snapshot.windows.firstOrNull { it.id == list.windowId } ?: return ActionResult.GONE
        val area = target.node.screenBounds().intersect(window.bounds) ?: return ActionResult.COVERED
        val shortest = SwipePaths.shortestScrollArea(ViewConfiguration.get(service).scaledTouchSlop)
        val clear = Uncovered.area(area, snapshot.coversAbove(window.id), direction.isVertical, shortest) ?: return ActionResult.COVERED
        val (from, to) = SwipePaths.forScroll(clear, direction)
        return gesture(listOf(from, to)) { arrayOf(Gestures.fling(from, to)) }
    }

    suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int): ActionResult {
        val from = ScreenPoint(fromX, fromY)
        val to = ScreenPoint(toX, toY)
        return gesture(listOf(from, to)) { arrayOf(Gestures.swipe(from, to)) }
    }

    /** Moves from the first point to the second and rests there before it lifts, so that a list follows without a fling. */
    suspend fun slide(fromX: Int, fromY: Int, toX: Int, toY: Int): ActionResult {
        val from = ScreenPoint(fromX, fromY)
        val to = ScreenPoint(toX, toY)
        val drift = maxOf(1, ViewConfiguration.get(service).scaledTouchSlop / 2)
        return gesture(listOf(from, to, ScreenPoint(toX + drift, toY))) { Gestures.slide(from, to, drift) }
    }

    /** Presses and holds at the first point, then moves to the second point, as when moving an icon. */
    suspend fun drag(fromX: Int, fromY: Int, toX: Int, toY: Int): ActionResult {
        val from = ScreenPoint(fromX, fromY)
        val to = ScreenPoint(toX, toY)
        // Half the touch slop, so that the press still counts as a press while it drifts.
        val drift = maxOf(1, ViewConfiguration.get(service).scaledTouchSlop / 2)
        return gesture(listOf(from, ScreenPoint(fromX + drift, fromY), to)) { Gestures.drag(from, to, drift) }
    }

    /** Moves two fingers apart (when [endSpan] is larger than [startSpan]) or together around a point. */
    suspend fun pinch(centerX: Int, centerY: Int, startSpan: Int, endSpan: Int): ActionResult {
        val fingers = listOf(startSpan, endSpan).flatMap { span ->
            listOf(ScreenPoint(centerX - span / 2, centerY), ScreenPoint(centerX + span / 2, centerY))
        }
        return gesture(fingers) { arrayOf(Gestures.pinch(ScreenPoint(centerX, centerY), startSpan, endSpan)) }
    }

    /**
     * Moves the slider with [key] one step up ([increase]) or down (design spec, Appendix A): with its scroll-forward or
     * scroll-backward action, which moves it by the app's own step, or else with the set-progress action by a twentieth
     * of its range. [expected] checks the element with [key] as [tap] does.
     */
    suspend fun adjust(key: String, increase: Boolean, expected: ((ScreenElement) -> Boolean)? = null): ActionResult {
        cardOpen()?.let { return it }
        val live = snapshots.current()
        refused(live.snapshot, key, expected)?.let { return it }
        val node = live.node(key) ?: return NOT_ON_SCREEN
        if (!node.isEnabled) return DISABLED
        // A number can name an element that is no slider, such as a list, whose scroll action would move it instead.
        val range = node.rangeInfo ?: return ActionResult.Failed("It isn't a slider.")
        val step = if (increase) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val sent = tracker.now()
        if (node.offers(step) && node.perform(step)) return settled(ActionMethod.ACTION, sent)
        if (node.offers(SET_PROGRESS)) {
            // A range of whole numbers that has fewer than 20 steps would round a twentieth back to the same value.
            val change = ((range.max - range.min) / SLIDER_STEPS).let {
                if (range.type == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT) maxOf(1f, it) else it
            }
            val value = (range.current + if (increase) change else -change).coerceIn(range.min, range.max)
            if (value != range.current) {
                val arguments = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value) }
                val progressSent = tracker.now()
                return if (node.perform(SET_PROGRESS, arguments)) {
                    settled(ActionMethod.ACTION, progressSent)
                } else {
                    ActionResult.Failed("The slider didn't move.")
                }
            }
        }
        // Apps offer a step's action only while the slider can move that way.
        return ActionResult.Failed(if (increase) "The slider is at its highest." else "The slider is at its lowest.")
    }

    /**
     * Puts the slider with [key] at [percent] of its range (design D19 of sub-project 6): first as a finger does, with a
     * press on its track at the place of `min + percent ÷ 100 × (max − min)`, rounded for a range of whole numbers, and,
     * when that missed, a drag from where the finger lifted by the rest of the way ([pressSlider]), because some apps take
     * a slider's value only at the end of a touch, as One UI's Font size does (plan 9C, Task 22), and Android 14 and later
     * keep a SeekBar's thumb still under a second press beside it (release 1.2.3); when the strokes do not
     * set it, with its set-progress action at that value, or else with its scroll-forward and scroll-backward steps toward
     * it, reading the range again after each step, at most [MAX_SLIDER_STEPS] steps, stopping at the step that comes
     * closest. It then reads the value back, also after Android refused the action, and
     * answers as [SliderMath.readBack] says: [ActionResult.Done] when [SliderPercent.holds] or at the whole
     * number nearest to [percent], "The slider stopped at N %." or "The slider didn't move." otherwise, and
     * [ActionResult.GONE] when the slider left the screen. Its actions are Kestrel's own, which the touch watcher's rules
     * cover as they cover a tap. [expected] checks the element with [key] as [tap] does. The instant commands' [adjust]
     * stays as it is.
     */
    suspend fun setSlider(key: String, percent: Int, expected: ((ScreenElement) -> Boolean)? = null): ActionResult {
        cardOpen()?.let { return it }
        val live = snapshots.current()
        refused(live.snapshot, key, expected)?.let { return it }
        val node = live.node(key) ?: return NOT_ON_SCREEN
        if (!node.isEnabled) return DISABLED
        val range = node.rangeInfo ?: return SliderMath.NOT_A_SLIDER
        val integer = range.type == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT
        val target = SliderMath.value(range.min, range.max, percent, integer)
        val element = live.snapshot.element(key) ?: return NOT_ON_SCREEN
        val pressed = pressSlider(node, element, live.snapshot.coversAbove(element.windowId), range.min, range.max, target, integer, percent)
        if (pressed.set) return ActionResult.Done(ActionMethod.ACTION)
        val slider = pressed.node ?: return ActionResult.GONE
        val sent = tracker.now()
        val moved = if (slider.offers(SET_PROGRESS)) {
            val arguments = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target) }
            slider.perform(SET_PROGRESS, arguments)
        } else {
            stepToward(slider, target)
        }
        if (moved) settled(ActionMethod.ACTION, sent)
        val gone = !slider.refresh()
        val after = if (gone) null else slider.rangeInfo?.let { SliderMath.Range(it.min, it.max, it.current, it.type == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT) }
        return SliderMath.readBack(gone, after, percent, moved)
    }

    /**
     * Sets the slider [node], the element [slider], as a finger does, with [SliderMath.Strokes] on its track where [covers]
     * leave it uncovered: a press at the place of [target], and when that missed, a drag from where the finger lifted by the
     * rest of the way, which moves the thumb also where Android keeps it under a finger that lands on it (release 1.2.3).
     * A slider already at [target] gets no stroke. It is set when the value read back counts as set to [percent]
     * ([SliderMath.readBack]). An app that rebuilds its screen at the change, as Settings does for a new font scale, has a
     * new node for the slider ([rebuilt]). Otherwise the answer holds the slider's node as it is now for set-progress, or
     * none when the slider has left the screen.
     */
    private suspend fun pressSlider(
        node: AccessibilityNodeInfo,
        slider: ScreenElement,
        covers: List<IntRect>,
        min: Float,
        max: Float,
        target: Float,
        integer: Boolean,
        percent: Int,
    ): SliderPress {
        val bounds = slider.bounds
        if (bounds.isEmpty || !(max > min)) return SliderPress(false, node)
        var live = node
        val before = live.rangeInfo?.current ?: return SliderPress(false, live)
        if (abs(before - target) <= (max - min) * EXACT) return SliderPress(true, live)
        val strokes = SliderMath.Strokes(bounds.left, bounds.width, min, max, target)
        var stroke: SliderMath.Stroke? = strokes.first()
        var now = before
        while (stroke != null) {
            val y = Uncovered.line(bounds, covers, stroke.fromX, stroke.toX) ?: return SliderPress(false, live)
            val from = ScreenPoint(stroke.fromX, y)
            val to = ScreenPoint(stroke.toX, y)
            val made = gesture(listOf(from, to)) { arrayOf(if (from == to) Gestures.tap(from.x, from.y) else Gestures.swipe(from, to)) }
            if (made !is ActionResult.Done) return SliderPress(false, live)
            live = if (live.refresh()) live else rebuilt(slider) ?: return SliderPress(false, null)
            val last = now
            now = live.rangeInfo?.current ?: return SliderPress(false, live)
            if (abs(now - target) <= (max - min) * EXACT) return SliderPress(true, live)
            stroke = if (stroke.fromX == stroke.toX) strokes.drag(stroke, last, now) else null
        }
        return SliderPress(SliderMath.readBack(false, SliderMath.Range(min, max, now, integer), percent, moved = true) is ActionResult.Done, live)
    }

    /**
     * The node of [slider] on a fresh snapshot after its app rebuilt the screen: the slider of its package and view ID in
     * its place, or else the only such slider, because a larger font moves it; null when there is none.
     */
    private suspend fun rebuilt(slider: ScreenElement): AccessibilityNodeInfo? {
        snapshots.invalidate()
        val fresh = snapshots.current()
        val same = fresh.snapshot.elements.filter { it.slider && it.packageName == slider.packageName && it.viewId == slider.viewId }
        val again = same.firstOrNull { it.bounds == slider.bounds } ?: same.singleOrNull() ?: return null
        return fresh.node(again.key)
    }

    /** Whether [pressSlider] set the slider, and the slider's node as it is now, or null when it has left the screen. */
    private class SliderPress(val set: Boolean, val node: AccessibilityNodeInfo?)

    /**
     * Moves a slider without set-progress one step at a time toward [target]; a step that went past it is taken back when
     * that comes closer. False when it could not take a first step.
     */
    private suspend fun stepToward(node: AccessibilityNodeInfo, target: Float): Boolean {
        var last = node.rangeInfo?.current ?: return false
        var moved = false
        repeat(MAX_SLIDER_STEPS) {
            val step = when {
                target > last -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                target < last -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                else -> return true
            }
            if (!node.offers(step) || !node.perform(step)) return moved
            moved = true
            delay(SLIDER_STEP_MILLIS)
            if (!node.refresh()) return true
            val now = node.rangeInfo?.current ?: return true
            if (abs(now - target) >= abs(last - target)) {
                val back = if (step == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                if (abs(now - target) > abs(last - target) && node.offers(back)) node.perform(back)
                return true
            }
            last = now
        }
        return true
    }

    /**
     * Expands the element with [key] with its expand action, or else taps it, as most rows that open and close allow. In
     * SystemUI it never taps, because a tap on a notification opens its app. [expected] checks the element with [key] as
     * [tap] does.
     */
    suspend fun expand(key: String, expected: ((ScreenElement) -> Boolean)? = null): ActionResult =
        expandOrCollapse(key, AccessibilityNodeInfo.ACTION_EXPAND, expected)

    /** Collapses the element with [key], in the same way as [expand]. */
    suspend fun collapse(key: String, expected: ((ScreenElement) -> Boolean)? = null): ActionResult =
        expandOrCollapse(key, AccessibilityNodeInfo.ACTION_COLLAPSE, expected)

    private suspend fun expandOrCollapse(key: String, action: Int, expected: ((ScreenElement) -> Boolean)?): ActionResult {
        cardOpen()?.let { return it }
        val live = snapshots.current()
        refused(live.snapshot, key, expected)?.let { return it }
        val element = live.snapshot.element(key) ?: return NOT_ON_SCREEN
        val node = live.node(key) ?: return NOT_ON_SCREEN
        if (!node.isEnabled) return DISABLED
        val sent = tracker.now()
        if (node.offers(action) && node.perform(action)) return settled(ActionMethod.ACTION, sent)
        val expanding = action == AccessibilityNodeInfo.ACTION_EXPAND
        // An element that offers only the other action is already as the owner wants it: a tap would toggle it back.
        val other = if (expanding) AccessibilityNodeInfo.ACTION_COLLAPSE else AccessibilityNodeInfo.ACTION_EXPAND
        if (node.offers(other)) return ActionResult.Failed(if (expanding) "It's already expanded." else "It's already collapsed.")
        if (element.packageName == SystemUiIds.PACKAGE) return ActionResult.Failed(if (expanding) "It can't expand." else "It can't collapse.")
        return tap(key, expected)
    }

    /**
     * Dismisses the element with [key] with its dismiss action (design spec, Appendix A). In SystemUI's notification shade
     * a notification that offers none is swiped away ([swipeAway]). Anywhere else Kestrel never swipes sideways on its
     * own, because a sideways swipe across a row can archive a message or start a call (section 9.3). [expected] checks
     * the element with [key] as [tap] does.
     */
    suspend fun dismiss(key: String, expected: ((ScreenElement) -> Boolean)? = null): ActionResult {
        cardOpen()?.let { return it }
        val live = snapshots.current()
        refused(live.snapshot, key, expected)?.let { return it }
        val element = live.snapshot.element(key) ?: return NOT_ON_SCREEN
        val node = live.node(key) ?: return NOT_ON_SCREEN
        if (!node.isEnabled) return DISABLED
        val sent = tracker.now()
        if (node.offers(AccessibilityNodeInfo.ACTION_DISMISS) && node.perform(AccessibilityNodeInfo.ACTION_DISMISS)) {
            return settled(ActionMethod.ACTION, sent)
        }
        return if (element.notificationRow) swipeAway(key, expected) else NOT_DISMISSIBLE
    }

    /**
     * Swipes the notification with [key] in SystemUI's notification shade sideways across 80% of its width, as a finger
     * dismisses it, along the line nearest to its middle that the windows above, such as the navigation bar, leave
     * uncovered, and fails when they cover every such line. It swipes nothing else (design spec, section 9.3). [expected]
     * checks the element with [key] as [tap] does.
     */
    suspend fun swipeAway(key: String, expected: ((ScreenElement) -> Boolean)? = null): ActionResult {
        val snapshot = snapshots.current().snapshot
        refused(snapshot, key, expected)?.let { return it }
        val element = snapshot.element(key) ?: return NOT_ON_SCREEN
        if (!element.notificationRow) return NOT_DISMISSIBLE
        val bounds = element.bounds
        val fromX = bounds.left + bounds.width / 10
        val toX = bounds.right - 1 - bounds.width / 10
        val y = Uncovered.line(bounds, snapshot.coversAbove(element.windowId), fromX, toX) ?: return ActionResult.COVERED
        val from = ScreenPoint(fromX, y)
        val to = ScreenPoint(toX, y)
        return gesture(listOf(from, to)) { arrayOf(Gestures.swipe(from, to)) }
    }

    /** Why the element with [key] in [snapshot] is not one to act on: it is missing, or [expected] refuses it. */
    private fun refused(snapshot: ScreenSnapshot, key: String, expected: ((ScreenElement) -> Boolean)?): ActionResult? {
        val element = snapshot.element(key) ?: return NOT_ON_SCREEN
        return if (expected != null && !expected(element)) ActionResult.CHANGED else null
    }

    /**
     * Whether the element is a notification row in SystemUI's shade: one that offers expand or collapse. A View reports
     * a class that Android knows, such as `FrameLayout`, so the class cannot tell a row, and a Quick Settings tile, the
     * media player or a button of the power menu offers neither action.
     */
    private val ScreenElement.notificationRow: Boolean
        get() = packageName == SystemUiIds.PACKAGE && (ElementAction.EXPAND in actions || ElementAction.COLLAPSE in actions)

    /** How many times Android's magnification enlarges the screen; 1 when it does not. */
    val zoomScale: Float get() = service.magnificationController.magnificationConfig?.scale ?: 1f

    /** Magnifies the whole screen [scale] times around a point, with Android's magnification (design spec, section 9.3). */
    suspend fun zoom(scale: Float, centerX: Int, centerY: Int): ActionResult {
        val config = MagnificationConfig.Builder()
            .setMode(MagnificationConfig.MAGNIFICATION_MODE_FULLSCREEN)
            .setScale(scale)
            .setCenterX(centerX.toFloat())
            .setCenterY(centerY.toFloat())
            .build()
        return magnified(ActionResult.Failed("Android refused to magnify the screen.")) {
            service.magnificationController.setMagnificationConfig(config, false)
        }
    }

    suspend fun resetZoom(): ActionResult =
        magnified(ActionResult.Failed("Android refused to reset the magnification.")) {
            service.magnificationController.resetCurrentMagnification(false)
        }

    /**
     * Magnification moves every element on the screen, and Android sends no accessibility event for it, so Kestrel
     * reports the change to the tracker itself: snapshots are built anew, and the numbers and labels follow the
     * elements. It reports it again after the wait, because a snapshot built during the wait may still show the old
     * positions.
     *
     * Before the second report, Kestrel also clears Android's node cache in its own process. Android clears that cache
     * when the magnification changes, but before the window manager uses the new magnification, so a read at that
     * moment puts the old positions back. A change of scale while the screen is already magnified adds no window, so
     * no later event clears the cache, and every snapshot would keep the old positions.
     */
    private suspend fun magnified(refused: ActionResult, change: () -> Boolean): ActionResult =
        changeMagnification(change, refused, tracker, { sent -> settled(ActionMethod.MAGNIFICATION, sent) }) {
            service.clearCache()
            tracker.onScreenChanged()
        }

    /**
     * Performs Android's global [action]. After the action that closes the shade, Kestrel first waits until SystemUI has
     * animated the shade closed ([ShadeWindows.closed]), so that the action ends with the shade gone and a global action
     * right after it, such as Quick Settings, reaches SystemUI; a shade that is still listed at the wait's limit gives
     * [ActionResult.SHADE_OPEN] instead of success.
     */
    suspend fun global(action: GlobalAction): ActionResult {
        val sent = tracker.now()
        if (!service.performGlobalAction(action.id)) return action.refused
        if (action != GlobalAction.DISMISS_SHADE) return settled(ActionMethod.GLOBAL_ACTION, sent)
        val result = ShadeWindows.closed(tracker, locked(), ::shadeListed) { settled(ActionMethod.GLOBAL_ACTION, sent) }
        // Only the outcome's kind and the wait's limit, never a word of the screen.
        if (result == ActionResult.SHADE_OPEN) Log.w(TAG, "The shade was still listed ${ShadeWindows.CLOSE_MILLIS} ms after Android took its dismiss")
        return result
    }

    private fun shadeListed(): Boolean = ShadeWindows.listed(service.windows.map(::AccessibilityWindowData), displayBounds())

    private fun locked(): Boolean = service.keyguardLocked()

    private fun displayBounds(): IntRect = service.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds.toIntRect()

    /** Opens the app with [packageName] as its launcher icon would. */
    suspend fun openApp(packageName: String): ActionResult {
        val intent = service.packageManager.getLaunchIntentForPackage(packageName)
            ?: return ActionResult.Failed("No app with the package $packageName can be opened.")
        return try {
            val sent = tracker.now()
            service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            settled(ActionMethod.INTENT, sent)
        } catch (e: ActivityNotFoundException) {
            ActionResult.Failed("No app with the package $packageName can be opened.")
        } catch (e: SecurityException) {
            ActionResult.Failed("Android does not let Kestrel open $packageName.")
        }
    }

    /**
     * Starts [intent] from Kestrel's accessibility service, which Android allows while another app is in front: every
     * app, link, page or app screen that the agent's launch check allowed (plan 6B-basefix), and Kestrel's own pages for
     * the owner, such as notification access (design D11 and D12 of sub-project 5). A `file://` link fails, because
     * Android does not let an app hand one to another app.
     */
    suspend fun openIntent(intent: Intent): ActionResult = try {
        val sent = tracker.now()
        service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        settled(ActionMethod.INTENT, sent)
    } catch (e: ActivityNotFoundException) {
        ActionResult.Failed("No app can open it.")
    } catch (e: FileUriExposedException) {
        ActionResult.Failed("Android does not let Kestrel open it.")
    } catch (e: SecurityException) {
        ActionResult.Failed("Android does not let Kestrel open it.")
    }

    /**
     * Clicks the element whose content description or text is [label], in any letter case, in the windows on the screen
     * of the apps in [packages] only, such as a call's heads-up notification, the incoming-call screen over the lock
     * screen or the in-call screen (design spec, section 8.7): the element itself, or its nearest parent that handles
     * touches. An element with the label in another app's window is never clicked and never counts. Returns whether an
     * element took the click. With [ifOff], an element that is checked already, or whose parent that handles touches is,
     * counts as clicked and stays as it is, such as a speaker control that is on. It looks at no more than
     * [MAX_LABEL_NODES] elements in each window, and it keeps no text that it read.
     */
    fun clickLabelled(label: String, packages: Set<String>, ifOff: Boolean = false): Boolean {
        if (card() != null) return false
        for (window in service.windows) {
            val root = window.root ?: continue
            if (root.packageName?.toString() !in packages) continue
            val node = labelled(root, label) ?: continue
            val target = node.touchTarget(AccessibilityNodeInfo.ACTION_CLICK) ?: continue
            if (ifOff && (node.isOn() || target.node.isOn())) return true
            if (target.node.isEnabled && target.node.perform(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        return false
    }

    /**
     * The package of the app window in front of the others, such as the in-call screen once it has come to the front, or
     * null while the screen shows no app window that Kestrel can read. Android lists the windows from the top down.
     */
    fun frontApp(): String? {
        val front = service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        return front?.root?.packageName?.toString()
    }

    // Android 16 replaced the yes-or-no checked state with one that can also be "partly checked".
    private fun AccessibilityNodeInfo.isOn(): Boolean =
        if (Build.VERSION.SDK_INT >= 36) {
            checked == AccessibilityNodeInfo.CHECKED_STATE_TRUE
        } else {
            @Suppress("DEPRECATION")
            isChecked
        }

    /** The first visible node below [root], breadth first, whose content description or text is [label]. */
    private fun labelled(root: AccessibilityNodeInfo, label: String): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_LABEL_NODES) {
            val node = queue.removeFirst()
            seen++
            val named = node.contentDescription?.toString()?.trim().equals(label, ignoreCase = true) ||
                node.text?.toString()?.trim().equals(label, ignoreCase = true)
            if (named && node.isVisibleToUser) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::addLast)
        }
        return null
    }

    private suspend fun press(
        key: String,
        action: Int,
        fallback: (Int, Int) -> GestureDescription,
        expected: ((ScreenElement) -> Boolean)?,
        policy: PressPolicy,
        guard: ((ScreenSnapshot) -> Boolean)?,
        dispatch: PressDispatch?,
    ): ActionResult {
        cardOpen()?.let { return it }
        val live = snapshots.current()
        refused(live.snapshot, key, expected)?.let { return it }
        if (guard != null && !guard(live.snapshot)) return ActionResult.CHANGED
        val node = live.node(key) ?: return NOT_ON_SCREEN
        val windowId = live.snapshot.element(key)?.windowId
        // Gecko's long click does nothing and answers true (r57), so a long press on a Firefox page is always a gesture,
        // where the node is now, as below; a node that has gone or is hidden is looked for again.
        val gecko = action == AccessibilityNodeInfo.ACTION_LONG_CLICK && node.firefoxPage(live.snapshot.element(key)?.packageName) != null
        if (gecko && node.refresh() && node.isVisibleToUser) {
            val bounds = node.screenBounds()
            if (!bounds.isEmpty) return pressed(fallbackAt(bounds, live.snapshot.coversAbove(windowId), fallback, dispatch))
        }
        val target = if (gecko) null else node.touchTarget(action)
        if (target != null && !target.node.isEnabled) return DISABLED
        if (target != null && target.node.offers(action)) {
            val sent = tracker.now()
            if (target.node.press(action, dispatch)) {
                return settled(if (target.isSelf) ActionMethod.ACTION else ActionMethod.PARENT_ACTION, sent)
            }
            // Android answered no, but some apps act all the same, so a second press could send twice (D32 item 29).
            if (policy == PressPolicy.ONCE) return ActionResult.UNCERTAIN
            return pressAgain(key, action, fallback, expected, guard, dispatch, live.snapshot, windowId, target.node, sent)
        }
        if (!gecko && node.refresh() && node.isVisibleToUser) {
            // The element is still there, but what a touch on it reaches does not offer the action: a gesture presses it.
            val bounds = node.screenBounds()
            if (!bounds.isEmpty) return pressed(fallbackAt(bounds, live.snapshot.coversAbove(windowId), fallback, dispatch))
        }
        // The node has gone or is hidden, so nothing was pressed yet: look for the element again (design spec, section
        // 14.3). The key may name another element in the fresh snapshot, so [expected] checks it again.
        snapshots.invalidate()
        val fresh = snapshots.current()
        val element = fresh.snapshot.element(key) ?: return GONE
        if (expected != null && !expected(element)) return ActionResult.CHANGED
        if (guard != null && !guard(fresh.snapshot)) return ActionResult.CHANGED
        val freshTarget = if (gecko) null else fresh.node(key)?.touchTarget(action)
        if (freshTarget != null && !freshTarget.node.isEnabled) return DISABLED
        if (freshTarget != null && freshTarget.node.offers(action)) {
            val sent = tracker.now()
            if (freshTarget.node.press(action, dispatch)) return settled(ActionMethod.RETRY_ACTION, sent)
            if (policy == PressPolicy.ONCE) return ActionResult.UNCERTAIN
            return pressAgain(key, action, fallback, expected, guard, dispatch, fresh.snapshot, element.windowId, freshTarget.node, sent)
        }
        return pressed(fallbackAt(element.bounds, fresh.snapshot.coversAbove(element.windowId), fallback, dispatch))
    }

    /**
     * The second and last press of [PressPolicy.VERIFIED] after the node [refusedNode] answered no: only when a fresh
     * snapshot, taken after the screen went quiet, shows the press's window exactly as [before] did. It taps with a gesture
     * when the node is still the view that refused, and uses the fresh node's action when the app replaced the view.
     * [refusedAt] is when the refused press went to Android.
     */
    private suspend fun pressAgain(
        key: String,
        action: Int,
        fallback: (Int, Int) -> GestureDescription,
        expected: ((ScreenElement) -> Boolean)?,
        guard: ((ScreenSnapshot) -> Boolean)?,
        dispatch: PressDispatch?,
        before: ScreenSnapshot,
        windowId: Int?,
        refusedNode: AccessibilityNodeInfo,
        refusedAt: Long,
    ): ActionResult {
        snapshots.awaitAfterAction(refusedAt)
        snapshots.invalidate()
        val fresh = snapshots.current()
        if (!Presses.unchanged(before, fresh.snapshot, windowId)) return ActionResult.UNCERTAIN
        val element = fresh.snapshot.element(key) ?: return ActionResult.UNCERTAIN
        if (expected != null && !expected(element)) return ActionResult.CHANGED
        if (guard != null && !guard(fresh.snapshot)) return ActionResult.CHANGED
        val freshTarget = fresh.node(key)?.touchTarget(action)
        if (freshTarget != null && freshTarget.node.isEnabled && freshTarget.node.offers(action) && freshTarget.node != refusedNode) {
            val sent = tracker.now()
            return if (freshTarget.node.press(action, dispatch)) settled(ActionMethod.RETRY_ACTION, sent) else ActionResult.UNCERTAIN
        }
        return pressed(fallbackAt(element.bounds, fresh.snapshot.coversAbove(element.windowId), fallback, dispatch))
    }

    /** A pressing gesture whose end Android did not report may still have pressed (design D32 item 29 of sub-project 5). */
    private fun pressed(result: ActionResult): ActionResult = if (result == GESTURE_TIMED_OUT) ActionResult.UNCERTAIN else result

    /** A fallback gesture on the part of [bounds] that the windows above leave uncovered. */
    private suspend fun fallbackAt(
        bounds: IntRect,
        covers: List<IntRect>,
        build: (Int, Int) -> GestureDescription,
        dispatch: PressDispatch?,
    ): ActionResult {
        val point = Uncovered.point(bounds, covers) ?: return ActionResult.COVERED
        return gestureAt(point, build, dispatch)
    }

    /** Focuses the field, waits until it connects to Kestrel's input method, and replaces its text. */
    private suspend fun typeWithInputMethod(element: ScreenElement, node: AccessibilityNodeInfo, text: String): ActionResult {
        val inputMethod = service.inputMethod ?: return ActionResult.Failed("Kestrel's input method is not available.")
        val before = withContext(Dispatchers.Main) { inputMethod.currentInputEditorInfo }
        val wasFocused = node.isFocused
        if (!wasFocused && !node.perform(AccessibilityNodeInfo.ACTION_FOCUS)) node.perform(AccessibilityNodeInfo.ACTION_CLICK)
        val connection = withContext(Dispatchers.Main) {
            tracker.awaitValue(INPUT_START_MILLIS, POLL_MILLIS) {
                val editor = inputMethod.currentInputEditorInfo
                val started = inputMethod.currentInputStarted && editor?.packageName == element.packageName &&
                    (wasFocused || editor !== before)
                if (started) inputMethod.currentInputConnection else null
            }
        } ?: return ActionResult.Failed("The text field did not connect to Kestrel's input method.")
        // If the app has moved the focus to another field, the input would replace that field's text instead.
        if (!(node.refresh() && node.isFocused)) return ActionResult.Failed("The text field lost the focus.")
        // The input method's typing is Kestrel's own action, so its text change never counts as the owner's (design D19 of sub-project 5).
        own.begin()
        try {
            val sent = tracker.now()
            withContext(Dispatchers.Main) {
                connection.performContextMenuAction(android.R.id.selectAll)
                connection.commitText(text, 1, null)
            }
            return if (node.shows(text, element.password)) {
                typed(ActionMethod.INPUT_METHOD, sent)
            } else {
                ActionResult.Failed("The text field did not take the text.")
            }
        } finally {
            own.end()
        }
    }

    private suspend fun gestureAt(point: ScreenPoint, build: (Int, Int) -> GestureDescription, dispatch: PressDispatch? = null): ActionResult =
        gesture(listOf(point), dispatch) { arrayOf(build(point.x, point.y)) }

    /**
     * Runs the gesture that [build] makes, after checking that its [points] lie on the screen: Android's gesture builder
     * throws for a negative point, and a gesture beyond the screen's edge reaches nothing. [dispatch] learns, in
     * [GestureRunner]'s turn, the moment that the gesture goes to Android and whether Android refused it or its hand-over
     * failed. [settle] waits for the screen once the gesture has completed.
     */
    private suspend fun gesture(
        points: List<ScreenPoint>,
        dispatch: PressDispatch? = null,
        settle: suspend (Long) -> ActionResult = { settled(ActionMethod.GESTURE, it) },
        build: () -> Array<GestureDescription>,
    ): ActionResult {
        cardOpen()?.let { return it }
        val screen = displayBounds()
        if (points.any { it.x < screen.left || it.x >= screen.right || it.y < screen.top || it.y >= screen.bottom }) {
            return OFF_SCREEN
        }
        val strokes = build()
        val sent = tracker.now()
        own.begin()
        val outcome = try {
            gestures.perform(*strokes, press = dispatch)
        } finally {
            own.end()
        }
        return when (outcome) {
            GestureOutcome.COMPLETED -> settle(sent)
            GestureOutcome.CANCELLED -> {
                // On Android 13 to 15 only a touch on the screen cancels Kestrel's gesture: the owner's (design D19 of sub-project 5).
                own.gestureCancelled()
                ActionResult.Failed("A touch on the screen cancelled the gesture.")
            }
            GestureOutcome.REJECTED -> ActionResult.Failed("Android refused the gesture.")
            GestureOutcome.TIMED_OUT -> GESTURE_TIMED_OUT
        }
    }

    /**
     * Waits until the screen has been quiet after the action, within the command's `QuietBudget` (design spec, section
     * 9.3). Call it right after the action, with [sent], the tracker's time right before the action went to Android: the
     * quiet time counts from the call, so that it cannot run out before the app has reacted, and the app's first reaction
     * counts from [sent], so that one that came during a gesture or a read-back of the field is not missed. Gestures call
     * it once the finger has been lifted.
     */
    private suspend fun settled(method: ActionMethod, sent: Long): ActionResult {
        awaitSettled(sent)
        return ActionResult.Done(method)
    }

    // [settled]'s wait after the agent typed into a field, which gives the app time to react to the text before the agent's next
    // observation (SnapshotCache.awaitAfterEdit): only the agent types with setText.
    private suspend fun typed(method: ActionMethod, sent: Long): ActionResult {
        awaitSettled(sent, Editor.AGENT)
        return ActionResult.Done(method)
    }

    // The wait of [settled] and [typed]: whether the screen went quiet within the command's budget.
    private suspend fun awaitSettled(sent: Long, edit: Editor? = null): Boolean {
        // The settle wait belongs to the action, so that no event of it counts as the owner's (design D19 of sub-project 5).
        own.begin()
        try {
            return if (edit != null) snapshots.awaitAfterEdit(sent, edit) else snapshots.awaitAfterAction(sent)
        } finally {
            own.end()
        }
    }

    /**
     * Whether the field shows [expected] after a short wait. A password field shows only dots, so for it the
     * action's own result has to do.
     */
    private suspend fun AccessibilityNodeInfo.shows(expected: String, password: Boolean): Boolean {
        if (password) return true
        return tracker.awaitCondition(READ_BACK_MILLIS, POLL_MILLIS) { refresh() && shownText().orEmpty() == expected }
    }

    private class Target(val node: AccessibilityNodeInfo, val isSelf: Boolean, val action: Int? = null)

    /**
     * The node that a scroll of this node in [direction] moves, this node or one of its parents up to [MAX_PARENT_DEPTH] levels,
     * with the action that scrolls it, by [ScrollActions.resolve]; null when nothing scrolls that way.
     */
    private fun AccessibilityNodeInfo.scrolling(direction: ScrollDirection): Target? {
        val chain = generateSequence(this) { it.parent }.take(MAX_PARENT_DEPTH + 1).toList()
        val resolved = ScrollActions.resolve(chain.map { it.scrollCandidate() }, direction) ?: return null
        return Target(chain[resolved.index], isSelf = resolved.index == 0, resolved.action)
    }

    /** This node or its nearest parent, up to [MAX_PARENT_DEPTH] levels up, that [matches]. */
    private fun AccessibilityNodeInfo.selfOrParent(matches: (AccessibilityNodeInfo) -> Boolean): Target? {
        var current: AccessibilityNodeInfo? = this
        var depth = 0
        while (current != null && depth <= MAX_PARENT_DEPTH) {
            if (matches(current)) return Target(current, isSelf = depth == 0)
            current = current.parent
            depth++
        }
        return null
    }

    /**
     * The element's node or its nearest parent that handles touches. A finger's touch stops at that view even when it
     * is disabled, so Kestrel's action stops there too.
     */
    private fun AccessibilityNodeInfo.touchTarget(action: Int): Target? =
        selfOrParent { it.isClickable || it.isLongClickable || it.offers(action) }

    private fun AccessibilityNodeInfo.offers(action: Int): Boolean = actionList.any { it.id == action }

    /**
     * Performs [action] on this node as one of Kestrel's own actions, so that the touch watcher can tell its echo from the
     * owner's finger (design D19 of sub-project 5), and gives Android's answer.
     */
    private fun AccessibilityNodeInfo.perform(action: Int, arguments: Bundle? = null, kind: OwnActions.Kind = OwnActions.kindOf(action)): Boolean =
        own.node(kind) { performAction(action, arguments) }

    /**
     * Presses this node with [action], as [perform] does, right after [dispatch]'s step: [tap]'s press as Android gets it.
     * An answer of no keeps the step, because some apps act all the same (D32 item 29).
     */
    private fun AccessibilityNodeInfo.press(action: Int, dispatch: PressDispatch?): Boolean {
        dispatch?.dispatching()
        return perform(action)
    }

    /** [ActionResult.CARD_OPEN] while Kestrel's confirmation card shows, so that no action of Kestrel's can reach it. */
    private fun cardOpen(): ActionResult? = if (card() != null) ActionResult.CARD_OPEN else null

    /** The windows above [windowId], and the confirmation card, which snapshots leave out but a gesture would reach. */
    private fun ScreenSnapshot.coversAbove(windowId: Int?): List<IntRect> = windowsAbove(windowId) + listOfNotNull(card())

    /** The first action that scrolls this node in [direction], if the node offers one and is enabled. */
    private fun AccessibilityNodeInfo.scrollAction(direction: ScrollDirection): Int? =
        ScrollActions.resolve(listOf(scrollCandidate()), direction)?.action

    /** Whether a swipe in [direction] may cross this list (see [ScrollActions.movesAlong]). */
    private fun AccessibilityNodeInfo.movesAlong(direction: ScrollDirection): Boolean =
        ScrollActions.movesAlong(scrollAxis(offeredActions()), direction)

    private fun AccessibilityNodeInfo.scrollCandidate(): ScrollActions.Candidate {
        val offered = offeredActions()
        return ScrollActions.Candidate(isEnabled, isScrollable, offered, scrollAxis(offered))
    }

    private fun AccessibilityNodeInfo.offeredActions(): Set<Int> = actionList.mapTo(HashSet()) { it.id }

    /** The root of the Firefox page that holds this node of [packageName]'s window, or null outside Firefox's pages. */
    private fun AccessibilityNodeInfo.firefoxPage(packageName: String?): AccessibilityNodeInfo? =
        if (packageName in FirefoxPages.PACKAGES) selfOrParent { it.className?.toString() == FirefoxPages.WEB_ROOT }?.node else null

    private fun AccessibilityNodeInfo.scrollAxis(offered: Set<Int>): ScrollAxis =
        ScrollActions.axis(offered, className?.toString(), collectionInfo?.rowCount, collectionInfo?.columnCount)

    private fun AccessibilityNodeInfo.screenBounds(): IntRect = Rect().also(::getBoundsInScreen).let {
        IntRect(it.left, it.top, it.right, it.bottom)
    }

    /**
     * The list to scroll when the owner names none: in the top app window that has a list, the largest list that can
     * scroll in [direction], or else the largest that moves along that axis, or else the largest list. The snapshot
     * lists its windows from the top down.
     */
    private fun LiveSnapshot.scrollableFor(direction: ScrollDirection): ScreenElement? {
        for (window in snapshot.windows.filter { it.kind == WindowKind.APPLICATION }) {
            val lists = snapshot.elements.filter { it.scrollable && it.enabled && it.windowId == window.id }
            if (lists.isEmpty()) continue
            val canScroll = lists.filter { node(it.key)?.scrollAction(direction) != null }
            val alongTheAxis = lists.filter { node(it.key)?.movesAlong(direction) == true }
            return canScroll.ifEmpty { alongTheAxis }.ifEmpty { lists }.maxByOrNull { it.bounds.width.toLong() * it.bounds.height }
        }
        return null
    }

    private companion object {
        const val TAG = "KestrelScreen"
        const val MAX_PARENT_DEPTH = 20

        // A call's screens have a few dozen elements; the limit keeps a search of a large window short.
        const val MAX_LABEL_NODES = 2_000
        val NOT_ON_SCREEN = ActionResult.Failed("It isn't on the screen.")
        val DISABLED = ActionResult.Failed("It's disabled.")
        val GONE = ActionResult.GONE
        val OFF_SCREEN = ActionResult.Failed("The point is outside the screen.")
        val NOT_DISMISSIBLE = ActionResult.Failed("I can't dismiss it.")
        val GESTURE_TIMED_OUT = ActionResult.Failed("Android did not report the end of the gesture.")
        val SET_PROGRESS = AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
        const val SLIDER_STEPS = 20f
        const val MAX_SLIDER_STEPS = 100
        const val SLIDER_STEP_MILLIS = 50L

        // A press that put the slider at the value itself, as a fraction of its range.
        const val EXACT = 0.001f
        const val INPUT_START_MILLIS = 2_000L

        // Five reads of a field's text, 50 ms apart.
        const val READ_BACK_MILLIS = 200L
        const val POLL_MILLIS = 50L
    }
}
