package dev.kestrel.screen.read

import android.view.accessibility.AccessibilityEvent

/** Which accessibility events mean that the screen may have changed. */
object ScreenEvents {
    private const val NOT_SCREEN_CHANGES =
        AccessibilityEvent.TYPE_VIEW_HOVER_ENTER or
            AccessibilityEvent.TYPE_VIEW_HOVER_EXIT or
            AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_START or
            AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_END or
            AccessibilityEvent.TYPE_GESTURE_DETECTION_START or
            AccessibilityEvent.TYPE_GESTURE_DETECTION_END or
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START or
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_END or
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED or
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED or
            AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY or
            AccessibilityEvent.TYPE_ASSIST_READING_CONTEXT or
            AccessibilityEvent.TYPE_SPEECH_STATE_CHANGE or
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED

    // The view's own answer to Kestrel's press or focus, which Android sends 150 to 230 ms after a tap on kestrel-api37
    // whatever the press does next.
    private const val ACKNOWLEDGEMENTS =
        AccessibilityEvent.TYPE_VIEW_CLICKED or
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED or
            AccessibilityEvent.TYPE_VIEW_CONTEXT_CLICKED or
            AccessibilityEvent.TYPE_VIEW_FOCUSED or
            AccessibilityEvent.TYPE_VIEW_SELECTED

    fun changesScreen(eventType: Int): Boolean = eventType and NOT_SCREEN_CHANGES == 0

    /**
     * Whether an event that [changesScreen] shows the app's reaction to an action, not only the acted-on view's
     * acknowledgement of it (a click, a long click, a focus or a selection), which comes whether or not anything changes
     * (design spec, section 9.3). A window's event is always a reaction.
     */
    fun reacts(eventType: Int): Boolean = eventType and ACKNOWLEDGEMENTS == 0

    /**
     * A notification's event, which carries the whole notification unredacted on every Android version (r54): Kestrel
     * reads nothing of it but its type (design D9 of sub-project 5; Appendix B61).
     */
    fun isNotification(eventType: Int): Boolean = eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
}
