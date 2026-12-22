package dev.kestrel.agent.loop

import dev.kestrel.agent.port.AlarmDay
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.port.Expect
import dev.kestrel.agent.port.GlobalKind
import dev.kestrel.agent.port.Press
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.agent.tools.ActionMapper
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
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/**
 * The clock's alarm list, which Kestrel reads on Google Clock's screen (plan 9A, the alarm's date): `list_alarms` reads it
 * whole, and `set_alarm`, after the launch check cleared its alarm intent, reads it first, and moves an alarm on a later
 * day than its next time there. Android has no API for another app's alarms, so the list is read as the owner would read
 * it: each step reads a fresh snapshot, [GoogleClock] names the press or the scroll, and it runs only when the safety check
 * runs it without a question, as Kestrel's own taps before a question do. The list's windows overlap as it scrolls, and
 * [ClockListReading] reads each card once by its place in the list. Afterwards Kestrel shows again the app that was in
 * front before the call ([putBack]), unless the task was paused meanwhile, after which the owner's screen stays for the next
 * turn to observe: a task never finds the clock's list, with its "Add alarm", left in front by a
 * tool (plan 9A's release candidate: in a live run of 17 December 2026 the model created an alarm on that screen).
 *
 * Android's alarm intent has no date, so `set_alarm`'s intent sets the alarm for its next time with the clock app's screen
 * shown, and Kestrel then moves it to its date on that screen. The result says truthfully when the alarm rings: on its
 * date once the clock's list shows it there, else on its next day, with what stopped the move, so that the model can ask
 * the owner. Only clock apps whose screens Kestrel knows can take a date ([knows]); for any other, `set_alarm` sets
 * nothing and says so ([notOnDate]).
 *
 * Android's alarm intent takes an alarm of its time and its days, which without days means a one-time alarm, and of its
 * label when it has one, as its own, on or off: it turns it on and sets its next ring (AOSP DeskClock's `HandleApiCalls`),
 * so it would change the owner's alarm, and a move after it would move it. Before every alarm intent Kestrel therefore reads
 * the clock's alarm list ([read]); when such an alarm exists, it sets nothing and says so ([taken]), for the model to ask
 * the owner, and the move never presses a card that the list showed before the intent ([ClockAlarm.existed]). The list of a
 * clock app whose screens Kestrel does not know cannot be read: there the intent alone runs as Android gives it, and
 * `list_alarms` says that Kestrel cannot read its alarms.
 */
internal class AlarmSchedule(private val run: TaskRun, private val tool: String) {
    /**
     * What the tool did: [Set] with its result and the app in [front] afterwards; or [NotSet] with the step's outcome.
     */
    sealed interface Result {
        class Set(val ok: DataResult.Ok, val front: String?) : Result

        class NotSet(val outcome: Outcome) : Result
    }

    // The clock's alarm list: its [cards], and the screen that showed it last, as [fingerprint] reads it; or why it was not
    // read, a fixed sentence; or the launch check's refusal of the list's intent; or the task's pause, during which the owner
    // may have used the phone.
    private sealed interface Read {
        class Listed(val cards: List<ClockCard>, val shown: List<String>) : Read

        class Unread(val why: String) : Read

        class Stop(val outcome: Outcome) : Read

        data object Paused : Read
    }

    // The move's result, and whether it stopped at the task's pause.
    private class Move(val ok: DataResult.Ok, val paused: Boolean = false)

