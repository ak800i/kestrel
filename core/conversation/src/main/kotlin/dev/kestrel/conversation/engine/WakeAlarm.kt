package dev.kestrel.conversation.engine

/**
 * Wakes the phone for a wait's end (main spec 11.7). A coroutine's `delay` stands still while the phone sleeps, so the other
 * timers end at the next wake-up, which is soon enough for them; a time that the owner named is told on time.
 */
fun interface WakeAlarm {
    /** Calls [wake] at [sinceBootMillis] on `ConversationClock.sinceBootMillis`, also while the phone sleeps; the result takes the alarm back. */
    fun set(sinceBootMillis: Long, wake: () -> Unit): () -> Unit

    companion object {
        val NONE = WakeAlarm { _, _ -> {} }
    }
}
