package dev.kestrel.screen.act

import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.SystemUiIds
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.read.NodeData
import dev.kestrel.screen.read.ScreenChangeTracker
import dev.kestrel.screen.read.WindowData

/**
 * SystemUI's notification shade and Quick Settings in Android's window list (design spec, section 9.3). While either is
 * open, and while SystemUI still animates it closed, SystemUI lists the shade's window: a window of the system kind whose
 * root has one of [SystemUiIds.shadeRootIds] as its view ID, or one of whose root's direct children has one of
 * [SystemUiIds.shadePanelIds] (One UI's shade, whose root has none), the per-device data of `systemui-parts.json`, and which
 * spans the display's width and at least half its height; on kestrel-api37b it covers the whole display. Both are
 * needed: the power menu, also SystemUI's, covers the display as well but has another root, and a heads-up card may be
 * drawn in the shade's window while it covers only the display's top. The geometry is the same on every device, so it
 * stays in code; the root's ID differs between SystemUI's builds, so it is data.
 *
 * Android takes the global action that closes the shade at once, and SystemUI then animates it closed for about 0.65 s
 * on kestrel-api37b. Its accessibility events can pause for longer than an action's quiet time meanwhile: right after a
 * boot, a pause of 240 ms ended the action while the shade's window was still listed, and SystemUI then dropped the next
 * global action, which opened Quick Settings, as the closing ended.
 */
internal object ShadeWindows {
    /** How long Kestrel waits for the shade to leave the window list after the action that closes it. */
    const val CLOSE_MILLIS = 2_000L

    /** How often Kestrel reads the window list during that wait. */
    const val POLL_MILLIS = 50L

    /** Whether [windows], Android's window list on a display with [display]'s bounds, show SystemUI's shade. */
    fun listed(windows: List<WindowData>, display: IntRect, ids: SystemUiIds = SystemUiIds.DEFAULT): Boolean = windows.any { window ->
        // The root is read last, because each read of it is a round trip to SystemUI.
        window.kind == WindowKind.SYSTEM && spans(window.bounds, display) &&
            window.root?.let { root -> root.packageName == SystemUiIds.PACKAGE && (ids.isShadeRoot(root.viewId) || panel(root, ids)) } == true
    }

    /**
     * Waits until [listed] no longer finds the shade, reading it every [POLL_MILLIS] for at most [CLOSE_MILLIS]
     * ([ScreenChangeTracker.awaitCondition]); whether the shade left the list within that time.
     */
    suspend fun awaitClosed(tracker: ScreenChangeTracker, listed: () -> Boolean): Boolean =
        tracker.awaitCondition(CLOSE_MILLIS, POLL_MILLIS) { !listed() }

    /**
     * What the action that closes the shade gives, once Android has taken it: [settle]'s result once [listed] no longer
     * finds the shade ([awaitClosed]), or at once on the lock screen ([locked]), which SystemUI draws in the shade's
     * window, so that its window stays listed; [ActionResult.SHADE_OPEN] when the shade is still listed at the limit.
     */
    suspend fun closed(tracker: ScreenChangeTracker, locked: Boolean, listed: () -> Boolean, settle: suspend () -> ActionResult): ActionResult {
        if (!locked && !awaitClosed(tracker, listed)) return ActionResult.SHADE_OPEN
        return settle()
    }

    // One UI's shade (the A71): its root has no view ID, and one of its direct children names the window
    // ([SystemUiIds.shadePanelIds]); each child is one more round trip, read only for a window that covers the display.
    private fun panel(root: NodeData, ids: SystemUiIds): Boolean =
        ids.shadePanelIds.isNotEmpty() && (0 until root.childCount).any { ids.isShadePanel(root.child(it)?.viewId) }

    private fun spans(bounds: IntRect, display: IntRect): Boolean =
        bounds.left <= display.left && bounds.right >= display.right && bounds.height * 2 >= display.height
}
