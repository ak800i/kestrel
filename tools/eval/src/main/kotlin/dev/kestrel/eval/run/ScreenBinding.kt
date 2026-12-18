package dev.kestrel.eval.run

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.waitUntil
import dev.kestrel.eval.hook.Hooks
import kotlin.time.Duration.Companion.seconds

/**
 * The one wait for Kestrel's accessibility service to be bound (state answers `screen=on`; plan 9A, Task 1): before a
 * series, after the folder picker, and after a check read the screen with uiautomator, which unbinds the service for a
 * moment. The hook's content call starts Kestrel's process when it does not run, as after a cold boot, an install or a
 * force-stop, and Android binds the service only after the process has started, so the first answer can be `screen=off`.
 * It keeps plan 7G's rule for every wait: each read gets only the time that is left, and an answer that Kestrel or adb did
 * not give is "not yet".
 */
internal object ScreenBinding {
    val WITHIN = 30.seconds
    private val EVERY = 1.seconds

    /** Whether the service was bound within [WITHIN]. */
    fun bound(hooks: Hooks, clock: Clock): Boolean = clock.waitUntil(WITHIN, EVERY) { deadline ->
        unlessLost { hooks.until(deadline).state() }?.get("screen") == "on"
    }
}
