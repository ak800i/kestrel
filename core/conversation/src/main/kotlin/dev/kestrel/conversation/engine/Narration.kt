package dev.kestrel.conversation.engine

/**
 * Which of a task's steps Kestrel says aloud with "Speak progress" on (spec 8.9): at most one in [GAP_MILLIS], never the
 * same words twice in a row, as in a loop over a list's rows. The words are the bar's, which hold no message's words from the
 * start (the agent's `Doing`). The conversation's loop alone uses it.
 */
internal class Narration {
    private var said: String? = null
    private var saidAt: Long? = null

    /** A new task starts, whose first step may have the words of the last task's. */
    fun started() {
        said = null
    }

    /** What to say at [now] of a step that does [doing], or null for nothing. */
    fun next(doing: String, now: Long): String? {
        val early = saidAt?.let { now - it < GAP_MILLIS } == true
        if (early || doing == said) return null
        saidAt = now
        said = doing
        return doing
    }

    companion object {
        const val GAP_MILLIS = 10_000L
    }
}
