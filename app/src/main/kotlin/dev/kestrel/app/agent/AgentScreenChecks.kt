package dev.kestrel.app.agent

import dev.kestrel.agent.port.Expect
import dev.kestrel.agent.port.LaunchShown
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.SystemUiIds
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary
import kotlinx.coroutines.delay

/** The checks of `AppScreenPort` that need no Android (design D11 and D32 item 27 of sub-project 5). */
internal object AgentScreenChecks {
    /**
     * The `expected` predicate of `ScreenActions` for what the observation showed (D32 item 27): the element that a key
     * names now must have the same raw label, class, package, and editable, password and checkable flags, or the action
     * does nothing and gives `ActionResult.CHANGED`.
     */
    fun expected(expect: Expect): (ScreenElement) -> Boolean = { element ->
        element.label == expect.label && element.className == expect.className && element.packageName == expect.packageName &&
            element.editable == expect.editable && element.password == expect.password && element.checkable == expect.checkable
    }

    /** The app window in front: the active application window, else the top one. */
    fun front(snapshot: ScreenSnapshot): WindowSummary? {
        val apps = snapshot.windows.filter { it.kind == WindowKind.APPLICATION }
        return apps.firstOrNull { it.active } ?: apps.firstOrNull()
    }

    /**
     * Whether [packageName] is in front with an actionable element in its window (D11); with a null [packageName],
     * whether any app other than [before] is.
     */
    fun inFront(snapshot: ScreenSnapshot, packageName: String?, before: String?): Boolean {
        val window = front(snapshot) ?: return false
        val app = window.packageName ?: return false
        if (if (packageName != null) app != packageName else app == before) return false
        return snapshot.elements.any { it.windowId == window.id && it.isActionable }
    }

    /**
     * What [snapshot] shows of a launch from [before], or null while the launch's app is not in front as [inFront] says for
     * [packageName]: [LaunchShown.OPENED] for a window that [before] did not have in front, or for the same window with
     * other elements, as when an app that is already in front takes the launch in the same activity;
     * [LaunchShown.ALREADY_SHOWN] for the same window unchanged, which is no proof yet that the launch's screen has come.
     */
    fun launched(snapshot: ScreenSnapshot, packageName: String?, before: ScreenSnapshot): LaunchShown? {
        val was = front(before)
        if (!inFront(snapshot, packageName, was?.packageName)) return null
        val window = front(snapshot)?.id ?: return null
        if (window != was?.id) return LaunchShown.OPENED
        val shown = { screen: ScreenSnapshot -> screen.elements.filter { it.windowId == window } }
        return if (shown(snapshot) != shown(before)) LaunchShown.OPENED else LaunchShown.ALREADY_SHOWN
    }

    /**
     * Waits up to [millis] for what a launch from [before] shows, reading the screen with [read] every [pollMillis]
     * ([dev.kestrel.agent.port.ScreenPort.waitForOpened]): [LaunchShown.OPENED] as soon as [launched] says so;
     * [LaunchShown.ALREADY_SHOWN] once the app's window has stayed unchanged for [LaunchShown.ALREADY_SHOWN_MILLIS] of the
     * wait, or at its end; [LaunchShown.NOT_SHOWN] when the app was not in front at the end.
     */
    suspend fun awaitLaunch(
        packageName: String?,
        millis: Long,
        before: ScreenSnapshot,
        pollMillis: Long,
        clock: () -> Long,
        read: suspend () -> ScreenSnapshot?,
    ): LaunchShown {
        val started = clock()
        while (true) {
            val shown = read()?.let { launched(it, packageName, before) }
            val waited = clock() - started
            if (shown == LaunchShown.OPENED) return shown
            if (shown == LaunchShown.ALREADY_SHOWN && waited >= minOf(millis, LaunchShown.ALREADY_SHOWN_MILLIS)) return shown
            if (waited >= millis) return shown ?: LaunchShown.NOT_SHOWN
            delay(minOf(pollMillis, millis - waited))
        }
    }

    /**
     * Where a swipe goes: across the element that [key] names; with the shade open, across its Quick Settings, where a
     * downward stroke opens them all on every device ([SystemUiIds.quickSettingsArea]: plan 9B's fix round 2 and plan 9C,
     * Task 22); or across the app window in front, or the whole [screen].
     */
    fun swipeArea(snapshot: ScreenSnapshot, key: String?, screen: IntRect): IntRect? =
        if (key != null) snapshot.element(key)?.bounds else SystemUiIds.DEFAULT.quickSettingsArea(snapshot) ?: front(snapshot)?.bounds ?: screen
}
