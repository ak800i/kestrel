package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.Mode
import kotlinx.coroutines.delay

/**
 * Tells the owner, at the start of an updated Kestrel, that listening did not come back (D57; design spec, section 14.6).
 * Listening comes back with Kestrel's accessibility service or its assistant service (section 8.5). When neither runs, Android
 * lets no app start the microphone from the background, so the notification offers "Start listening". [stored] is the mode
 * that Kestrel had, [on] whether it listens again.
 */
internal class ListeningAfterUpdate(private val stored: suspend () -> Mode, private val on: () -> Boolean, private val notify: () -> Unit) {
    /** Checks after the end of the previous process, [exit], once its services have had time to come back. */
    suspend fun afterStart(exit: ExitRecord?) {
        if (exit?.reason != ExitReason.UPDATED) return
        delay(UnboundServiceCheck.GRACE_MILLIS)
        // A restore that stayed off stored Off and has said why.
        if (!on() && stored() != Mode.OFF) notify()
    }
}
