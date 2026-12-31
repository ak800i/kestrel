package dev.kestrel.agent.loop

import dev.kestrel.agent.DataResultText
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Interruption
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
import dev.kestrel.screen.model.ScreenSnapshot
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
 * [WaitTime] keeps, `wait_for_screen` on the current page and `wait_for_notification` until a notification arrives. A wait for a time of
 * at most [HELD] keeps the screen, as an action does. During every other one he has his phone. When the time comes Kestrel
 * lets him finish typing, says that it goes on, opens the task's app again and reads the screen afresh ([takeBack]); after a
 * notification it does so only once a step needs the screen, since he may only want to hear of it. A run that goes on much too late asks
 * before it does. No wait counts as work, and a run waits at most [MAX_WAITS] times and [MAX_TOTAL] in all, so that no task
 * waits for ever.
 */
internal class WaitSteps(private val run: TaskRun) {
    private var waits = 0
    private var waited = Duration.ZERO

    // The wait that ended by itself and left the owner his phone; null when his words ended it, which ask for the next step.
    private var leftHim: Awaited.Away? = null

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
                wait(call, Awaited.Notification(time, run.ports.clock, watch, thing(call, watching.app), run::quoted))
            }
        }
    }

    suspend fun forScreen(call: AgentCall.WaitForScreen): Done {
        val length = Duration.ofMinutes(call.minutes.toLong())
        if (length > WaitTime.MAX) return Done(call.tool, Outcome.Failed("a task watches a screen for at most ${WaitTime.MAX_MINUTES} minutes. Do not wait in parts"))
        if (tooMuch(length)) return Done(call.tool, Outcome.Failed(ENOUGH))
        if (run.gate()) return run.paused(call.tool)
        val watch = ScreenWatch(call, run.snapshot, run.settings, run.ports.screen)
        watch.refusal()?.let { return Done(call.tool, Outcome.Failed(it)) }
        if (!run.ports.goal.screenWaitUsed) run.trace.screenWaitUsed()
        val clock = run.ports.clock
        return wait(call, Awaited.Screen(WaitTime.lasting(length, clock), clock, watch))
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
        // While he has his phone already, a short wait leaves it to him too.
        val held = awaited is Awaited.Time && left <= HELD && !run.ownerKeepsPhone
        suspend fun listen() = run.ports.owner.whileWaiting(awaited.wait) { ended ->
            coroutineScope {
                val announced = launch { if (waits == 1 || awaited is Awaited.Screen) run.status(announcement(awaited, left)) }
                ended.await().also { announced.cancelAndJoin() }
            }
        }
        val end = when {
            held -> run.limits.waiting {
                delay(time.left())
                WaitEnd.TIME
            }
            // An instant command would take the page and could stop its touch watcher when its question ends.
            awaited is Awaited.Screen -> run.limits.waiting { listen() }
            else -> run.waitForOwner { listen() }
        }
        val took = Duration.ofMillis(clock.elapsedMillis() - started)
        if (awaited is Awaited.Notification && (end == WaitEnd.TIME || end == WaitEnd.CAME)) awaited.decide()
        waited += took
        run.path.waited(took.toSeconds())
        run.trace.waited(awaited.record(end))
        run.hadPhone()
        run.ownerKeepsPhone = !held
        // He spoke to the task: his words come next.
        if (end == WaitEnd.SPOKE) return done(call, "the owner spoke during the wait, which had ${time.left() / MILLIS} seconds left, so it ended. Follow his words; wait again if the wait still holds")
        if (awaited is Awaited.Screen) return screenResult(call, awaited.watch, end)
        check(awaited is Awaited.Away)
        // How late it is because he was away; a pause from here on ends with his own "continue".
        val late = end != WaitEnd.GO_ON && awaited.late() > WaitTime.MUCH_TOO_LATE
        // At a time that he named he expects the next step. Of a notification, or that none came, he may only want to hear.
        if (awaited is Awaited.Notification && end != WaitEnd.GO_ON) {
            holds()
            if (late) ask(awaited.lateQuestion())
            leftHim = awaited
            return done(call, awaited.result(end).text, line = awaited.line)
        }
        val back = if (held) {
            holds()
            if (late) ask(awaited.lateQuestion())
            null
        } else {
            takeBack(front, awaited.takeUnless { end == WaitEnd.GO_ON }, late)
        }
        val result = awaited.result(end)
        return done(call, listOfNotNull(result.text, back).joinToString(". "), after = run.fresh(), kept = result.kept)
    }

    private suspend fun screenResult(call: AgentCall, watch: ScreenWatch, end: WaitEnd): Done {
        fun lost(): Nothing = throw Ended(EndReason.INTERRUPTED, RunCourse.OUTSIDE, interruption = Interruption.SCREEN_LOST)
        if (holds()) lost()
        run.takePhone()
        if (holds()) lost()
        val after = run.ports.screen.reread() ?: lost()
        val matched = watch.confirmed(after) ?: lost()
        val result = when {
            end == WaitEnd.GO_ON -> "the owner ended the screen wait early; the condition was not confirmed"
            matched -> "the screen condition was met. Check the new observation before acting. This step proves the condition only"
            else -> "the screen wait timed out or the condition no longer holds. Tell the owner; do not act on it or wait again unless asked"
        }
        return done(call, result, after = after, kept = matched && end != WaitEnd.GO_ON)
    }

    /**
     * The step of [call], which needs the screen, while the owner still has his phone after a wait (spec 11.7): the model chose
     * it on a screen that is old, so it does not run, the task's app comes back, and the model sees it afresh. After a wait
     * that ended by itself, Kestrel first lets him finish typing and says that it goes on. Null for every other step.
     */
    suspend fun takenBack(call: AgentCall): Done? {
        if (!run.ownerKeepsPhone || !needsScreen(call)) return null
        if (call is AgentCall.WaitForScreen) {
            return Done(call.tool, Outcome.Refused("the owner has the phone. Ask him to return to the page before watching it", rule = null))
        }
        val back = takeBack(run.frontApp(), leftHim, late = false)
        leftHim = null
        val why = listOfNotNull("the screen that you saw is old, because the owner had his phone; nothing was done", back, "Choose again from this screen").joinToString(". ")
        return Done(call.tool, Outcome.Refused(why, rule = null), after = run.fresh(), counted = false)
    }

    // Takes the phone back from the owner and brings [front] in front again. After [awaited], which ended by itself, he may
    // finish typing first and hears that the task goes on, or is asked when it is much too [late]. A lock or a call can come
    // at any point, above all in the minute for typing, so what covers his app waits for the gate both before and after the
    // conversation knows that the task has the phone: the first takes what came until then, the second what came just before.
    private suspend fun takeBack(front: String?, awaited: Awaited.Away?, late: Boolean): String? {
        val typing = awaited != null && !run.waitForOwner(::stopsTyping)
        val continued = holds()
        when {
            awaited == null -> Unit
            late -> ask(awaited.lateQuestion())
            typing && !continued -> ask("${awaited.happened()}, and you're still typing. Should I go on now?")
            else -> run.status(awaited.goingOn())
        }
        run.takePhone()
        holds()
        return back(front)
    }

    // Waits while a lock or a call holds the task; true when one did, and the owner said to continue.
    private suspend fun holds(): Boolean {
        var held = false
        while (run.gate()) held = true
        return held
    }

    // A `finish` that cites only steps, in a task without a send to prove, reads no screen: "tell me when Ana writes" ends so.
    private fun needsScreen(call: AgentCall): Boolean =
        call.tool in Tools.NEEDS_SCREEN && !(call is AgentCall.Finish && run.sends.confirmed.isEmpty() && call.evidence.isNotEmpty() && call.evidence.all { it.target == null })

    private fun done(call: AgentCall, how: String, after: ScreenSnapshot? = null, line: DataLine? = null, kept: Boolean = false): Done {
        val words = "$how. It is ${shown(run.ports.clock.now())} now."
        return Done(
            call.tool, outcome = line?.let { Outcome.DataOk(1) }, result = words, summary = "Step ${run.replies}: $words", last = how,
            data = line?.let { DataResultText.of(DataResult.Ok(listOf(it)), run.redactor, run.quoting) },
            after = after, counted = false,
            // That nothing came is what the step read of the notifications, and evidence as they are.
            read = leftHim != null, proves = kept,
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

    private suspend fun ask(question: String) {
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
        "You can use your phone until then.".takeIf { awaited is Awaited.Away && left >= Awaited.A_MINUTE },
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
                WaitFor.SCREEN -> "The goal was watching a screen until ${shown(end)} at most, $stands. The watch was interrupted. Check the screen afresh; do not assume the condition was met."
                WaitFor.TIME -> "The goal was waiting until ${shown(end)}, $stands; ${if (over) "that wait is over" else "wait for the rest first"}."
                WaitFor.NOTIFICATION ->
                    "The goal was waiting for a notification until ${shown(end)} at most, $stands. One may have come meanwhile: look with ${Tools.LIST_NOTIFICATIONS} first" +
                        if (over) "; that wait is over." else ", and wait for the rest only if none did."
            }
        }
    }
}