    /**
     * `list_alarms`: reads the whole alarm list of the clock that [launch], the list's intent that the launch check cleared,
     * opens, from [front], and shows [front] again; one line per alarm, by its time.
     */
    suspend fun list(launch: CheckedLaunch, front: String?, today: LocalDate): Result {
        if (!knows(launch.target)) return Result.NotSet(Outcome.Failed(NOT_READABLE))
        val read = if (open(launch)) scan(today, above = { true }, below = { true }) else Read.Unread(NO_LIST)
        // After a pause the screen is the owner's: the next turn observes it, and nothing shows the task's app again.
        val shown = if (read == Read.Paused) null else putBack(front, launch.target)
        return when (read) {
            is Read.Listed -> Result.Set(listed(read.cards, today), shown)
            is Read.Unread -> Result.NotSet(Outcome.Failed(notListed(read.why)))
            Read.Paused -> Result.NotSet(Outcome.Failed(notListed(PAUSED)))
            is Read.Stop -> Result.NotSet(read.outcome)
        }
    }

    /**
     * Sets [call]'s alarm through the alarm intent's [launch], which the launch check cleared at the call's time [now], once
     * the clock's list shows no alarm that the intent would take, moves it to its date when it has a later one, and shows
     * [front] again. The plan is made again when the intent fires ([AlarmPlan.Asked.plan]): the read of the list takes a
     * while, and an alarm whose minute passed meanwhile rings a day later, or on its date has passed and sets nothing.
     */
    suspend fun set(call: AgentCall.SetAlarm, now: LocalDateTime, launch: CheckedLaunch, front: String?): Result {
        val asked = AlarmPlan.Asked.of(call, now.toLocalDate()) ?: return Result.NotSet(Outcome.Failed(ActionMapper.BAD_DATE))
        // The intent that the call's time chose shows the clock's screen only for a move to a later day.
        val moves = asked.plan(now) is AlarmPlan.OnDate
        if (!knows(launch.target)) {
            val at = firing()
            return when (val plan = asked.plan(at)) {
                is AlarmPlan.Passed -> Result.NotSet(Outcome.Failed(AlarmPlan.passed(call, plan, at.toLocalDate())))
                is AlarmPlan.OnDate -> Result.NotSet(Outcome.Failed(notOnDate(ClockAlarm(asked.time, call.label, plan.date, plan.next, at.toLocalDate()))))
                is AlarmPlan.Intent ->
                    if (run.launches.open(launch).done) Result.Set(line(asked.line(plan, at)), front = null) else Result.NotSet(Outcome.Failed(DataSteps.NOT_OPENED))
            }
        }
        val listed = when (val read = read(asked.time, now.toLocalDate())) {
            is Read.Stop -> return Result.NotSet(read.outcome)
            Read.Paused -> return Result.NotSet(Outcome.Failed(unread(PAUSED)))
            is Read.Unread -> return Result.NotSet(Outcome.Failed(unread(read.why))).also { putBack(front, launch.target) }
            is Read.Listed -> read
        }
        taken(asked.time, call.label, asked.days, GoogleClock.alike(listed.cards, asked.time, call.label, asked.days))?.let {
            putBack(front, launch.target)
            return Result.NotSet(Outcome.Failed(it))
        }
        val at = firing()
        val plan = asked.plan(at)
        if (plan is AlarmPlan.Passed) {
            putBack(front, launch.target)
            return Result.NotSet(Outcome.Failed(AlarmPlan.passed(call, plan, at.toLocalDate())))
        }
        val shown = run.fresh()
        if (!run.launches.open(launch).done) return Result.NotSet(Outcome.Failed(DataSteps.NOT_OPENED)).also { putBack(front, launch.target) }
        if (!moves && plan is AlarmPlan.Intent) return Result.Set(line(asked.line(plan, at)), front = putBack(front, launch.target))
        run.ports.screen.waitForOpened(launch.target, ScreenSteps.FRONT_WAIT_MILLIS, shown)
        // The clock's screen shows the alarm for its next time as the intent fired; the move takes it to its date.
        val existed = listed.cards.filter { !it.repeats && it.time == asked.time }
        val alarm = ClockAlarm(asked.time, call.label, checkNotNull(asked.date), AlarmDay.next(asked.time, at), at.toLocalDate(), existed)
        val moved = move(alarm, listed.shown)
        return Result.Set(moved.ok, front = if (moved.paused) null else putBack(front, launch.target))
    }

