package dev.kestrel.agent.loop

import dev.kestrel.agent.port.AlarmDay
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.Expect
import dev.kestrel.agent.port.Press
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.AlarmPlan
import dev.kestrel.agent.tools.Tools
import dev.kestrel.safety.ActionKind
import dev.kestrel.safety.Category
import dev.kestrel.safety.Decision
import dev.kestrel.safety.Proposal
import dev.kestrel.safety.SafetyCheck
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/**
 * `set_alarm` on a later day than its alarm's next time (plan 9A, the alarm's date). Android's alarm intent has no date,
 * so the intent sets the alarm for its next time with the clock app's screen shown, and Kestrel then moves it to its date
 * on that screen, as the owner would: each step reads a fresh snapshot, [GoogleClock] names the press, and the press runs
 * only when the safety check runs it without a question, as Kestrel's own taps before a question do. The result says
 * truthfully when the alarm rings: on its date once the clock's list shows it there, else on its next day, with what
 * stopped the move, so that the model can ask the owner. Only clock apps whose screens Kestrel knows can take a date
 * ([knows]); for any other, `set_alarm` sets nothing and says so ([notOnDate]).
 */
internal class AlarmSchedule(private val run: TaskRun) {
    suspend fun move(call: AgentCall.SetAlarm, plan: AlarmPlan.OnDate, today: LocalDate): DataResult.Ok {
        val alarm = ClockAlarm(LocalTime.of(call.hour, call.minute), call.label, plan.date, plan.next, today)
        var before: List<String>? = null
        repeat(MAX_STEPS) {
            if (run.gate()) return stopped(alarm, PAUSED)
            var screen = run.fresh()
            // A press or a scroll that left the screen as it was, after the clock's animation, would only repeat itself.
            if (fingerprint(screen) == before) {
                delay(SETTLE_MILLIS)
                screen = run.fresh()
                if (fingerprint(screen) == before) return stopped(alarm, UNCHANGED)
            }
            before = fingerprint(screen)
            val stop = when (val step = GoogleClock.step(screen, alarm)) {
                is ClockStep.Moved -> {
                    // set_alarm turned the alarm's switch on: a finish that cites it cites the state that the task's own action gave it.
                    run.lastChecked[step.switch.key] = step.switch.checked
                    return moved(alarm)
                }
                is ClockStep.Lost -> step.why
                is ClockStep.Press -> act(screen, step.element, ActionKind.TAP, step.what) { ScreenAction.Tap(it.key, expect(it), Press.VERIFIED) }
                is ClockStep.Scroll -> act(screen, step.list, ActionKind.SCROLL, "the alarm list") { ScreenAction.Scroll(it.key, step.direction, expect(it)) }
            }
            if (stop != null) return stopped(alarm, stop)
        }
        return stopped(alarm, TOO_MANY)
    }

    // One press of the move, after the safety check; null when it ran, else why the move stops.
    private suspend fun act(screen: ScreenSnapshot, element: ScreenElement, kind: ActionKind, what: String, action: (ScreenElement) -> ScreenAction): String? {
        val tool = if (kind == ActionKind.SCROLL) Tools.SCROLL else Tools.TAP
        val proposal = Proposal(tool, kind, Category.ORDINARY_SETTINGS, targetKey = element.key, frontAppLabel = run.label(GoogleClock.PACKAGE))
        if (run.assess(proposal, screen).decision != Decision.Run) return "the safety check did not let Kestrel press $what"
        val outcome = run.ports.screen.act(action(element))
        run.log(TaskLog.Kind.ACTION, "set_alarm: ${if (kind == ActionKind.SCROLL) "scrolled" else "pressed"} $what in the clock app (${if (outcome.done) "done" else "failed"})")
        if (!outcome.done) return "Kestrel could not press $what"
        run.safety = SafetyCheck.afterAction(proposal, screen, run.fresh(), run.safety)
        return null
    }

    private fun moved(alarm: ClockAlarm): DataResult.Ok =
        line("Kestrel set an alarm for %s that rings once, %s; the clock's alarm list shows it there.".format(Locale.ROOT, hhmm(alarm.time), AlarmDay.words(alarm.date, alarm.today)))

    private fun stopped(alarm: ClockAlarm, why: String): DataResult.Ok = line(
        "Kestrel set an alarm for %s that rings once, %s, and could not move it to %s on the clock's screen: %s. Ask the owner whether to keep it.".format(
            Locale.ROOT,
            hhmm(alarm.time),
            AlarmDay.words(alarm.next, alarm.today),
            AlarmDay.words(alarm.date, alarm.today).removePrefix("on "),
            why,
        ),
    )

    private fun line(text: String) = DataResult.Ok(listOf(DataLine(text, emptyList())))

    // The front window's elements as the move reads them, to tell whether a step changed the screen.
    private fun fingerprint(screen: ScreenSnapshot): List<String> {
        val window = ScreenTree.frontWindow(screen)?.id
        return screen.elements.filter { it.windowId == window }.map { "${it.viewId}|${it.text}|${it.contentDescription}|${it.checked}|${it.bounds}" }
    }

    private fun expect(element: ScreenElement) =
        Expect(element.label, element.className, element.packageName, editable = element.editable, password = element.password, checkable = element.checkable)

    companion object {
        // The list's scrolls, the card, Schedule alarm, a year of months, the date, OK and Save, with room to spare.
        private const val MAX_STEPS = 40
        private const val SETTLE_MILLIS = 1_000L
        private const val PAUSED = "the task was paused"
        private const val UNCHANGED = "the clock's screen did not change"
        private const val TOO_MANY = "it took too many steps"

        /** The clock apps whose screens Kestrel knows for an alarm's date. */
        fun knows(packageName: String?): Boolean = packageName == GoogleClock.PACKAGE

        /** `set_alarm`'s result for a clock app that cannot take a date: Kestrel set nothing, and the model asks the owner. */
        fun notOnDate(call: AgentCall.SetAlarm, plan: AlarmPlan.OnDate, today: LocalDate): String =
            "Kestrel set nothing: this clock app sets an alarm that rings once only for its next time, %s %s, not %s. Ask the owner whether he wants it %s instead.".format(
                Locale.ROOT,
                hhmm(LocalTime.of(call.hour, call.minute)),
                AlarmDay.words(plan.next, today),
                AlarmDay.words(plan.date, today),
                AlarmDay.words(plan.next, today),
            )

        private fun hhmm(time: LocalTime): String = "%02d:%02d".format(Locale.ROOT, time.hour, time.minute)
    }
}
