package dev.kestrel.agent.loop

import dev.kestrel.agent.DataResultText
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.goal.OpenWait
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.GlobalKind
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.port.WaitEnd
import dev.kestrel.agent.port.WaitFor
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
 * The waits that the owner asked for (spec 11.4 and 11.7), with no model reply until they end: `wait_for_time` for a time that
 * [WaitTime] keeps, and `wait_for_notification` until a notification arrives, for at most such a time. A wait for a time of
 * at most [HELD] keeps the screen, as an action does. During every other one he has his phone. When the time comes Kestrel
 * lets him finish typing, says that it goes on, opens the task's app again and reads the screen afresh; after a notification
 * it does so only once a step needs the screen, since he may only want to hear of it. A run that goes on much too late asks
 * before it does. No wait counts as work, and a run waits at most [MAX_WAITS] times and [MAX_TOTAL] in all, so that no task
 * waits for ever.
 */
internal class WaitSteps(private val run: TaskRun) {
    private var waits = 0
    private var waited = Duration.ZERO

    // The wait that ended by itself and left the owner his phone; null when his words ended it, which ask for the next step.
    private var leftHim: Awaited? = null

    suspend fun forTime(call: AgentCall.WaitForTime): Done {
        val clock = run.ports.clock
        val plan = call.clock?.let { WaitTime.until(it, clock) } ?: WaitTime.after(checkNotNull(call.seconds), clock)
        val time = when (plan) {
            is WaitTime.Plan.Refused -> return Done(call.tool, Outcome.Failed(plan.reason))
            is WaitTime.Plan.Waits -> plan.time
        }
        if (tooMuch(Duration.ofMillis(time.left()))) return Done(call.tool, Outcome.Failed(ENOUGH))
        return wait(call, Awaited.Time(time, clock, ofDay = call.clock != null))
    }

    suspend fun forNotification(call: AgentCall.WaitForNotification): Done {
        val length = Duration.ofMinutes((call.minutes ?: WaitTime.MAX_MINUTES).toLong())
        if (length > WaitTime.MAX) return Done(call.tool, Outcome.Failed(TOO_LONG))
        if (tooMuch(length)) return Done(call.tool, Outcome.Failed(ENOUGH))
        return when (val watching = run.dataSteps.watch(call)) {
            is DataSteps.Watching.Not -> watching.done
            is DataSteps.Watching.Began -> watching.watch.use { watch ->
                // The time begins only now, because the owner may have had to give notification access first.
                val time = WaitTime.lasting(length, run.ports.clock)
                wait(call, Awaited.Notification(time, run.ports.clock, watch, thing(call, watching.app)))
            }
        }
    }

    private fun tooMuch(length: Duration): Boolean = waits == MAX_WAITS || waited + length > MAX_TOTAL

