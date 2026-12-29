package dev.kestrel.screen.act

import android.os.Bundle
import android.view.KeyCharacterMap
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.serialization.Serializable

/**
 * Whether the touch watcher sees the owner's finger on a device ([A]), or whether Kestrel also needs spec 14.1's fallback
 * of the screen events that it did not cause ([B]). The A71's first sitting chooses it (design D19 of sub-project 5).
 */
@Serializable
enum class TouchBranch { A, B }

/** How Kestrel finds the owner's touch on a device, which the debug hook `agent-touch-source` stores per device. */
@Serializable
data class TouchSource(val branch: TouchBranch = TouchBranch.A)

/** What made a touch that reached the watcher, as the event itself tells. */
enum class TouchOrigin {
    /** An input device that a person touches. */
    FINGER,

    /** Android's virtual input device without a tool: a gesture of an accessibility service, such as Kestrel's. */
    GESTURE,

    /** Android's virtual input device with a tool: what adb or a program such as scrcpy injects, perhaps for a person. */
    INJECTED,

    /**
     * No touch, but Android's note that an accessibility service clicked an element ([OwnActions]): an event of device 0,
     * which no input device has, without a tool, which every real touch names.
     */
    CLICK_NOTE,

    /** No input event: a signal of branch B, or a gesture of Kestrel's that a touch cancelled. */
    SIGNAL,
}

/**
 * One touch that the watcher saw, as [OwnActions] classified it: whether it is the [owner]'s, its input [deviceId] (or
 * [OwnActions.SIGNAL_DEVICE] for a signal without a touch), [source], [toolType] and [flags], and the time since Kestrel's
 * last node action returned ([sinceNodeActionMillis], null when none ran while the watcher ran). With it come times only,
 * which the debug hooks read: how long after the event was made the watcher got it ([lagMillis], null for a signal), and
 * for the note of a click of Kestrel's how long after the click returned the note was made ([afterReturnMillis], null when
 * the click had not returned yet). It holds no screen content.
 */
data class Touch(
    val owner: Boolean,
    val deviceId: Int,
    val source: Int,
    val toolType: Int,
    val flags: Int,
    val sinceNodeActionMillis: Long?,
    val lagMillis: Long? = null,
    val afterReturnMillis: Long? = null,
) {
    val origin: TouchOrigin get() = originOf(deviceId, toolType)

    companion object {
        // The device of an event that no input device made (InputEvent.getDeviceId).
        private const val NO_DEVICE = 0

        internal fun originOf(deviceId: Int, toolType: Int): TouchOrigin = when {
            deviceId == OwnActions.SIGNAL_DEVICE -> TouchOrigin.SIGNAL
            deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD && toolType == MotionEvent.TOOL_TYPE_UNKNOWN -> TouchOrigin.GESTURE
            deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD -> TouchOrigin.INJECTED
            deviceId == NO_DEVICE && toolType == MotionEvent.TOOL_TYPE_UNKNOWN -> TouchOrigin.CLICK_NOTE
            else -> TouchOrigin.FINGER
        }
    }
}

/**
 * Kestrel's own actions while the touch watcher runs (design D19 of sub-project 5): `ScreenActions` reports each node
 * action, gesture and settle wait here, and the watcher asks [classify] about each touch.
 *
 * Android tells a window that watches for touches outside it about each click or long click that an accessibility service
 * performs, before the app answers (`AccessibilityWindowManager.notifyOutsideTouch`, the same from Android 13 on). It
 * makes the event for this [TouchOrigin.CLICK_NOTE] on the window's own main thread, when that thread gets to it, so the
 * event's time says nothing about when the click was, and a busy main thread makes the note of Kestrel's click late. So
 * the note is matched by what it is and never by its time: each click of Kestrel's takes one note, whenever it comes
 * within [NOTE_MILLIS]. A note without a click of Kestrel's is a click that the owner made through another accessibility
 * service. A finger's touch is always the owner's and takes no note. So every action on a node goes through [perform],
 * the one place that calls `performAction` (`NodeActionSourcesTest`).
 *
 * [busy] tells `OwnerSignal` that Kestrel is acting or settling. Any thread may call it.
 */
class OwnActions internal constructor(private val clock: () -> Long, private val sdk: Int) {
    enum class Kind { CLICK, LONG_CLICK, SCROLL, SET_TEXT, FOCUS, OTHER }

    @Volatile
    var source: TouchSource = TouchSource()

    /** Where a touch of the owner's that no input event carries goes: the watcher's report. */
    @Volatile
    internal var report: (Touch) -> Unit = {}

    // A click of Kestrel's whose note has not come yet, until [until] once its call has returned.
    private class Click {
        var returnedAt: Long? = null
        var until = Long.MAX_VALUE
    }

    private val lock = Any()
    private val clicks = ArrayDeque<Click>()
    private var acting = 0
    private var quietFrom = Long.MIN_VALUE
    private var lastNodeAction: Long? = null
    private var watching = false

    /**
     * The watcher's window came (true) or went. A new window gets no note of an earlier click, so either forgets them; a
     * window that stays still gets them, so starting a running watcher again changes nothing.
     */
    internal fun watching(on: Boolean) = synchronized(lock) {
        if (on == watching) return@synchronized
        watching = on
        clicks.clear()
        if (!on) lastNodeAction = null
    }

