package dev.kestrel.agent.loop

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.GlobalKind
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.port.TimedWait
import dev.kestrel.agent.port.WaitEnd
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.Tools
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.WindowKind
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * `wait_for_time` (spec 11.4 and 11.7): the run waits for a time that the owner named, which [WaitTime] keeps, with no model
 * reply until it ends. A wait of at most [HELD] keeps the screen, as an action does. During a longer one he has his phone,
 * and when its time comes Kestrel lets him finish typing, says that it goes on, opens the task's app again and reads the
 * screen afresh. A run that comes to its time much too late asks before it goes on. No wait counts as work, and
 * a run waits at most [MAX_WAITS] times and [MAX_TOTAL] in all, so that no task waits for ever.
 */
internal class WaitSteps(private val run: TaskRun) {
    private var waits = 0
    private var waited = Duration.ZERO

    suspend fun forTime(call: AgentCall.WaitForTime): Done {
        val clock = run.ports.clock
        val plan = call.clock?.let { WaitTime.until(it, clock) } ?: WaitTime.after(checkNotNull(call.seconds), clock)
        val time = when (plan) {
            is WaitTime.Plan.Refused -> return Done(call.tool, Outcome.Failed(plan.reason))
            is WaitTime.Plan.Waits -> plan.time
        }
        val left = Duration.ofMillis(time.left())
        if (waits == MAX_WAITS || waited + left > MAX_TOTAL) return Done(call.tool, Outcome.Failed(ENOUGH))
        waits++
        val started = clock.elapsedMillis()
        // The app that the model saw, because the owner may already use another one, as after his words ended an earlier wait.
        val front = run.frontApp()
        var typing = false
        // While he has his phone already, a short wait leaves it to him too.
        val held = left <= HELD && !run.ownerKeepsPhone
        val end = if (held) {
            run.limits.waiting { delay(time.left()) }
            WaitEnd.TIME
        } else {
            run.waitForOwner {
                run.ports.owner.whileWaiting(TimedWait("Waiting ${time.until()}", time::left)) { ended ->
                    coroutineScope {
                        val announced = launch { if (waits == 1) run.status(announcement(time, left)) }
                        val end = ended.await()
                        announced.cancelAndJoin()
                        if (end == WaitEnd.TIME) {
                            typing = !stopsTyping()
                            if (!typing && !muchTooLate(time)) run.status(goingOn(time, call.clock != null))
                        }
                        end
                    }
                }
            }
        }
        val took = Duration.ofMillis(clock.elapsedMillis() - started)
        waited += took
        run.path.waited(took.toSeconds())
        run.trace.waited(record(time, end))
        if (!held) run.hadPhone()
        // He spoke to the task: his words come next, and he keeps his phone until a step needs the screen.
        run.ownerKeepsPhone = end == WaitEnd.SPOKE
        if (end == WaitEnd.SPOKE) return done(call, "the owner spoke during the wait, which had ${seconds(time)} left, so it ended. Follow his words; wait again if the wait still holds")
        // A lock or a call can come just as the wait ends.
        run.gate()
        if (typing || (end == WaitEnd.TIME && muchTooLate(time))) askFirst(time, typing)
        val back = if (held) null else back(front)
        val missed = end != WaitEnd.GO_ON && time.missed()
        val how = when {
            end == WaitEnd.GO_ON -> "the owner ended the wait early: go on now"
            missed -> "the phone's clock was set back during the wait, so it ended before that time; ask the owner before you act"
            else -> "waited ${time.until()}; go on now"
        }
        return done(call, listOfNotNull(how, back).joinToString(". "), screen = true, kept = !missed)
    }

    /**
     * The step of [call], which needs the screen, while the owner has his phone since his words ended a wait (spec 11.7): the
     * model chose it on a screen that is old, so it does not run, the task's app comes back, and the model sees it afresh.
     * Null for every other step.
     */
    suspend fun takenBack(call: AgentCall): Done? {
        if (!run.ownerKeepsPhone || call.tool !in Tools.NEEDS_SCREEN) return null
        run.gate()
        val back = back(run.frontApp())
        val why = listOfNotNull("the screen that you saw is old, because the owner had his phone; nothing was done", back, "Choose again from this screen").joinToString(". ")
        return Done(call.tool, Outcome.Refused(why, rule = null), after = run.fresh(), counted = false)
    }

    // [kept]: the wait went on as long as the owner wanted, which Kestrel's clock proves (spec 11.8).
    private suspend fun done(call: AgentCall, how: String, screen: Boolean = false, kept: Boolean = false): Done {
        val words = "$how. It is ${shown(run.ports.clock.now())} now."
        return Done(call.tool, result = words, summary = "Step ${run.replies}: $words", last = how, after = if (screen) run.fresh() else null, counted = false, proves = kept)
    }