    // The phone's time as the alarm intent fires.
    private fun firing(): LocalDateTime = run.ports.clock.now().toLocalDateTime()

    // The clock's alarm list, opened by its own intent through the launch check, as far as it shows the alarms of [time]:
    // Google Clock sorts its alarms by their time of day, so a card before the time and one after it, or the list's ends,
    // enclose every alarm of that time.
    private suspend fun read(time: LocalTime, today: LocalDate): Read {
        val launch = when (val checked = run.launches.intent(run.ports.data.showAlarms())) {
            is Launches.Launch.Stop -> return Read.Stop(checked.outcome)
            is Launches.Launch.Go -> checked.launch
        }
        if (!knows(launch.target) || !open(launch)) return Read.Unread(NO_LIST)
        return scan(today, above = { cards -> cards.none { it.time < time } }, below = { cards -> cards.none { it.time > time } })
    }

    // Opens the clock's list through [launch] and waits for the screen that it opened; false when it did not open.
    private suspend fun open(launch: CheckedLaunch): Boolean {
        val shown = run.fresh()
        if (!run.launches.open(launch).done) return false
        run.ports.screen.waitForOpened(launch.target, ScreenSteps.FRONT_WAIT_MILLIS, shown)
        return true
    }

    // The cards of the list in front, scrolling it up while [above] wants the cards above the shown ones and down while
    // [below] wants those below, until the list's end in that direction; each card once by its place in the list.
    private suspend fun scan(today: LocalDate, above: (List<ClockCard>) -> Boolean, below: (List<ClockCard>) -> Boolean): Read {
        val reading = ClockListReading()
        var top = false
        var bottom = false
        // The scroll that showed the screen in front, while its window is still to be read; null for the list's first.
        var scrolled: Direction? = null
        var unread = true
        repeat(MAX_STEPS) {
            if (run.gate()) return Read.Paused
            val screen = run.fresh()
            val window = GoogleClock.window(screen, today) ?: return Read.Unread(NO_LIST)
            if (unread && !reading.add(window, scrolled)) return Read.Unread(UNPLACED)
            val cards = window.cards.mapNotNull { it.card }
            val up = !top && above(cards)
            val down = !bottom && below(cards)
            val list = GoogleClock.alarmList(screen)
            if (list == null || (!up && !down)) return Read.Listed(reading.cards, fingerprint(screen))
            val direction = if (up) Direction.UP else Direction.DOWN
            act(screen, list, ActionKind.SCROLL, "the alarm list") { ScreenAction.Scroll(it.key, direction, expect(it)) }?.let { return Read.Unread(it) }
            // A scroll that left the list as it was reached its end, and shows no window to read.
            unread = settled(fingerprint(screen), settles = 1) != null
            when {
                unread -> scrolled = direction
                up -> top = true
                else -> bottom = true
            }
        }
        return Read.Unread(TOO_MANY)
    }

    /**
     * Shows again [front], the app that was in front before the tool opened the clock's list: Back while [clock] is in
     * front, as the owner leaves it, then the return to the task's app. The app in front afterwards; nothing changes when
     * the clock itself was in front, which the model had opened, or when the clock is not in front, so that another app,
     * which Kestrel did not open, stays in front for the next turn to observe.
     */
    private suspend fun putBack(front: String?, clock: String?): String? {
        if (front == null || front == clock) return clock
        var screen = run.fresh()
        ScreenTree.frontWindow(screen)?.packageName.takeIf { it != clock }?.let { return it }
        for (attempt in 1..MAX_BACKS) {
            if (ScreenTree.frontWindow(screen)?.packageName != clock || back(screen) != null) break
            screen = settled(fingerprint(screen), settles = 1) ?: run.fresh()
        }
        run.launches.returnTo(front)
        return ScreenTree.frontWindow(run.fresh())?.packageName
    }

