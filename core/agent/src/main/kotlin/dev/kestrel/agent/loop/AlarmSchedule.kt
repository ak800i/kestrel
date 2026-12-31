package dev.kestrel.agent.loop

import dev.kestrel.agent.loop.clock.ClockAlarm
import dev.kestrel.agent.loop.clock.ClockApps
import dev.kestrel.agent.loop.clock.ClockCapability
import dev.kestrel.agent.loop.clock.ClockCard
import dev.kestrel.agent.loop.clock.ClockSearch
import dev.kestrel.agent.loop.clock.ClockStep
import dev.kestrel.agent.loop.clock.ClockText
import dev.kestrel.agent.loop.clock.ClockUnread
import dev.kestrel.agent.loop.clock.ClockWords
import dev.kestrel.agent.loop.clock.FiringPlan
import dev.kestrel.agent.port.AlarmDay
import dev.kestrel.agent.port.AlarmIdentity
import dev.kestrel.agent.port.CheckedLaunch
import dev.kestrel.agent.port.ClockControl
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.port.EvaluationClockPolicy
import dev.kestrel.agent.port.Expect
import dev.kestrel.agent.port.GlobalKind
import dev.kestrel.agent.port.OperationState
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
 * The clock's alarm list, which Kestrel reads on screen: `list_alarms` reads it
 * whole, and `set_alarm`, after the launch check cleared its alarm intent, reads it first, and moves an alarm on a later
 * day than its next time there. Android has no API for another app's alarms, so the list is read as the owner would read
 * it: each step reads a fresh snapshot, the clock app names the press or the scroll, and it runs only when the safety check
 * runs it without a question, as Kestrel's own taps before a question do. Kestrel slides the list by half its height, so
 * that its windows overlap, and [ClockListReading] reads each card once by its place in the list. Afterwards Kestrel shows
 * again the app that was in front before the call ([putBack]), unless the task was paused meanwhile, after which the
 * owner's screen stays for the next turn to observe: a task never finds the clock's list, with its "Add alarm", left in
 * front by a tool (plan 9A's release candidate: in a live run of 17 December 2026 the model created an alarm on that screen).
 *
 * Android's alarm intent has no date, so `set_alarm`'s intent sets the alarm for its next time with the clock app's screen
 * shown, and Kestrel then moves it to its date on that screen. The result says truthfully when the alarm rings: on its
 * date once the clock's list shows it there, else on its next day, with what stopped the move, so that the model can ask
 * the owner. Only clock apps with [ClockCapability.MOVE] can take a date; for any other, `set_alarm` sets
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
internal class AlarmSchedule(private val run: TaskRun, private val tool: String, private val target: String?) {
    private val registered = ClockApps.of(target)
    private val app get() = checkNotNull(registered).app
    private var operation: String? = null

    private enum class Dispatched(val description: String) {
        INTENT("the intent"),
        SAVE("Save"),
    }

    private var dispatched: Dispatched? = null

    private suspend fun advance(state: OperationState): Boolean {
        val policy = run.ports.clockPolicy ?: return true
        return operation?.let { policy.advance(it, state) } == true
    }

    /**
     * What the tool did: [Set] with its result and the app in [front] afterwards; or [NotSet] with the step's outcome.
     */
    sealed interface Result {
        /** [stop] is the fixed word of where a move to the alarm's date stopped, or [UNVERIFIED], and null when nothing went wrong (plan 9C, Task 16). */
        class Set(val ok: DataResult.Ok, val front: String?, val stop: String? = null) : Result

        class NotSet(val outcome: Outcome) : Result
    }

    // The clock's alarm list: its [cards], and the screen that showed it last, as [fingerprint] reads it; or why it was not
    // read, a fixed sentence; or the launch check's refusal of the list's intent; or the task's pause, during which the owner
    // may have used the phone.
    private sealed interface Read {
        class Listed(val cards: List<ClockCard>, val screen: ScreenSnapshot) : Read

        class Unread(val why: ClockUnread, val words: String = why.words) : Read

        class Stop(val outcome: Outcome) : Read

        data object Paused : Read
    }

    // The move's result, and whether it stopped at the task's pause.
    private class Move(val ok: DataResult.Ok, val paused: Boolean = false, val stop: String? = null)

    /**
     * `list_alarms`: reads the whole alarm list of the clock that [launch], the list's intent that the launch check cleared,
     * opens, from [front], and shows [front] again; one line per alarm, by its time.
     */
    suspend fun list(launch: CheckedLaunch, front: String?, today: LocalDate): Result {
        if (registered == null || ClockCapability.READ !in registered.capabilities) return Result.NotSet(Outcome.Failed(NOT_READABLE))
        val read = if (open(launch)) scan(today) else Read.Unread(ClockUnread.NO_LIST)
        // After a pause the screen is the owner's: the next turn observes it, and nothing shows the task's app again.
        val shown = if (read == Read.Paused) null else putBack(front, launch.target)
        if (shown == null) return Result.NotSet(Outcome.Failed(notListed(PAUSED)))
        return when (read) {
            is Read.Listed -> Result.Set(listed(read.cards, today), shown.front)
            is Read.Unread -> Result.NotSet(Outcome.Failed(notListed(read.words), read.why.wire))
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
    suspend fun set(call: AgentCall.SetAlarm, now: LocalDateTime, launch: CheckedLaunch, front: String?): Result = try {
        schedule(call, now, launch, front)
    } catch (withdrawn: SteeringGate.Withdrawn) {
        val sent = dispatched ?: throw withdrawn
        run.steering.awaitInput()
        val result = line("New input interrupted verification after ${sent.description}. Check the clock's alarm list before trying again.", call.label)
        Result.Set(result, null, UNVERIFIED)
    }

    private suspend fun schedule(call: AgentCall.SetAlarm, now: LocalDateTime, launch: CheckedLaunch, front: String?): Result {
        val asked = AlarmPlan.Asked.of(call, now.toLocalDate()) ?: return Result.NotSet(Outcome.Failed(ActionMapper.BAD_DATE))
        // The intent that the call's time chose shows the clock's screen only for a move to a later day.
        val initial = asked.plan(now)
        if (registered == null) {
            if (run.ports.clockPolicy != null) return Result.NotSet(Outcome.Failed(EvaluationClockPolicy.REFUSAL))
            val at = firing()
            return when (val plan = asked.plan(at)) {
                is AlarmPlan.Passed -> Result.NotSet(Outcome.Failed(AlarmPlan.passed(call, plan, at.toLocalDate())))
                is AlarmPlan.OnDate -> Result.NotSet(Outcome.Failed(notOnDate(ClockAlarm(asked.time, call.label, plan.date, plan.next, at.toLocalDate()))))
                is AlarmPlan.Intent ->
                    if (run.acting(changes = true) { run.launches.open(launch) }.done) Result.Set(line(asked.line(plan, at), call.label), front = null) else Result.NotSet(Outcome.Failed(DataSteps.NOT_OPENED))
            }
        }
        if (!registered.canCheck) {
            return Result.NotSet(Outcome.Failed(ClockWords.NO_CHECK))
        }
        if (initial is AlarmPlan.OnDate && !registered.canSet(initial)) {
            return Result.NotSet(Outcome.Failed(notOnDate(ClockAlarm(asked.time, call.label, initial.date, initial.next, now.toLocalDate()))))
        }
        suspend fun notSet(reason: String, cause: String? = null): Result {
            val shown = putBack(front, launch.target)
            return Result.NotSet(if (shown == null) Outcome.Failed(unread(PAUSED)) else Outcome.Failed(reason, cause))
        }
        val listed = when (val read = read(now.toLocalDate())) {
            is Read.Stop -> return Result.NotSet(read.outcome)
            Read.Paused -> return Result.NotSet(Outcome.Failed(unread(PAUSED)))
            is Read.Unread -> return notSet(unread(read.words), read.why.wire)
            is Read.Listed -> read
        }
        val at = firing()
        val plan = asked.plan(at)
        if (plan is AlarmPlan.Passed) {
            return notSet(AlarmPlan.passed(call, plan, at.toLocalDate()))
        }
        val firing = FiringPlan.of(asked, app.storedLabel(call.label), at)
        val existing = app.takes(listed.cards, firing)
        val refusal = when {
            plan is AlarmPlan.OnDate && !registered.canSet(plan) ->
                notOnDate(ClockAlarm(asked.time, firing.label, plan.date, plan.next, at.toLocalDate()))
            existing.isNotEmpty() -> taken(firing.time, firing.label, firing.days, existing)
            firing.date != null && listed.cards.any { it.matches(firing.time, firing.label, firing.date) } ->
                "Kestrel set nothing: the clock already has that alarm on the requested date."
            app.maxAlarms?.let { listed.cards.size >= it } == true ->
                "Kestrel set nothing: the clock already holds ${app.maxAlarms} alarms, the most that it keeps. Ask the owner which alarm to delete."
            else -> null
        }
        if (refusal != null) return notSet(refusal)
        run.ports.clockPolicy?.let { policy ->
            val requested = AlarmIdentity(firing.label, firing.time, firing.days, firing.next, firing.date)
            operation = if (call.label == firing.label) policy.authorize(requested) else null
            if (operation == null) return notSet(EvaluationClockPolicy.REFUSAL)
        }
        val shown = run.fresh()
        if (!run.acting(changes = true) { run.launches.open(launch, operation) }.done) return notSet(DataSteps.NOT_OPENED)
        dispatched = Dispatched.INTENT
        if (plan is AlarmPlan.Intent) {
            var stop: String? = null
            val result = if (app.verifyIntent) {
                if (run.gate()) return Result.Set(line("Kestrel could not verify the alarm: $PAUSED."), null, UNVERIFIED)
                val after = read(at.toLocalDate())
                if (after == Read.Paused) return Result.Set(line("Kestrel could not verify the alarm: $PAUSED."), null, UNVERIFIED)
                val added = addedCards(listed.cards, after)?.singleOrNull()
                if (added == null || !added.on || added.time != firing.time || added.label != firing.label ||
                    added.days != firing.days || added.rings != plan.rings
                ) {
                    stop = UNVERIFIED
                    line("Kestrel could not verify the alarm after the intent. Check the clock's alarm list before trying again.")
                } else {
                    line(asked.line(plan, at), firing.label)
                }
            } else {
                line(asked.line(plan, at), firing.label)
            }
            return finish(result, front, launch.target, stop)
        }
        run.ports.screen.waitForOpened(launch.target, ScreenSteps.FRONT_WAIT_MILLIS, shown)
        // The clock's screen shows the alarm for its next time as the intent fired; the move takes it to its date.
        val existed = listed.cards.filter { !it.repeats && it.time == asked.time }
        val alarm = ClockAlarm(asked.time, firing.label, checkNotNull(asked.date), firing.next, at.toLocalDate(), existed)
        if (!advance(OperationState.MOVING)) return Result.Set(stopped(alarm, "the authorization was lost"), null, stop = "authorization")
        val moved = move(alarm, listed)
        return if (moved.paused) Result.Set(moved.ok, null, moved.stop) else finish(moved.ok, front, launch.target, moved.stop)
    }

    private suspend fun finish(result: DataResult.Ok, front: String?, clock: String?, stop: String? = null): Result.Set {
        val shown = putBack(front, clock) ?: return Result.Set(result.copy(footer = "While returning, $PAUSED."), null, stop)
        advance(OperationState.DONE)
        return Result.Set(result, shown.front, stop)
    }

    // The phone's time as the alarm intent fires.
    private fun firing(): LocalDateTime = run.ports.clock.now().toLocalDateTime()

    private suspend fun read(today: LocalDate): Read {
        val launch = when (val checked = run.launches.intent(run.ports.data.showAlarms())) {
            is Launches.Launch.Stop -> return Read.Stop(checked.outcome)
            is Launches.Launch.Go -> checked.launch
        }
        if (launch.target != target) return Read.Stop(Outcome.Failed(unread(ClockUnread.OTHER_APP.words), ClockUnread.OTHER_APP.wire))
        if (!open(launch)) return Read.Unread(ClockUnread.NO_LIST)
        return scan(today)
    }

    // Opens the clock's list through [launch] and waits for the screen that it opened; false when it did not open.
    private suspend fun open(launch: CheckedLaunch): Boolean {
        val shown = run.fresh()
        if (!run.launches.open(launch).done) return false
        run.ports.screen.waitForOpened(launch.target, ScreenSteps.FRONT_WAIT_MILLIS, shown)
        return true
    }

    private suspend fun scan(today: LocalDate, first: ScreenSnapshot? = null): Read {
        val reading = ClockListReading()
        var top = false
        var bottom = false
        // The scroll that showed the screen in front, while its window is still to be read; null for the list's first.
        var scrolled: Direction? = null
        var current = first
        var changed = true
        // The list's window read last: a scroll that leaves it as it was reached the list's end, whatever else changed.
        var last: ClockWindow? = null
        repeat(app.maxSteps) {
            if (run.gate()) return Read.Paused
            val screen = current ?: run.fresh()
            if (changed) {
                val window = app.window(screen, today) ?: return unread(reading, ClockUnread.NO_LIST)
                if (!reading.add(window, scrolled)) return unread(reading, checkNotNull(reading.problem))
                last = window
            }
            val list = app.alarmList(screen)
            if (list == null || (top && bottom)) {
                return when (val result = reading.finish(top || list == null, bottom || list == null)) {
                    is ListRead.Complete -> Read.Listed(result.cards, screen)
                    is ListRead.Incomplete -> unread(reading, result.reason)
                }
            }
            val direction = if (!top) Direction.UP else Direction.DOWN
            act(screen, list, ActionKind.SCROLL, "the alarm list") { moveList(it, direction) }?.let { return unread(reading, ClockUnread.SCROLL, it) }
            // A scroll that left the list's window as it was reached its end, and shows no window to read.
            val next = settled(fingerprint(screen), settles = 1)
            val moved = next != null && last.let { read -> read == null || app.window(next, today)?.sameAs(read) != true }
            current = next ?: screen
            changed = moved
            when {
                moved -> scrolled = direction
                direction == Direction.UP -> top = true
                else -> bottom = true
            }
        }
        return unread(reading, ClockUnread.TOO_MANY)
    }

    // A read that failed, whose trace an evaluation's clock policy keeps as its evidence (plan 9C, Task 16).
    private fun unread(reading: ClockListReading, why: ClockUnread, words: String = why.words): Read.Unread {
        run.ports.clockPolicy?.unread(reading.trace(why))
        return Read.Unread(why, words)
    }

    private class Restored(val front: String?)

    /**
     * Null on pause. Shows again [front], the app that was in front before the tool opened the clock's list: Back while [clock] is in
     * front, as the owner leaves it, then the return to the task's app. The app in front afterwards; nothing changes when
     * the clock itself was in front, which the model had opened, or when the clock is not in front, so that another app,
     * which Kestrel did not open, stays in front for the next turn to observe.
     */
    private suspend fun putBack(front: String?, clock: String?): Restored? {
        if (front == null || front == clock) return Restored(clock)
        var screen = run.fresh()
        ScreenTree.frontWindow(screen)?.packageName.takeIf { it != clock }?.let { return Restored(it) }
        for (attempt in 1..MAX_BACKS) {
            if (ScreenTree.frontWindow(screen)?.packageName != clock) break
            if (run.gate()) return null
            val leave = app.leave(screen)
            val failed = if (leave == null) back(screen) else press(screen, leave)
            if (failed != null) break
            screen = settled(fingerprint(screen), settles = 1) ?: run.fresh()
        }
        if (run.gate()) return null
        run.launches.returnTo(front)
        return Restored(ScreenTree.frontWindow(run.fresh())?.packageName)
    }

    // Kestrel's own Back on the clock's [screen], after the safety check; null when it ran, else why not.
    private suspend fun back(screen: ScreenSnapshot): String? {
        val proposal = Proposal(Tools.BACK, ActionKind.BACK, Category.READING, frontAppLabel = run.label(target))
        if (run.assess(proposal, screen).decision != Decision.Run) return "the safety check did not let Kestrel press Back"
        val outcome = run.ports.screen.act(ScreenAction.Global(GlobalKind.BACK))
        run.log(TaskLog.Kind.ACTION, "$tool: pressed Back in the clock app (${if (outcome.done) "done" else "failed"})")
        if (!outcome.done) return "Kestrel could not press Back"
        run.safety = SafetyCheck.afterAction(proposal, screen, run.fresh(), run.safety)
        return null
    }

    private fun ClockCard.matches(time: LocalTime, label: String?, date: LocalDate): Boolean =
        !repeats && this.time == time && this.label == label?.let(ClockText::words) && rings == date

    private suspend fun move(alarm: ClockAlarm, listed: Read.Listed): Move {
        val search = ClockSearch(app)
        val pressed = mutableSetOf<ClockControl>()
        if (run.gate()) return Move(stopped(alarm, PAUSED), paused = true, stop = "paused")
        // A window that shows no change after the intent is read whole too: Samsung Clock shows its list where the read left it,
        // at its end, where the new card higher up does not show (A71 dry run 12). The read's inventory decides.
        val first = settled(fingerprint(listed.screen), INTENT_SETTLES) ?: run.fresh()
        val inventory = scan(alarm.today, first)
        val problem = inventoryProblem(listed.cards, inventory, alarm, alarm.next)
        if (problem != null) return problem
        var screen = (inventory as Read.Listed).screen
        repeat(app.maxSteps) {
            if (run.gate()) return Move(stopped(alarm, PAUSED), paused = true, stop = "paused")
            val before = fingerprint(screen)
            when (val step = app.step(screen, alarm)) {
                is ClockStep.Moved -> return Move(stopped(alarm, ClockWords.INVENTORY), stop = "moved-unseen")
                is ClockStep.Lost -> return Move(stopped(alarm, step.why), stop = "lost")
                is ClockStep.Press -> {
                    step.control?.let { control ->
                        run.ports.clockPolicy?.observed(control)
                        if (control != ClockControl.MONTH && !pressed.add(control)) return Move(stopped(alarm, UNCHANGED), stop = "repeated")
                    }
                    press(screen, step)?.let { return Move(stopped(alarm, it), stop = "press") }
                    if (step.saves) {
                        dispatched = Dispatched.SAVE
                        if (!advance(OperationState.SAVED)) return Move(line("The alarm could not be verified after Save."), stop = UNVERIFIED)
                    }
                    val next = settled(before, settles = 1)
                    if (step.saves) {
                        val saved = scan(alarm.today, next)
                        return inventoryProblem(listed.cards, saved, alarm, alarm.date) ?: Move(moved(alarm))
                    }
                    screen = next ?: return Move(stopped(alarm, UNCHANGED), stop = "unchanged")
                }
                is ClockStep.Scroll -> {
                    val direction = search.direction(step.direction) ?: return Move(stopped(alarm, ClockWords.NOT_LISTED), stop = "not-listed")
                    act(screen, step.list, ActionKind.SCROLL, "the alarm list") {
                        moveList(it, direction)
                    }?.let { return Move(stopped(alarm, it), stop = "scroll") }
                    val next = settled(before, settles = 1)
                    if (next == null) search.reachedEnd(direction) else screen = next
                }
            }
        }
        return Move(stopped(alarm, ClockUnread.TOO_MANY.words), stop = "too-many")
    }

    private fun addedCards(before: List<ClockCard>, read: Read): List<ClockCard>? {
        if (read !is Read.Listed) return null
        val remaining = read.cards.toMutableList()
        return remaining.takeIf { before.all(remaining::remove) }
    }

    private fun inventoryProblem(before: List<ClockCard>, read: Read, alarm: ClockAlarm, expected: LocalDate): Move? {
        fun problem(why: String, stop: String): Move {
            val result = if (expected == alarm.next) {
                stopped(alarm, why)
            } else {
                line(
                    "Kestrel could not verify the alarm after Save: $why. Check the time and date in the clock app.",
                )
            }
            return Move(result, paused = read == Read.Paused, stop = if (expected == alarm.next) stop else UNVERIFIED)
        }
        if (read == Read.Paused) return problem(PAUSED, "paused")
        if (read is Read.Unread) return problem(read.words, "unread-${read.why.wire}")
        val remaining = addedCards(before, read) ?: return problem(ClockWords.INVENTORY, "inventory")
        val matches = remaining.filter { it.on && it.matches(alarm.time, alarm.label, expected) }
        return when {
            matches.size > 1 -> problem(ClockWords.ALIKE, "alike")
            matches.size == 1 && remaining.size == 1 -> null
            else -> problem(ClockWords.INVENTORY, "inventory")
        }
    }

    private suspend fun press(screen: ScreenSnapshot, step: ClockStep.Press): String? =
        act(screen, step.element, ActionKind.TAP, step.what) {
            if (step.exactCell) ScreenAction.TapCell(it.key, expect(it)) else ScreenAction.Tap(it.key, expect(it), Press.VERIFIED)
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
        val proposal = Proposal(proposed, kind, Category.ORDINARY_SETTINGS, targetKey = element.key, frontAppLabel = run.label(target))
        if (run.assess(proposal, screen, operation).decision != Decision.Run) return "the safety check did not let Kestrel press $what"
        val outcome = run.act(proposal, screen, operation, action(element))
        run.log(TaskLog.Kind.ACTION, "$tool: ${if (kind == ActionKind.SCROLL) "scrolled" else "pressed"} $what in the clock app (${if (outcome.done) "done" else "failed"})")
        if (!outcome.done) return "Kestrel could not press $what"
        run.safety = SafetyCheck.afterAction(proposal, screen, run.fresh(), run.safety)
        return null
    }

    private fun moved(alarm: ClockAlarm): DataResult.Ok = line(
        "Kestrel set an alarm for %s that rings once, %s; the clock's alarm list shows it there.".format(Locale.ROOT, hhmm(alarm.time), AlarmDay.words(alarm.date, alarm.today)),
        alarm.label,
    )

    private fun stopped(alarm: ClockAlarm, why: String): DataResult.Ok = line(
        "Kestrel set an alarm for %s that rings once, %s, and could not move it to %s on the clock's screen: %s. Ask the owner whether to keep it.".format(
            Locale.ROOT,
            hhmm(alarm.time),
            AlarmDay.words(alarm.next, alarm.today),
            AlarmDay.words(alarm.date, alarm.today).removePrefix("on "),
            why,
        ),
        alarm.label,
    )

    private fun reason(why: String) = if (why == PAUSED) why else "the list is incomplete: $why"

    private fun unread(why: String): String =
        "Kestrel set nothing: it could not read the clock's alarms first: ${reason(why)}. Ask the owner whether to set it."

    private fun notListed(why: String): String = "Kestrel could not read the clock's alarms: ${reason(why)}"

    // A set alarm's line names its label as a field (the screen's text, untrusted), so that the completion audit reads it (the
    // live alarm-date runs of 26 and 27 December 2026: without it, the audit rejected every correct claim).
    private fun line(text: String, label: String? = null) =
        DataResult.Ok(listOf(DataLine(text, listOfNotNull(label?.takeIf { it.isNotEmpty() }?.let { DataField(LABEL_FIELD, it) }))))

    // The front window's elements as the move reads them, to tell whether a step changed the screen.
    private fun fingerprint(screen: ScreenSnapshot): List<String> {
        val window = ScreenTree.frontWindow(screen)?.id
        return screen.elements.filter { it.windowId == window }.map { "${it.viewId}|${it.text}|${it.contentDescription}|${it.checked}|${it.bounds}" }
    }

    // The list moves by a slide of half its height, which the next window overlaps ([ClockListReading]).
    private fun moveList(list: ScreenElement, direction: Direction): ScreenAction = ScreenAction.Slide(list.key, direction, expect(list))

    private fun expect(element: ScreenElement) =
        Expect(element.label, element.className, element.packageName, editable = element.editable, password = element.password, checkable = element.checkable)

    companion object {
        private const val SETTLE_MILLIS = 1_000L
        private const val INTENT_SETTLES = 5
        private const val PAUSED = "the task was paused"
        private const val UNCHANGED = "the clock's screen did not change"

        // Back from the move's editor, its list and the list's own task, with room to spare.
        private const val MAX_BACKS = 3

        /** The fixed word of an alarm that the clock got and that its list did not show as asked, so that nothing proves it. */
        const val UNVERIFIED = "unverified"

        /** `list_alarms`' result for a clock app whose screens Kestrel does not know. */
        const val NOT_READABLE = "Kestrel cannot read the alarms of this clock app"

        /** `list_alarms`' last line, which names the next step. */
        const val SET_WITH_TOOL = "Set a missing alarm with set_alarm."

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
         * would take as its own: Kestrel set nothing, and the model asks the owner; null when there are none.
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
         * its label, which is the screen's text; then the count and [SET_WITH_TOOL] as the footer, which counts no alarm.
         */
        fun listed(cards: List<ClockCard>, today: LocalDate): DataResult.Ok {
            val lines = cards.sortedWith(compareBy({ it.time }, { it.label.orEmpty() })).map { card ->
                val rings = when {
                    card.days == null -> "every week, on days that Kestrel cannot read"
                    card.days.isNotEmpty() -> AlarmDay.weekly(card.days)
                    card.rings != null -> "once, " + AlarmDay.words(card.rings, today)
                    else -> "once"
                }
                val fixed = "alarm · %s · %s · %s".format(Locale.ROOT, hhmm(card.time), if (card.on) "on" else "off", rings)
                DataLine(fixed, listOfNotNull(card.label?.takeIf { it.isNotEmpty() }?.let { DataField(LABEL_FIELD, it) }))
            }
            val count = if (cards.isEmpty()) "The clock has no alarms." else "${cards.size} ${if (cards.size == 1) "alarm" else "alarms"}."
            return DataResult.Ok(lines, footer = "$count $SET_WITH_TOOL")
        }

        private const val LABEL_FIELD = "label"

        private fun hhmm(time: LocalTime): String = "%02d:%02d".format(Locale.ROOT, time.hour, time.minute)
    }
}
