package dev.kestrel.screen.read

import android.view.accessibility.AccessibilityEvent

/**
 * Tells which accessibility events may start a window's slide into place: a new state of another app's window, such as
 * an app or a dialog that opens, and a window that is added, removed or moved (design spec, section 9.2), and which of
 * them only name a pane of a window ([WindowChange.PANE]). Kestrel's overlay windows, such as the feedback bar, the
 * numbers, the grid and the touch watcher, never count: their state events name [ownPackage] and the overlays' root
 * class [overlayClass], and the changes of the window list that follow name only the window, which this class then
 * remembers, the newest [MAX_OWN_WINDOWS] of them. Kestrel's settings app counts like any other app. Use it on one
 * thread, such as the main thread, which gets the accessibility events.
 */
class WindowEvents(private val ownPackage: String, private val overlayClass: String) {
    // Each overlay that Kestrel shows is a new window, and those that take no touches never fire a removal.
    private val ownWindows = ArrayDeque<Int>()

    fun change(eventType: Int, packageName: CharSequence?, className: CharSequence?, windowId: Int, windowChanges: Int, contentChanges: Int): WindowChange =
        when (eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val own = packageName?.toString() == ownPackage && className?.toString() == overlayClass
                if (own && windowId !in ownWindows) {
                    ownWindows.addLast(windowId)
                    if (ownWindows.size > MAX_OWN_WINDOWS) ownWindows.removeFirst()
                }
                when {
                    own -> WindowChange.NONE
                    contentChanges and PANES != 0 -> WindowChange.PANE
                    else -> WindowChange.WINDOW
                }
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                if (windowId in ownWindows) {
                    if (windowChanges and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0) ownWindows.remove(windowId)
                    WindowChange.NONE
                } else if (windowChanges and MOVES != 0) {
                    WindowChange.WINDOW
                } else {
                    WindowChange.NONE
                }
            }
            else -> WindowChange.NONE
        }

    private companion object {
        const val MOVES = AccessibilityEvent.WINDOWS_CHANGE_ADDED or AccessibilityEvent.WINDOWS_CHANGE_REMOVED or
            AccessibilityEvent.WINDOWS_CHANGE_BOUNDS
        const val PANES = AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED or AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED or
            AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE
        const val MAX_OWN_WINDOWS = 16
    }
}

/** What an accessibility event says about another app's window (design spec, section 9.2). */
enum class WindowChange {
    /** Nothing that may move a window. */
    NONE,

    /**
     * A pane of the window appeared, went or got a new title, as the app's own views report it: the pane's content may
     * slide within the window, which the place check sees from one read to the next, but the window stays where it is,
     * so no transition of Android's holds it at a midway point.
     */
    PANE,

    /** The window itself may move: it has a new state, or it was added, removed or moved. */
    WINDOW,
}