    // Kestrel's own Back on the clock's [screen], after the safety check; null when it ran, else why not.
    private suspend fun back(screen: ScreenSnapshot): String? {
        val proposal = Proposal(Tools.BACK, ActionKind.BACK, Category.READING, frontAppLabel = run.label(GoogleClock.PACKAGE))
        if (run.assess(proposal, screen).decision != Decision.Run) return "the safety check did not let Kestrel press Back"
        val outcome = run.ports.screen.act(ScreenAction.Global(GlobalKind.BACK))
        run.log(TaskLog.Kind.ACTION, "$tool: pressed Back in the clock app (${if (outcome.done) "done" else "failed"})")
        if (!outcome.done) return "Kestrel could not press Back"
        run.safety = SafetyCheck.afterAction(proposal, screen, run.fresh(), run.safety)
        return null
    }

    private suspend fun move(alarm: ClockAlarm, listed: List<String>): Move {
        var before = listed
        // The intent's own screen may come a moment after the intent: the first step waits longer for it.
        var settles = INTENT_SETTLES
        repeat(MAX_STEPS) {
            if (run.gate()) return Move(stopped(alarm, PAUSED), paused = true)
            // A press or a scroll that left the screen as it was, after the clock's animation, would only repeat itself.
            val screen = settled(before, settles) ?: return Move(stopped(alarm, UNCHANGED))
            settles = 1
            before = fingerprint(screen)
            val stop = when (val step = GoogleClock.step(screen, alarm)) {
                is ClockStep.Moved -> return Move(moved(alarm))
                is ClockStep.Lost -> step.why
                is ClockStep.Press -> act(screen, step.element, ActionKind.TAP, step.what) { ScreenAction.Tap(it.key, expect(it), Press.VERIFIED) }
                is ClockStep.Scroll -> act(screen, step.list, ActionKind.SCROLL, "the alarm list") { ScreenAction.Scroll(it.key, step.direction, expect(it)) }
            }
            if (stop != null) return Move(stopped(alarm, stop))
        }
        return Move(stopped(alarm, TOO_MANY))
    }

    // A fresh screen once it differs from [before], waiting up to [settles] times for the clock's animation; null when it
    // stayed as it was.
    private suspend fun settled(before: List<String>, settles: Int): ScreenSnapshot? {
        var screen = run.fresh()
        repeat(settles) {
            if (fingerprint(screen) != before) return screen
            delay(SETTLE_MILLIS)
            screen = run.fresh()
        }
        return screen.takeIf { fingerprint(it) != before }
    }

