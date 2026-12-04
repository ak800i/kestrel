package dev.kestrel.app.conversation

import java.util.concurrent.atomic.AtomicReference

/**
 * The Skills tab's "Run" hands the conversation screen its `/name ` here, inside Kestrel's process (spec 22.3.7 and
 * 22.6.3; plan 8F, change to the design 6): the conversation screen is the launcher's activity and so exported, so an
 * intent extra would let any app fill the owner's field. [offer] keeps the newest text, and the screen [take]s it once
 * when it comes to the front. Any thread may call it.
 */
class ComposerHandoff {
    private val offered = AtomicReference<String?>(null)

    fun offer(text: String) {
        offered.set(text)
    }

    /** The newest offered text, once; null when none waits. */
    fun take(): String? = offered.getAndSet(null)

    override fun toString(): String = "ComposerHandoff(waiting=${offered.get() != null})"
}
