package dev.kestrel.agent.loop

import dev.kestrel.agent.tools.Tools

/**
 * Spec 11.7's progress as amended by plan 9A (decision 3): progress is something new to the run. A step makes progress
 * when its action's result is `the target changed`, which Kestrel confirmed in a fresh snapshot, on any screen; when it is
 * `another screen`, or `the screen changed elsewhere` of a tool other than scroll and a swipe of an element, and the screen after it has a
 * fingerprint ([dev.kestrel.agent.observe.Observation.fingerprint]) that the run has not seen; when set_slider moved a
 * slider; when a data tool returns a result that differs from every earlier result of the same tool; when `ask_user` got
 * an answer; when `look_closer` added elements; when the owner finished a hand-over; and when the step did an item of the
 * checklist that the checklist held before the step, that no earlier step of the run, nor the checklist that the run began
 * with, had done, and the step had an effect of its own: another screen, a change elsewhere or of its target, seen before or
 * not, or a data result new to the run (plan 9B, A85 and A86). Every
 * other step makes none, and [withoutProgress] counts those in a row. Invalid tool calls are counted apart (D7).
 *
 * The run has seen its [first] observation and every observation after a step; [saw] adds the ones that no counted step
 * brought, such as the screen after a pause.
 */
class Progress(first: String?, done: Set<String> = emptySet()) {
    private val seen = mutableSetOf<String>().apply { first?.let(::add) }
    private val results = mutableMapOf<String, MutableSet<String>>()
    private val everDone = done.toMutableSet()

    private val stalled = mutableListOf<String>()
    val withoutProgress: Int get() = stalled.size
    internal fun stalledTools(): List<String> = stalled.toList()

    /** The run saw the observation with [fingerprint] without a step that counts, which therefore makes no progress. */
    fun saw(fingerprint: String?) {
        fingerprint?.let(seen::add)
    }

    /**
     * Whether a step with [outcome] made progress, and counts it. [fingerprint] is that of the observation after the
     * step, if it brought one; [dataText] is a data tool's result text, [added] says that `look_closer` added elements,
     * [ownerDidIt] that the owner finished a hand-over, [targeted] that the step acted on an element: a `swipe` across
     * the screen moves no element, so its change elsewhere counts as any action's does (plan 9C, Task 22), and [done] holds
     * the ids of the checklist's done items that this step did and that the checklist held before it.
     */
    fun record(
        tool: String,
        outcome: Outcome?,
        fingerprint: String? = null,
        dataText: String? = null,
        added: Boolean = false,
        ownerDidIt: Boolean = false,
        targeted: Boolean = true,
        done: Set<String> = emptySet(),
    ): Boolean {
        val new = fingerprint != null && seen.add(fingerprint)
        val newData = (outcome is Outcome.DataOk || outcome == Outcome.DataEmpty) && dataText != null &&
            results.getOrPut(tool) { mutableSetOf() }.add(dataText)
        // A checklist item that the step carried out for the first time in the run is new to it, also on a screen that it
        // has seen, but only when the step itself had an effect: a step that changed nothing carries out no plan.
        val effect = newData || outcome is Outcome.AnotherScreen || outcome == Outcome.ChangedElsewhere || outcome == Outcome.TargetChanged
        val firstDone = done.filter(everDone::add).isNotEmpty() && effect
        val made = ownerDidIt || added || firstDone || newData || when (outcome) {
            Outcome.TargetChanged, Outcome.Answered -> true
            is Outcome.AnotherScreen -> new
            Outcome.ChangedElsewhere -> new && (tool !in MOVING || (tool == Tools.SWIPE && !targeted))
            is Outcome.SliderAt -> outcome.moved
            else -> false
        }
        if (made) reset() else stalled += tool
        return made
    }

    /** After a switch of models or the owner's "keep trying", the count starts again (D7). */
    fun reset() {
        stalled.clear()
    }

    override fun toString(): String = "Progress(seen=${seen.size}, withoutProgress=$withoutProgress)"

    private companion object {
        // A scroll's or an element's swipe's purpose is to move its target: a change elsewhere is never their progress.
        val MOVING = setOf(Tools.SCROLL, Tools.SWIPE)
    }
}
