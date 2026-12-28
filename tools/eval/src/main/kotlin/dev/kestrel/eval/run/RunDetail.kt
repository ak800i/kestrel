package dev.kestrel.eval.run

import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.task.LeftChanged

/**
 * A run's detail line (plan 6B-basefix), which [LineWriter] writes with the run's [RunLine], on the console and into a
 * suite's `details.txt`: the run's answers to the task's questions ([asked]), the owner's touches and the signals among
 * them that Kestrel counted (from agent-task's answer at the task's [end]), with each touch's decision and times when the
 * debug hooks recorded them (`touchTimes=`), whether a `say` text and a data tool's result
 * held the run's marker (agent-task's answer with the marker, [markers]), and the settings that the restores found changed
 * by the run: put back and in effect again ([applied], `putBack=`), put back but stored only, so that the owner may have
 * to set them again by hand ([stored], `byHand=`), and not put back at all, with their values before the run
 * ([leftChanged], `leftChanged=`; see [LeftChanged]), and last the steps of each of the run's commands as agent-task named
 * them ([path], `path=`, from [Outcomes.path]): each step's tool, where the text that it typed came from and the kind of
 * field, the safety check's verdict, a failed action, for a refusal the safety rule that refused it
 * (`~refused/agent-free`; plan 8C), and the rule that an invalid call broke (spec 16.5). Why the
 * completion audit rejected claims (`auditRejected=`, only when it did) keeps the words of its own rules, with `*` for the
 * rest. Kinds, counts, flags, setting names and those old values only, never other text; `none` where the hooks did not answer or nothing was there. The line
 * begins with `detail `, so that no reader of run lines (`task=<name> run=<i> `, as a71-agent.ps1's `ConvertFrom-TaskLine`)
 * takes it for one.
 */
data class RunDetail(
    val task: String,
    val run: Int,
    val asked: List<Asked>,
    val end: HookAnswer?,
    val markers: HookAnswer?,
    val applied: List<String>,
    val stored: List<String>,
    val leftChanged: List<LeftChanged>,
    val path: String = NONE,
    /**
     * Whether the run's setup found the fixture's file pending in the session's store ([dev.kestrel.eval.task.PendingHas];
     * main spec 22.9.3's "Discovered first", plan 8I, Task 7 review I3), written as `pending=found` only then.
     */
    val pendingFound: Boolean = false,
    /**
     * The apps in front along the run's steps ([Outcomes.fronts]; plan 8I's fix round, F6-d), `fronts=`, each command's
     * `<step>:<package>` at each step at which another app was in front: packages and step numbers only.
     */
    val fronts: String = NONE,
    /**
     * The agent-free apps that came to the front all the same ([dev.kestrel.eval.task.RunScope.refusedFront]; plan 8I's fix
     * round), written as `refusedFront=<package>,…` only when there are some.
     */
    val refusedFront: List<String> = emptyList(),
) {
    fun text(): String {
        fun list(items: List<Any>) = items.joinToString(",").ifEmpty { "none" }
        fun field(answer: HookAnswer?, name: String) = answer?.get(name) ?: "none"
        return "$PREFIX task=$task run=$run asked=${list(asked)} ownerTouches=${field(end, "ownerTouches")} signals=${field(end, "signals")} " +
            "${end?.get(TOUCH_TIMES)?.let { "$TOUCH_TIMES=$it " }.orEmpty()}" +
            "markerSaid=${field(markers, "markerSaid")} markerInData=${field(markers, "markerInData")} putBack=${list(applied)} byHand=${list(stored)} " +
            "leftChanged=${list(leftChanged)} ${end?.get(AUDIT_REJECTED)?.let { "$AUDIT_REJECTED=$it " }.orEmpty()}${if (pendingFound) "$PENDING=$FOUND " else ""}" +
            "${if (refusedFront.isEmpty()) "" else "$REFUSED_FRONT=${refusedFront.joinToString(",")} "}fronts=$fronts path=$path"
    }

    companion object {
        private const val PREFIX = "detail"
        private const val NONE = "none"
        private const val PENDING = "pending"
        private const val FOUND = "found"
        private const val REFUSED_FRONT = "refusedFront"
        private const val TOUCH_TIMES = "touchTimes"
        private const val AUDIT_REJECTED = "auditRejected"
        private val RUN = Regex("^$PREFIX task=(\\S+) run=(\\d+) ")

        /** The detail line of run [run] of [task] when the run never started, or ended before anything was known. */
        fun empty(task: String, run: Int) = RunDetail(task, run, emptyList(), null, null, emptyList(), emptyList(), emptyList())

        /** The task and the run that a detail line's [text] names, or null for a text that is no detail line. */
        fun runOf(text: String): Pair<String, Int>? = RUN.find(text)?.let { it.groupValues[1] to it.groupValues[2].toInt() }

        /** Whether a detail line's [text] records that the run's setup found the fixture's file pending; false without a line. */
        fun pendingFound(text: String?): Boolean = text != null && HookAnswer(text)[PENDING] == FOUND
    }
}
