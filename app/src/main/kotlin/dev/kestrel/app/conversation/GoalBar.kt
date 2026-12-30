package dev.kestrel.app.conversation

import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.model.GoalPhase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The feedback bar's line for a goal (design 10.5 of sub-project 7), for both channels: while the goal acts, its progress,
 * "Pasting the copied text into Keep · 3 of 7": what the step does, or the current checklist item before a step says it, or
 * [WORKING], and never a step's number (spec 8.9); once it is held, [ON_HOLD], which names the
 * words, because the bar takes no touches. A goal that waits for a time says so as the wait begins ("Waiting until 14:33"), and
 * the bar then fades, because the owner uses his phone; the notification keeps the line. A question or a hand-over leaves the bar to the channel that asks it.
 */
internal object GoalBar {
    /** Before the first step that does something to show. */
    const val WORKING = "Working on it…"

    const val ON_HOLD = "On hold: say 'Kestrel, continue' or open Kestrel."

    /** The bar's line for [view]'s goal, or null when the bar shows nothing of it. */
    fun text(view: ConversationView): String? = when (view.goal) {
        null, GoalPhase.ASKING, GoalPhase.HANDED_OVER -> null
        GoalPhase.WAITING -> view.waiting
        GoalPhase.ACTING -> if (view.step == null) null else progress(view)
        GoalPhase.PAUSED, GoalPhase.PAUSED_AT_LIMIT, GoalPhase.INTERRUPTED -> ON_HOLD
    }

    /**
     * Passes the line of [views] to [show] at each new line and at each new step, so that it stays on the bar, which lets a
     * line fade by itself, while the goal works. Null means that the bar has no
     * line for the goal any more (it ended, or it asks), so that a line that still waits for the bar is dropped (review L1).
     */
    suspend fun follow(views: Flow<ConversationView>, show: suspend (String?) -> Unit) {
        views.map { it.step to text(it) }.distinctUntilChanged { old, new -> old == new || (old.second == null && new.second == null) }
            .collect { (_, line) -> show(line) }
    }

    private fun progress(view: ConversationView): String =
        listOfNotNull(view.doing ?: view.checklist?.current ?: WORKING, view.checklist?.let { "${it.done} of ${it.total}" }).joinToString(" · ")
}
