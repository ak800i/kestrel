package dev.kestrel.screen.act

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.read.ScreenChangeTracker
import dev.kestrel.screen.read.WindowData

/**
 * SystemUI's notification shade and Quick Settings in Android's window list (design spec, section 9.3). While either is
 * open, and while SystemUI still animates it closed, SystemUI lists a window of the system kind that spans the display's
 * width and at least half its height; on kestrel-api37b it covers the whole display. Once the shade has closed, only the
 * status bar's strip and a heads-up notification's card are left of SystemUI's windows, and neither spans both.
 *
 * Android takes the global action that closes the shade at once, and SystemUI then animates it closed for about 0.65 s
 * on kestrel-api37b. Its accessibility events can pause for longer than an action's quiet time meanwhile: right after a
 * boot, a pause of 240 ms ended the action while the shade's window was still listed, and SystemUI then dropped the next
 * global action, which opened Quick Settings, as the closing ended.
 */
internal object ShadeWindows {
    const val SYSTEM_UI = "com.android.systemui"

    /** How long Kestrel waits for the shade to leave the window list after the action that closes it. */
    const val CLOSE_MILLIS = 2_000L

    /** How often Kestrel reads the window list during that wait. */
    const val POLL_MILLIS = 50L

    /** Whether [windows], Android's window list on a display with [display]'s bounds, show SystemUI's shade. */
    fun listed(windows: List<WindowData>, display: IntRect): Boolean = windows.any { window ->
        // The root is read last, because each read of it is a round trip to SystemUI.
        window.kind == WindowKind.SYSTEM && spans(window.bounds, display) && window.root?.packageName == SYSTEM_UI
    }

    /**
     * Waits until [listed] no longer finds the shade, reading it every [POLL_MILLIS] for at most [CLOSE_MILLIS]
     * ([ScreenChangeTracker.awaitCondition]); whether the shade left the list within that time.
     */
    suspend fun awaitClosed(tracker: ScreenChangeTracker, listed: () -> Boolean): Boolean =
        tracker.awaitCondition(CLOSE_MILLIS, POLL_MILLIS) { !listed() }

    private fun spans(bounds: IntRect, display: IntRect): Boolean =
        bounds.left <= display.left && bounds.right >= display.right && bounds.height * 2 >= display.height
}