    private suspend fun wait(call: AgentCall, awaited: Awaited): Done {
        val clock = run.ports.clock
        val time = awaited.time
        val left = Duration.ofMillis(time.left())
        waits++
        leftHim = null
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
                run.ports.owner.whileWaiting(awaited.wait) { ended ->
                    coroutineScope {
                        val announced = launch { if (waits == 1) run.status(announcement(awaited, left)) }
                        val end = ended.await()
                        announced.cancelAndJoin()
                        if (end == WaitEnd.TIME && !awaited.wait.leavesPhone(end)) {
                            typing = !stopsTyping()
                            if (!typing && !muchTooLate(awaited)) run.status(awaited.goingOn())
                        }
                        end
                    }
                }
            }
        }
        val took = Duration.ofMillis(clock.elapsedMillis() - started)
        waited += took
        run.path.waited(took.toSeconds())
        run.trace.waited(awaited.record(end))
        if (!held) run.hadPhone()
        run.ownerKeepsPhone = !held && awaited.wait.leavesPhone(end)
        // He spoke to the task: his words come next.
        if (end == WaitEnd.SPOKE) return done(call, "the owner spoke during the wait, which had ${time.left() / MILLIS} seconds left, so it ended. Follow his words; wait again if the wait still holds")
        // A lock or a call can come just as the wait ends.
        run.gate()
        if (typing || (end != WaitEnd.GO_ON && muchTooLate(awaited))) askFirst(awaited, typing)
        if (run.ownerKeepsPhone) {
            leftHim = awaited
            return done(call, awaited.result(end), line = (awaited as? Awaited.Notification)?.line)
        }
        val back = if (held) null else back(front)
        return done(call, listOfNotNull(awaited.result(end), back).joinToString(". "), screen = true)
    }

    /**
     * The step of [call], which needs the screen, while the owner still has his phone after a wait (spec 11.7): the model chose
     * it on a screen that is old, so it does not run, the task's app comes back, and the model sees it afresh. After a wait
     * that ended by itself, Kestrel first lets him finish typing and says that it goes on. Null for every other step.
     */
    suspend fun takenBack(call: AgentCall): Done? {
        if (!run.ownerKeepsPhone || !needsScreen(call)) return null
        run.gate()
        leftHim?.let { awaited ->
            if (stopsTyping()) run.status(awaited.goingOn()) else askFirst(awaited, typing = true)
            leftHim = null
        }
        run.takePhone()
        val back = back(run.frontApp())
        val why = listOfNotNull("the screen that you saw is old, because the owner had his phone; nothing was done", back, "Choose again from this screen").joinToString(". ")
        return Done(call.tool, Outcome.Refused(why, rule = null), after = run.fresh(), counted = false)
    }

    // A `finish` that cites only steps, in a task without a send to prove, reads no screen: "tell me when Ana writes" ends so.
    private fun needsScreen(call: AgentCall): Boolean =
        call.tool in Tools.NEEDS_SCREEN && !(call is AgentCall.Finish && run.sends.confirmed.isEmpty() && call.evidence.isNotEmpty() && call.evidence.all { it.target == null })

    private suspend fun done(call: AgentCall, how: String, screen: Boolean = false, line: DataLine? = null): Done {
        val words = "$how. It is ${shown(run.ports.clock.now())} now."
        return Done(
            call.tool, outcome = line?.let { Outcome.DataOk(1) }, result = words, summary = "Step ${run.replies}: $words", last = how,
            data = line?.let { DataResultText.of(DataResult.Ok(listOf(it)), run.redactor, run.quoting) },
            after = if (screen) run.fresh() else null, counted = false,
            // That nothing came is what the step read of the notifications, and evidence as they are.
            read = leftHim != null,
        )
    }

    // "message from Ana in Viber", "notification from Chrome with "invoice"": redacted, because the conversation keeps it.
    private fun thing(call: AgentCall.WaitForNotification, app: String?): String {
        fun name(text: String) = run.spoken(run.redactor.redact(text.trim().replace(SPACES, " ")))
        val from = call.from?.let { " from ${name(it)}" }.orEmpty()
        val place = app?.let { (if (from.isEmpty()) " from " else " in ") + name(it) }.orEmpty()
        return (if (from.isEmpty()) "notification" else "message") + from + place + call.words?.let { " with \"${name(it)}\"" }.orEmpty()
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

    private fun muchTooLate(awaited: Awaited): Boolean = awaited.late() > WaitTime.MUCH_TOO_LATE

    private suspend fun askFirst(awaited: Awaited, typing: Boolean) {
        val question = if (muchTooLate(awaited)) awaited.lateQuestion() else "${awaited.happened()}, and you're still typing. Should I go on now?"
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

    private fun announcement(awaited: Awaited, left: Duration): String = listOfNotNull(
        awaited.begins(),
        "You can use your phone until then.".takeIf { left >= Awaited.A_MINUTE },
        "Then I'll need your yes.".takeIf { run.safety.allowance.asksLater(run.settings.safety.mode) },
    ).joinToString(" ")

    override fun toString(): String = "WaitSteps(waits=$waits, waited=$waited)"

    companion object {
        /** A wait of at most this keeps the screen: too short to use the phone for something else. */
        val HELD: Duration = Duration.ofSeconds(10)

        const val MAX_WAITS = 12
        val MAX_TOTAL: Duration = Duration.ofHours(2)
        const val ENOUGH = "this task has waited often enough. Do not wait again: tell the owner how it stands, and ask him or finish"
        const val TOO_LONG = "a task waits at most ${WaitTime.MAX_MINUTES} minutes for a notification. Nothing was waited for: tell the owner so, and ask him if that will do"

        private const val TYPING_POLLS = 60
        private const val TYPING_POLL_MILLIS = 1_000L
        private const val MILLIS = 1_000L
        private val SPACES = Regex("\\s+")

        // The model reads every time in the 24-hour form.
        private fun shown(time: ZonedDateTime): String = time.toLocalTime().truncatedTo(ChronoUnit.SECONDS).toString()

        /** How the [wait] stands at [now] that a resumed goal was in (spec 11.7). */
        fun resumed(wait: OpenWait, now: ZonedDateTime): String {
            val end = Instant.ofEpochMilli(wait.endsAtWall).atZone(now.zone)
            val left = Duration.between(now, end)
            val over = left.isNegative || left.isZero
            val stands = if (over) "which was ${WaitTime.words(left.abs())} ago" else "which is ${left.toSeconds()} seconds away"
            return when (wait.waitsFor) {
                WaitFor.TIME -> "The goal was waiting until ${shown(end)}, $stands; ${if (over) "that wait is over" else "wait for the rest first"}."
                WaitFor.NOTIFICATION ->
                    "The goal was waiting for a notification until ${shown(end)} at most, $stands. One may have come meanwhile: look with ${Tools.LIST_NOTIFICATIONS} first" +
                        if (over) "; that wait is over." else ", and wait for the rest only if none did."
            }
        }
    }
}