    // One press of the move, after the safety check; null when it ran, else why the move stops.
    private suspend fun act(screen: ScreenSnapshot, element: ScreenElement, kind: ActionKind, what: String, action: (ScreenElement) -> ScreenAction): String? {
        val proposed = if (kind == ActionKind.SCROLL) Tools.SCROLL else Tools.TAP
        val proposal = Proposal(proposed, kind, Category.ORDINARY_SETTINGS, targetKey = element.key, frontAppLabel = run.label(GoogleClock.PACKAGE))
        if (run.assess(proposal, screen).decision != Decision.Run) return "the safety check did not let Kestrel press $what"
        val outcome = run.ports.screen.act(action(element))
        run.log(TaskLog.Kind.ACTION, "$tool: ${if (kind == ActionKind.SCROLL) "scrolled" else "pressed"} $what in the clock app (${if (outcome.done) "done" else "failed"})")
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

    private fun unread(why: String): String = "Kestrel set nothing: it could not read the clock's alarms first: $why. Ask the owner whether to set it."

    private fun notListed(why: String): String = "Kestrel could not read the clock's alarms: $why"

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
        private const val INTENT_SETTLES = 5
        private const val PAUSED = "the task was paused"
        private const val UNCHANGED = "the clock's screen did not change"
        private const val TOO_MANY = "it took too many steps"
        private const val NO_LIST = "the clock app did not show its alarm list"
        private const val UNPLACED = "Kestrel could not tell which of the alarms that the scrolled list shows it had read already"

        // Back from the move's editor, its list and the list's own task, with room to spare.
        private const val MAX_BACKS = 3

        /** `list_alarms`' result for a clock app whose screens Kestrel does not know. */
        const val NOT_READABLE = "Kestrel cannot read the alarms of this clock app"

        /** `list_alarms`' last line, which names the next step. */
        const val SET_WITH_TOOL = "Set a missing alarm with set_alarm."

        /** The clock apps whose screens Kestrel knows for an alarm's date. */
        fun knows(packageName: String?): Boolean = packageName == GoogleClock.PACKAGE

        /** `set_alarm`'s result for a clock app that cannot take a date: Kestrel set nothing, and the model asks the owner. */
        fun notOnDate(alarm: ClockAlarm): String =
            "Kestrel set nothing: this clock app sets an alarm that rings once only for its next time, %s %s, not %s. Ask the owner whether he wants it %s instead.".format(
                Locale.ROOT,
                hhmm(alarm.time),
                AlarmDay.words(alarm.next, alarm.today),
                AlarmDay.words(alarm.date, alarm.today),
                AlarmDay.words(alarm.next, alarm.today),
            )

        /**
         * `set_alarm`'s result when the clock already has [alike], the alarms of [time], [label] and [days] that the intent
         * would take as its own ([GoogleClock.alike]): Kestrel set nothing, and the model asks the owner; null when there are none.
         */
        fun taken(time: LocalTime, label: String?, days: Set<DayOfWeek>, alike: List<ClockCard>): String? {
            if (alike.isEmpty()) return null
            val kind = if (days.isEmpty()) "one-time" else "weekly"
            val which = (if (days.isEmpty()) "" else " on these days") + (if (label != null) " with this label" else "")
            val states = alike.map { it.on }.distinct()
            val existing = when (states.size) {
                1 -> "a %s alarm at %s%s that is %s".format(Locale.ROOT, kind, hhmm(time), which, if (states.single()) "on" else "off")
                else -> "%s alarms at %s%s that are on and off".format(Locale.ROOT, kind, hhmm(time), which)
            }
            return "Kestrel set nothing: the clock app already has $existing, and Android's alarm intent would change it instead of adding a new alarm. " +
                "Ask the owner whether to change it."
        }

        /**
         * `list_alarms`' result: one line per alarm of [cards], by its time, with its state, when it rings from [today] and
         * its label, which is the screen's text; then [SET_WITH_TOOL].
         */
        fun listed(cards: List<ClockCard>, today: LocalDate): DataResult.Ok {
            val lines = cards.sortedWith(compareBy({ it.time }, { it.label.orEmpty() })).map { card ->
                val rings = when {
                    card.days == null -> "every week, on days that Kestrel cannot read"
                    card.days.isNotEmpty() -> AlarmDay.weekly(card.days)
                    card.next != null -> "once, " + AlarmDay.words(card.next, today)
                    else -> "once"
                }
                val fixed = "alarm · %s · %s · %s".format(Locale.ROOT, hhmm(card.time), if (card.on) "on" else "off", rings)
                DataLine(fixed, listOfNotNull(card.label?.takeIf { it.isNotEmpty() }?.let { DataField(LABEL_FIELD, it) }))
            }
            val count = if (cards.isEmpty()) "The clock has no alarms." else "${cards.size} ${if (cards.size == 1) "alarm" else "alarms"}."
            return DataResult.Ok(lines + DataLine("$count $SET_WITH_TOOL", emptyList()))
        }

        private const val LABEL_FIELD = "label"

        private fun hhmm(time: LocalTime): String = "%02d:%02d".format(Locale.ROOT, time.hour, time.minute)
    }
}
