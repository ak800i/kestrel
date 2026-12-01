package dev.kestrel.app.listen

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A countdown of whole seconds on Kestrel's feedback bar through [bar]: the follow-up window's "Go on…" (design 6.6 of
 * sub-project 7) and the "Ask Kestrel?" offer's seconds left (design spec, section 22.7.2) each run one. It runs in
 * [scope] on [thread], and only [thread] may call it.
 */
internal class BarCountdown(
    private val scope: CoroutineScope,
    private val thread: CoroutineDispatcher,
    private val bar: OwnedBar,
) {
    private var ticker: Job? = null
    private var owner: BarOwner? = null

    /**
     * Counts [millis] down on the bar for [owner], in place of the countdown that runs: [text] with the whole seconds left,
     * the part of a second that is left first, so that each number shows while it is true. The first text takes the bar
     * from [from], or from whoever shows a text when [from] is null; each later one only from [owner] itself or [from],
     * so that a text that someone else showed since stops the countdown for good. Before each text, [shows] says whether
     * it may still show; once it says no, the countdown takes its text off the bar at once and calls [hidden]. The last
     * text stays until [stop] or [withdraw].
     */
    fun start(
        owner: BarOwner,
        from: BarOwner?,
        millis: Long,
        text: (secondsLeft: Int) -> String,
        shows: () -> Boolean = { true },
        hidden: () -> Unit = {},
    ) {
        ticker?.cancel()
        this.owner = owner
        ticker = scope.launch(thread) {
            val first = secondsLeft(millis)
            var wait = millis - (first - 1) * SECOND_MILLIS
            for (left in first downTo 1) {
                if (!shows()) {
                    bar.withdraw(owner)
                    hidden()
                    return@launch
                }
                val shown = if (left == first && from == null) {
                    bar.show(text(left), keep = true, owner = owner)
                    true
                } else {
                    bar.takeOver(text(left), owner, over = from ?: owner)
                }
                if (!shown) return@launch
                delay(wait)
                wait = SECOND_MILLIS
            }
        }
    }

    /** Stops the countdown, if one ran, and lets its text fade; a text that someone else showed since stays. */
    fun stop() = end(bar::release)

    /**
     * Stops the countdown, if one ran, and takes its text off the bar at once, as words that may no longer show must
     * leave; a text that someone else showed since stays.
     */
    fun withdraw() = end(bar::withdraw)

    // Stops the countdown, if one ran, and lets its owner's text go by [leave].
    private fun end(leave: (BarOwner) -> Unit) {
        val running = ticker ?: return
        ticker = null
        running.cancel()
        owner?.let(leave)
        owner = null
    }

    companion object {
        const val SECOND_MILLIS = 1_000L

        /** The whole seconds that a countdown shows for [millis] left: a part of a second counts as a second. */
        fun secondsLeft(millis: Long): Int = ((millis + SECOND_MILLIS - 1) / SECOND_MILLIS).toInt()
    }
}
