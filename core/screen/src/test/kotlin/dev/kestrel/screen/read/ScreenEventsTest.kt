package dev.kestrel.screen.read

import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenEventsTest {
    @Test
    fun aNotificationsEventIsKnownByItsTypeAndChangesNoScreen() {
        assertTrue(ScreenEvents.isNotification(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED))
        assertFalse(ScreenEvents.changesScreen(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED))
        assertFalse(ScreenEvents.isNotification(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
    }

    // The tapped view answers a press with its own events whatever the press does next; only the screen's other changes
    // show that the app reacted (spec 9.3).
    @Test
    fun aViewsAcknowledgementOfAPressIsNoReaction() {
        val acknowledgements = listOf(
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED, AccessibilityEvent.TYPE_VIEW_CONTEXT_CLICKED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED, AccessibilityEvent.TYPE_VIEW_SELECTED,
        )
        val reactions = listOf(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED,
        )
        assertTrue(acknowledgements.all { ScreenEvents.changesScreen(it) && !ScreenEvents.reacts(it) })
        assertTrue(reactions.all { ScreenEvents.changesScreen(it) && ScreenEvents.reacts(it) })
    }
}