    /** Performs [action] on [target] as Kestrel's own, and gives Android's answer. [kind] names it when the action's ID does not. */
    fun perform(target: AccessibilityNodeInfo, action: Int, arguments: Bundle? = null, kind: Kind = kindOf(action)): Boolean =
        node(kind) { target.performAction(action, arguments) }

    /**
     * Runs [perform], a node action of [kind], as Kestrel's own, and returns its answer. A click that the app refuses
     * makes a note too, but one that Android could not give to an app may make none, so a refused click waits for its note
     * only [REFUSED_NOTE_MILLIS]; a call that throws makes none.
     */
    internal fun node(kind: Kind, perform: () -> Boolean): Boolean {
        val click = synchronized(lock) {
            acting++
            forgetLate(clock())
            if (watching && kind in NOTED) Click().also { clicks += it } else null
        }
        var returned = false
        var accepted = false
        try {
            accepted = perform()
            returned = true
            return accepted
        } finally {
            synchronized(lock) {
                val now = clock()
                if (click != null) {
                    click.returnedAt = now
                    click.until = now + if (accepted) NOTE_MILLIS else REFUSED_NOTE_MILLIS
                    if (!returned) clicks.remove(click)
                }
                if (watching) lastNodeAction = now
                stopped(now)
            }
        }
    }

    /** A gesture or a settle wait of Kestrel's begins; each [begin] needs its [end]. */
    internal fun begin() = synchronized(lock) { acting++ }

    internal fun end() = synchronized(lock) { stopped(clock()) }

    private fun stopped(now: Long) {
        acting--
        quietFrom = maxOf(quietFrom, now + OWN_WINDOW_TAIL_MILLIS)
    }

    /** Whether Kestrel acts now, or acted less than [OWN_WINDOW_TAIL_MILLIS] ago. */
    internal fun busy(): Boolean = synchronized(lock) { acting > 0 || clock() < quietFrom }

    /**
     * Classifies a touch that starts outside the watcher's window, whose event was made at [eventTime] on [clock]'s scale;
     * [gestureRunning] tells whether one of Kestrel's gestures ran at that time.
     */
    internal fun classify(deviceId: Int, inputSource: Int, toolType: Int, flags: Int, gestureRunning: Boolean, eventTime: Long): Touch = synchronized(lock) {
        val now = clock()
        val at = minOf(eventTime, now)
        val origin = Touch.originOf(deviceId, toolType)
        val click = if (origin == TouchOrigin.CLICK_NOTE) clickOfNote(now) else null
        val ownGesture = origin == TouchOrigin.GESTURE && gestureRunning
        Touch(
            owner = click == null && !ownGesture,
            deviceId = deviceId,
            source = inputSource,
            toolType = toolType,
            flags = flags,
            sinceNodeActionMillis = lastNodeAction?.let { now - it },
            lagMillis = now - at,
            afterReturnMillis = click?.returnedAt?.let { at - it },
        )
    }

    // The click of Kestrel's that a note at [now] belongs to, or null when it is another service's. The newest one, so that
    // an older click whose note never came keeps its own end instead of passing its place on to each later click.
    private fun clickOfNote(now: Long): Click? {
        forgetLate(now)
        return clicks.removeLastOrNull()
    }

    private fun forgetLate(now: Long) = clicks.removeAll { it.until < now }

    /**
     * One of Kestrel's gestures ended as cancelled: on Android 13 to 15 only a touch on the screen does that, so it counts
     * as the owner's touch on both branches (design D19 of sub-project 5; B35).
     */
    internal fun gestureCancelled() {
        val watched = synchronized(lock) { watching }
        if (watched && sdk <= LAST_CANCELLING_SDK) report(signal())
    }

    override fun toString(): String = "OwnActions(source=$source, clicks=${synchronized(lock) { clicks.size }})"

    companion object {
        /**
         * How long after Kestrel's click returned its note may come. It only bounds how long a click whose note Android
         * did not make could stand for another service's, so it is longer than any main thread stays busy without Android
         * calling the app hung.
         */
        const val NOTE_MILLIS = 10_000L

        /** The same for a click that the app or Android refused, longer than a busy main thread was seen to hold a note. */
        const val REFUSED_NOTE_MILLIS = 2_000L

        /** How long after an action of Kestrel's the screen's events are still its own, for `OwnerSignal`. */
        const val OWN_WINDOW_TAIL_MILLIS = 300L

        /** The device of a touch that no input event carried: a signal of branch B or a cancelled gesture. */
        const val SIGNAL_DEVICE = -2

        /** The kinds of which Android makes a note, which the probe checks. */
        private val NOTED: Set<Kind> = setOf(Kind.CLICK, Kind.LONG_CLICK)

        private const val LAST_CANCELLING_SDK = 35

        fun kindOf(action: Int): Kind = when (action) {
            AccessibilityNodeInfo.ACTION_CLICK -> Kind.CLICK
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> Kind.LONG_CLICK
            AccessibilityNodeInfo.ACTION_SET_TEXT -> Kind.SET_TEXT
            AccessibilityNodeInfo.ACTION_FOCUS -> Kind.FOCUS
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> Kind.SCROLL
            else -> Kind.OTHER
        }

        /** The owner's touch that a signal found, without an input event. */
        fun signal(): Touch = Touch(owner = true, deviceId = SIGNAL_DEVICE, source = 0, toolType = 0, flags = 0, sinceNodeActionMillis = null)
    }
}