    // Whether the owner has stopped typing, which Kestrel gives him a minute for.
    private suspend fun stopsTyping(): Boolean {
        repeat(TYPING_POLLS) {
            if (!types()) return true
            delay(TYPING_POLL_MILLIS)
        }
        return !types()
    }

    private suspend fun types(): Boolean = run.ports.screen.snapshot()?.windows?.any { it.kind == WindowKind.INPUT_METHOD } == true

    private fun muchTooLate(time: WaitTime): Boolean = time.late() > WaitTime.MUCH_TOO_LATE

    private suspend fun askFirst(time: WaitTime, typing: Boolean) {
        val question = if (muchTooLate(time)) "It's ${now()}, ${minutes(time)} later than planned. Should I still go on?" else "The time is up, and you're still typing. Should I go on now?"
        when (run.talk.ask(question, AnswerKind.YES_NO)) {
            Answer.Yes -> Unit
            Answer.No -> throw Ended(EndReason.DECLINED, RunCourse.OUTSIDE)
            else -> throw Ended(EndReason.PAUSED_TOO_LONG, RunCourse.OUTSIDE)
        }
    }

    // The task's app in front again, or else the home screen, so that no app of the owner's is read or acted in.
    private suspend fun back(front: String?): String? {
        if (front == null || ScreenTree.frontWindow(run.fresh())?.packageName == front) return null
        val opens = run.ports.apps.launcherApps().any { it.packageName == front }
        if (opens && run.launches.reopen(front)) return "The owner used another app meanwhile, so Kestrel opened ${run.quoted(run.label(front) ?: front)} again"
        run.ports.screen.act(ScreenAction.Global(GlobalKind.HOME))
        return "The owner used another app meanwhile, so Kestrel went to the home screen"
    }

    private fun announcement(time: WaitTime, left: Duration): String = listOfNotNull(
        "I'll go on ${time.at()}.",
        "You can use your phone until then.".takeIf { left >= A_MINUTE },
        "Then I'll need your yes.".takeIf { run.safety.allowance.asksLater(run.settings.safety.mode) },
    ).joinToString(" ")

    private fun goingOn(time: WaitTime, clock: Boolean): String = when {
        time.late() >= A_MINUTE -> "It's ${now()}, ${minutes(time)} late. I'm going on."
        clock -> "It's ${now()}. I'm going on."
        else -> "The time is up. I'm going on."
    }

    private fun record(time: WaitTime, end: WaitEnd): String = when {
        end != WaitEnd.TIME -> "Waited until ${now()}, less than planned"
        time.late() >= A_MINUTE -> "Waited ${time.until()}, went on at ${now()}"
        else -> "Waited ${time.until()}"
    }

    private fun minutes(time: WaitTime): String = WaitTime.words(time.late().truncatedTo(ChronoUnit.MINUTES))

    private fun seconds(time: WaitTime): String = "${time.left() / MILLIS} seconds"

    private fun now(): String = run.ports.clock.form.time(run.ports.clock.now())

    override fun toString(): String = "WaitSteps(waits=$waits, waited=$waited)"

    companion object {
        /** A wait of at most this keeps the screen: too short to use the phone for something else. */
        val HELD: Duration = Duration.ofSeconds(10)

        const val MAX_WAITS = 12
        val MAX_TOTAL: Duration = Duration.ofHours(2)
        const val ENOUGH = "this task has waited often enough. Do not wait again: tell the owner how it stands, and ask him or finish"

        private val A_MINUTE: Duration = Duration.ofMinutes(1)
        private const val TYPING_POLLS = 60
        private const val TYPING_POLL_MILLIS = 1_000L
        private const val MILLIS = 1_000L

        // The model reads every time in the 24-hour form.
        private fun shown(time: ZonedDateTime): String = time.toLocalTime().truncatedTo(ChronoUnit.SECONDS).toString()

        /** How the wait stands at [now] that a resumed goal was in, which was to end at [endsAtWall] (spec 11.7). */
        fun resumed(endsAtWall: Long, now: ZonedDateTime): String {
            val end = Instant.ofEpochMilli(endsAtWall).atZone(now.zone)
            val left = Duration.between(now, end)
            val stands = if (left.isNegative || left.isZero) {
                "which was ${WaitTime.words(left.abs())} ago; that wait is over"
            } else {
                "which is ${left.toSeconds()} seconds away; wait for the rest first"
            }
            return "The goal was waiting until ${shown(end)}, $stands."
        }
    }
}
