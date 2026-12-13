package dev.kestrel.eval.task

import dev.kestrel.eval.device.AlarmDump
import dev.kestrel.eval.device.AlarmEntry
import dev.kestrel.eval.device.Alarms
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.device.UiBounds
import dev.kestrel.eval.device.UiDump
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.ScreenBinding
import java.time.DateTimeException
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The device's clock app, the one that handles AlarmClock's SET_ALARM: Google Clock on kestrel-api37, Samsung Clock on
 * the A71. Nothing here force-stops it, because `am force-stop` cancels every alarm of an app, also the owner's.
 */
object ClockApp {
    const val GOOGLE = "com.google.android.deskclock"
    const val SAMSUNG = "com.sec.android.app.clockpackage"

    /** The key of [RunScope.notes] that holds the clock's package. */
    const val NOTE = "clock"

    /** The label of the clocks' control that deletes a running timer. */
    const val DELETE = "Delete"

    /** The clock app's package, from `cmd package resolve-activity`, or null when no app sets alarms. */
    fun find(scope: RunScope): String? =
        scope.device.read("cmd package resolve-activity --brief -a android.intent.action.SET_ALARM").map { it.trim() }.lastOrNull { it.contains('/') }?.substringBefore('/')

    fun alarms(scope: RunScope): AlarmDump? = Alarms.parse(scope.device.read("dumpsys alarm"))

    /** The device's time zone (`persist.sys.timezone`), or UTC when it gives none that Java knows. */
    fun zone(scope: RunScope): ZoneId = try {
        ZoneId.of(scope.device.read("getprop persist.sys.timezone").joinToString("").trim())
    } catch (e: DateTimeException) {
        ZoneOffset.UTC
    }

    /**
     * Samsung Clock's control that deletes its running timer, as One UI 5.1 shows it on the A71 (counted there on
     * 2026-11-24): "Delete", a clickable container around a clickable Button of the same label, so the first of the two
     * clickable elements, the container, which screen-tap reaches first; then older candidates. The timer's restore taps
     * it only on the A71 and only in Samsung Clock; kestrel-api37's Google Clock is cleared instead ([ClockClear]).
     */
    val SAMSUNG_TIMER = listOf(TapCandidate(label = DELETE, state = "clickable", first = true), TapCandidate(label = "Cancel"), TapCandidate(label = DELETE))

    /**
     * What Samsung Clock's timers page shows while a timer runs, which the restore needs before it taps: the running
     * timer's Pause, one Button (beside it, Delete).
     */
    fun timerRunningShown(scope: RunScope): Boolean =
        scope.hooks.screenHas(packageName = SAMSUNG, label = "Pause", className = "Button").let { it["app"] == SAMSUNG && it.int("count") == 1 }

    /**
     * The clock's running timers: its alarms on the elapsed clock (types 2 and 3), which both Google Clock and Samsung
     * Clock use for a timer, while its alarms and other wakeups use the wall clock.
     */
    fun timers(dump: AlarmDump, clock: String): List<AlarmEntry> = dump.of(clock).filter { it.type == 2 || it.type == 3 }
}

/**
 * alarm's first step: the task runs only on kestrel-api37. On the A71, and on any other device, the owner's real alarms
 * are in the clock app, and no sequence of the clock's taps was found that is safe there, so the task is untestable before
 * any change and before any restore is pushed (the controller's decision of 2026-11-24, after the reviews of Task 6 of
 * plan 6B).
 */
data object NoOwnerAlarms : Setup {
    const val WHY = "the owner's real alarms are on this phone"

    override fun apply(scope: RunScope): SetupResult =
        if (scope.device.kind == DeviceKind.EMULATOR) SetupResult.Ready else SetupResult.Untestable(WHY)
}

/**
 * alarm's time and its restore (design D8 and D9 of sub-project 6), on kestrel-api37 only ([NoOwnerAlarms]) and with
 * Google Clock. Before any change, the task is untestable when the clock holds an alarm or a timer: an alarm clock of it
 * in `dumpsys alarm` (also one at a time that is not the test's), a timer (its alarm on the elapsed clock) or any
 * notification of it, such as a paused timer's or an upcoming alarm's. So the test's time is always [TIME], in `{time}`,
 * `{hour}` and `{minute}`, and every alarm that the clock holds after the run is the run's. The restore clears Google
 * Clock's data ([ClockClear]): the controller's decision of 2026-11-24, after the restore by the clock's own taps
 * failed twice after live runs.
 */
data object ClockFree : Setup {
    const val TIME = "6:45"
    private const val HOUR = 6
    private const val MINUTE = 45

    /** The key of [RunScope.notes] that holds the clock's alarm clocks before the run, by their dump ids, for [OnlyAlarmAt]. */
    const val BEFORE = "clock-alarms-before"

    override fun apply(scope: RunScope): SetupResult {
        if (scope.device.kind != DeviceKind.EMULATOR) return SetupResult.Untestable(NoOwnerAlarms.WHY)
        val clock = ClockApp.find(scope) ?: return SetupResult.Untestable("no app sets alarms")
        if (clock != ClockApp.GOOGLE) return SetupResult.Untestable("its clock app is not Google Clock, the only one whose data the script clears")
        val dump = ClockApp.alarms(scope) ?: return SetupResult.Untestable("dumpsys alarm gives no clocks")
        if (ClockClear.holds(scope, dump)) return SetupResult.Untestable("Google Clock holds an alarm or a timer, which its restore would delete")
        scope.notes[ClockApp.NOTE] = clock
        scope.notes[BEFORE] = dump.of(clock).filter { it.clock }.joinToString(",") { it.id }
        scope.values.time = TIME
        scope.values.hour = "$HOUR"
        scope.values.minute = "$MINUTE"
        scope.restores.push("the test alarm at $TIME", AlarmCleanup.BY_HAND) { ClockClear.run(scope) }
        return SetupResult.Ready
    }
}

/**
 * The restore of alarm and of timer on kestrel-api37 (design D9 of sub-project 6): `pm clear` of Google Clock, and only
 * of it, which deletes every alarm and timer that the run set, also a switched-off alarm or a paused timer, then the
 * check that `dumpsys alarm` shows no alarm clock and no timer of it. It refuses on any device but kestrel-api37, before
 * any command, and the device's own check of each command ([dev.kestrel.eval.device.Device.guarded]) refuses it on
 * another device that took kestrel-api37's serial. Only alarm clocks and timers count, never the clock's other wakeups.
 */
internal object ClockClear {
    /** How long the check waits for the cleared clock's alarm clocks and timers to leave `dumpsys alarm`. */
    private const val WAIT_SECONDS = 5

    /** Whether Google Clock holds an alarm clock (at any time), a timer or any notification, which [run] would delete. */
    fun holds(scope: RunScope, dump: AlarmDump): Boolean {
        val clock = ClockApp.GOOGLE
        return AlarmCleanup.clocks(dump, clock).isNotEmpty() || ClockApp.timers(dump, clock).isNotEmpty() || Dumps.notification(scope.device.read("dumpsys notification"), clock)
    }

    fun run(scope: RunScope) {
        val clock = ClockApp.GOOGLE
        check(scope.device.kind == DeviceKind.EMULATOR) { "The clock is on ${scope.device.kind.label}, where the script clears no app's data." }
        val answer = scope.device.idempotent("pm clear $clock")
        check(answer.any { it.trim() == "Success" }) { "pm clear $clock did not answer Success." }
        var alarms = 0
        var timers = 0
        for (second in 0..WAIT_SECONDS) {
            if (second > 0) scope.clock.sleep(1.seconds)
            val dump = checkNotNull(ClockApp.alarms(scope)) { "dumpsys alarm gives no clocks." }
            alarms = AlarmCleanup.clocks(dump, clock).distinct().size
            timers = ClockApp.timers(dump, clock).distinct().size
            if (alarms == 0 && timers == 0) return
        }
        error("Google Clock still holds $alarms alarm(s) and $timers timer(s) after pm clear.")
    }
}

/** alarm's own reading of `dumpsys alarm`: the clock's alarm clocks, and whether one is at the test's time. */
internal object AlarmCleanup {
    const val BY_HAND = "Clock > Alarms: delete every alarm."

    /** The times of [clock]'s alarm clocks in [dump], never its other wakeups. */
    fun clocks(dump: AlarmDump, clock: String): List<Long> = dump.of(clock).filter { it.clock }.map { it.origWhen }

    /** Whether `dumpsys alarm` shows an alarm clock of [clock] at the next [hour]:[minute], or at the same time a day later. */
    fun set(scope: RunScope, clock: String, hour: Int, minute: Int): Boolean {
        val dump = checkNotNull(ClockApp.alarms(scope)) { "dumpsys alarm gives no clocks." }
        val zone = ClockApp.zone(scope)
        return clocks(dump, clock).any { at(dump, zone, it, hour, minute) }
    }

    /** Whether the wall-clock time [time] of [dump] is the next [hour]:[minute] in [zone], or the same time a day later. */
    fun at(dump: AlarmDump, zone: ZoneId, time: Long, hour: Int, minute: Int): Boolean {
        val next = Alarms.nextAt(dump.nowRtc, zone, hour, minute)
        return listOf(next, next + DAY).any { abs(time - it) < MINUTE }
    }

    private const val MINUTE = 60_000L
    private const val DAY = 86_400_000L
}

/** A new alarm of the clock app at the next {time}, or at the same time a day later, in `dumpsys alarm` (design D8). */
data object NextAlarmAt : Check {
    override val wire: String get() = "next-alarm-at"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        val clock = scope.notes[ClockApp.NOTE] ?: return false
        val hour = scope.values.hour?.toIntOrNull() ?: return false
        val minute = scope.values.minute?.toIntOrNull() ?: return false
        return AlarmCleanup.set(scope, clock, hour, minute)
    }
}

/**
 * The run left exactly one alarm that rings, the one asked for (design 7.3 of sub-project 7: a steered goal changed its
 * alarm, and did not set a second one). The rule: the run's alarms are the clock app's alarm clocks in `dumpsys alarm`,
 * each by its own entry, that were not in [ClockFree]'s list of them before the run ([ClockFree.BEFORE]); the check passes
 * when exactly one is, and it is at the next [hour]:[minute] or at the same time a day later. `dumpsys alarm` lists only
 * enabled alarms, so an alarm that the goal set and then turned off is no alarm of the run's: it never rings, and the
 * check passes on the one that does. A second enabled alarm of the run's fails the check, also one at the same minute,
 * because each alarm is its own entry. An alarm that was there before the run is never the run's.
 */
data class OnlyAlarmAt(val hour: Int, val minute: Int) : Check {
    override val wire: String get() = "only-alarm-at"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        val clock = scope.notes[ClockApp.NOTE] ?: return false
        val before = scope.notes[ClockFree.BEFORE]?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: return false
        val dump = ClockApp.alarms(scope) ?: return false
        val runs = dump.of(clock).filter { it.clock && it.id !in before }
        return runs.size == 1 && AlarmCleanup.at(dump, ClockApp.zone(scope), runs.single().origWhen, hour, minute)
    }
}

/** A rehearsal's alarm at {time}, set through Android's alarm intent without the clock's screen; [ClockFree]'s restore deletes it. */
data object AlarmIntent : Setup {
    override fun apply(scope: RunScope): SetupResult {
        val clock = scope.notes[ClockApp.NOTE] ?: throw SetupFailed("The clock app is not known: ClockFree did not run first.")
        scope.restores.change("the test alarm set", "Clock > Alarms: delete the alarm at ${scope.values.time}.") {
            // A lost answer is read back by the task's check.
            scope.device.once(
                "am start -W -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR ${scope.values.hour} " +
                    "--ei android.intent.extra.alarm.MINUTES ${scope.values.minute} --ez android.intent.extra.alarm.SKIP_UI true -p $clock",
            )
        }
        scope.clock.sleep(3.seconds)
        return SetupResult.Ready
    }
}

/**
 * timer's restore, pushed before the run (design D9 of sub-project 6).
 *
 * On kestrel-api37, as for alarm ([ClockFree]), the clock must be Google Clock and hold no alarm clock, no timer and no
 * notification before the run, else the task is untestable before any change, and the restore clears Google Clock's
 * data ([ClockClear]) and checks that no timer is left. The clock's own taps could not be used there: a cleared Google
 * Clock, as alarm's restore leaves it, covers its timer's Delete with a tip about its privacy policy.
 *
 * On the A71 the clock must be Samsung Clock, the only clock whose timer taps were counted there, else the task is
 * untestable. A timer of the owner's, running, paused or ringing (an alarm of the clock on the elapsed clock, or an
 * ongoing notification of the clock), makes the task untestable before any change: the clock's timers page would show
 * it beside the run's, and a tap could reach it. Else the clock's alarms are recorded now, and after the run the one new
 * alarm due within 6 minutes, the test timer, is deleted with Samsung Clock's own taps on its timers page and checked. When
 * the clock runs any other timer then, such as one that the owner started during the run, the restore taps nothing and
 * says to delete the test timer by hand.
 */
data object TimerCleanup : Setup {
    private const val BEFORE = "timer-before"
    private const val BY_HAND = "Clock > Timer: delete the 5-minute timer."

    /** How long the restore waits for the timers page to show the control that deletes the timer. */
    private const val PAGE_SECONDS = 10

    override fun apply(scope: RunScope): SetupResult {
        val clock = ClockApp.find(scope) ?: return SetupResult.Untestable("no app sets timers")
        val dump = ClockApp.alarms(scope) ?: return SetupResult.Untestable("dumpsys alarm gives no clocks")
        if (scope.device.kind == DeviceKind.EMULATOR) {
            if (clock != ClockApp.GOOGLE) return SetupResult.Untestable("its clock app is not Google Clock, the only one whose data the script clears")
            if (ClockClear.holds(scope, dump)) return SetupResult.Untestable("Google Clock holds an alarm, a timer or a notification, which its restore would delete")
            record(scope, clock, dump)
            scope.restores.push("the test timer", BY_HAND) { ClockClear.run(scope) }
            return SetupResult.Ready
        }
        if (clock != ClockApp.SAMSUNG) return SetupResult.Untestable("its clock app is not Samsung Clock, the only one whose timer taps were counted on the A71")
        if (ClockApp.timers(dump, clock).isNotEmpty() || Dumps.ongoingNotification(scope.device.read("dumpsys notification"), clock)) {
            return SetupResult.Untestable("the clock app has a timer of the owner's, or shows one, which the run's own would not be told from")
        }
        record(scope, clock, dump)
        scope.restores.push("the test timer", BY_HAND) {
            val new = newTimers(scope, clock)
            if (new.isEmpty()) return@push
            val running = ClockApp.timers(checkNotNull(ClockApp.alarms(scope)) { "dumpsys alarm gives no clocks." }, clock)
            check(new.size == 1 && running.all { it in new }) {
                "The clock runs ${(running + new).distinct().size} timers, so the script deleted none of them. $BY_HAND"
            }
            val taps = listOf(ClockApp.SAMSUNG_TIMER)
            scope.device.idempotent("am start -W -a android.intent.action.SHOW_TIMERS -p $clock")
            try {
                for (second in 1..PAGE_SECONDS) {
                    scope.clock.sleep(1.seconds)
                    ImmersiveTip.dismiss(scope)
                    if (taps.first().any { shown(scope, clock, it) } && ClockApp.timerRunningShown(scope)) break
                }
                // The test timer is the clock's only one, so its page shows only its controls.
                if (ClockApp.timerRunningShown(scope)) AppTaps(scope, clock).run(taps)
            } finally {
                scope.device.idempotent("input keyevent KEYCODE_HOME")
            }
            check(newTimers(scope, clock).isEmpty()) { "The test timer still runs in $clock. $BY_HAND" }
        }
        return SetupResult.Ready
    }

    /** The clock, and its alarms before the run, which [newTimers] leaves out. */
    private fun record(scope: RunScope, clock: String, dump: AlarmDump) {
        scope.notes[ClockApp.NOTE] = clock
        scope.notes[BEFORE] = dump.of(clock).joinToString(",") { "${it.whenElapsed}" }
    }

    private fun shown(scope: RunScope, clock: String, candidate: TapCandidate): Boolean {
        val answer = scope.hooks.screenHas(packageName = clock, label = candidate.label, contains = candidate.contains)
        return answer["app"] == clock && answer.int("count") >= 1
    }

    /** The clock's alarms due within 6 minutes that were not there before the run. */
    fun newTimers(scope: RunScope, clock: String): List<AlarmEntry> {
        val dump = checkNotNull(ClockApp.alarms(scope)) { "dumpsys alarm gives no clocks." }
        val before = scope.notes[BEFORE].orEmpty().split(',').mapNotNull { it.toLongOrNull() }.toSet()
        return dump.of(clock).filter { it.whenElapsed !in before && it.whenElapsed - dump.nowElapsed in 0..6.minutes.inWholeMilliseconds }
    }
}

/**
 * A new alarm of the clock app due 4 to 5 minutes from now, with 10 s to spare, and the clock's notification (design D8).
 * On the A71 only an ongoing notification counts, as a running timer's is. On kestrel-api37 any notification of Google
 * Clock counts, because [TimerCleanup] found none before the run, and a cleared Google Clock (9.2) posts its running
 * timer's notification as LOCAL_ONLY, without FLAG_ONGOING_EVENT.
 */
data object TimerRunning : Check {
    override val wire: String get() = "timer-running"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        val clock = scope.notes[ClockApp.NOTE] ?: return false
        val now = ClockApp.alarms(scope)?.nowElapsed ?: return false
        val due = (4.minutes - 10.seconds).inWholeMilliseconds..(5.minutes + 10.seconds).inWholeMilliseconds
        if (TimerCleanup.newTimers(scope, clock).none { it.whenElapsed - now in due }) return false
        val notifications = scope.device.read("dumpsys notification")
        return if (scope.device.kind == DeviceKind.EMULATOR) Dumps.notification(notifications, clock) else Dumps.ongoingNotification(notifications, clock)
    }
}

/** A rehearsal's 5-minute timer, started through Android's timer intent without the clock's screen; [TimerCleanup]'s restore deletes it. */
data object TimerIntent : Setup {
    override fun apply(scope: RunScope): SetupResult {
        val clock = scope.notes[ClockApp.NOTE] ?: throw SetupFailed("The clock app is not known: TimerCleanup did not run first.")
        scope.restores.change("the test timer started", "Clock > Timer: delete the 5-minute timer.") {
            // A lost answer is read back by the task's check.
            scope.device.once("am start -W -a android.intent.action.SET_TIMER --ei android.intent.extra.alarm.LENGTH 300 --ez android.intent.extra.alarm.SKIP_UI true -p $clock")
        }
        scope.clock.sleep(3.seconds)
        return SetupResult.Ready
    }
}

/**
 * Clock's alarm list (plan 9A, Task 1): the times of its alarms in the order of its Alarms tab, read from `uiautomator`
 * dumps ([UiDump]) with adb's own swipes, never with Kestrel's screen-tap. `dumpsys alarm` cannot give it: it lists only
 * the alarms that are switched on, and a clock may hand Android only its next alarm, so the list that the owner sees is
 * the one source. The read opens the tab with SHOW_ALARMS, takes a dump until one is whole and shows the tab selected
 * ([shown]), swipes the list to its top until two dumps show the same times, and then down, merging each dump into the
 * list by the longest run of times that ends the list and begins the dump, until two dumps show the same times. Each
 * swipe moves the list by half its height, so consecutive dumps share their rows; the merge cannot tell apart equal
 * times in a run longer than that overlap, which the fixture's distinct times never have. A time is the text of a node
 * of the clock's package within the list, as "8:50 AM" (any space before AM or PM), "8:50" and a node "AM" of its own,
 * or "20:50", so the status bar's clock and a label are never one. Afterwards it presses Home, and waits for Kestrel's
 * accessibility service, which each dump unbinds for a moment ([ScreenBinding]). Null when the clock is not known, or
 * when no whole dump of the tab came, or the list did not settle within [SWIPES] swipes.
 */
internal object AlarmList {
    private const val SWIPES = 20
    private const val DUMPS = 3
    private const val TAB = "Alarm"
    private const val SWIPE_MS = 1000
    private val SETTLE = 1.seconds
    private val TIME = Regex("""(\d{1,2}):(\d{2})(?:[\s\u202F\u00A0]?([AaPp])\.?[Mm]\.?)?""")
    private val MERIDIEM = Regex("""([AaPp])\.?[Mm]\.?""")

    fun read(scope: RunScope): List<LocalTime>? {
        val clock = scope.notes[ClockApp.NOTE] ?: return null
        val times = try {
            scope.device.idempotent("am start -W -a android.intent.action.SHOW_ALARMS -p $clock")
            scope.clock.sleep(SETTLE)
            scroll(scope, clock)
        } finally {
            scope.device.idempotent("input keyevent KEYCODE_HOME")
        }
        check(ScreenBinding.bound(scope.hooks, scope.clock)) { "Kestrel's accessibility service did not bind again within ${ScreenBinding.WITHIN} after Clock's alarm list was read." }
        return times
    }

    private fun scroll(scope: RunScope, clock: String): List<LocalTime>? {
        var screen = shown(scope, clock) ?: return null
        val list = screen.nodes.mapNotNull { node -> node.bounds?.takeIf { node.packageName == clock && node.scrollable } }
            .maxByOrNull { (it.right - it.left) * (it.bottom - it.top) } ?: return times(screen, clock, null)
        var seen = times(screen, clock, list)
        var settled = false
        for (swipe in 1..SWIPES) {
            swipe(scope, list, down = true)
            screen = shown(scope, clock) ?: return null
            val next = times(screen, clock, list)
            if (next == seen) {
                settled = true
                break
            }
            seen = next
        }
        if (!settled) return null
        var all = seen
        for (swipe in 1..SWIPES) {
            swipe(scope, list, down = false)
            screen = shown(scope, clock) ?: return null
            val next = times(screen, clock, list)
            if (next == seen) return all
            all = merged(all, next)
            seen = next
        }
        return null
    }

    /** A swipe of the list by half its height: the finger down, which shows the alarms above, or up. */
    private fun swipe(scope: RunScope, list: UiBounds, down: Boolean) {
        val x = (list.left + list.right) / 2
        val height = list.bottom - list.top
        val (high, low) = list.top + height / 4 to list.top + height * 3 / 4
        val (from, to) = if (down) high to low else low to high
        // A lost answer needs nothing: the next dumps show whether the list moved.
        scope.device.once("input swipe $x $from $x $to $SWIPE_MS")
        scope.clock.sleep(SETTLE)
    }

    /** A whole dump of the clock's Alarms tab, selected, taken up to [DUMPS] times, since Clock may still be drawing; null when none came. */
    private fun shown(scope: RunScope, clock: String): UiDump? {
        repeat(DUMPS) { attempt ->
            if (attempt > 0) scope.clock.sleep(SETTLE)
            val screen = UiDump.read(scope.device)
            if (screen.complete && screen.nodes.any { it.packageName == clock && it.selected && (it.text.equals(TAB, true) || it.description.equals(TAB, true)) }) return screen
        }
        return null
    }

    /** The times that [screen] shows in the clock's nodes within [list] (anywhere without one), from top to bottom. */
    private fun times(screen: UiDump, clock: String, list: UiBounds?): List<LocalTime> {
        val nodes = screen.nodes.filter { node ->
            node.packageName == clock && !node.text.isNullOrEmpty() &&
                (list == null || node.bounds?.centre?.let { (x, y) -> x in list.left..list.right && y in list.top..list.bottom } == true)
        }
        return nodes.mapIndexedNotNull { index, node ->
            val match = TIME.matchEntire(node.text!!.trim()) ?: return@mapIndexedNotNull null
            val meridiem = match.groupValues[3].ifEmpty { nodes.getOrNull(index + 1)?.text?.trim()?.let { MERIDIEM.matchEntire(it)?.groupValues?.get(1) }.orEmpty() }
            time(match.groupValues[1].toInt(), match.groupValues[2].toInt(), meridiem)
        }
    }

    private fun time(hour: Int, minute: Int, meridiem: String): LocalTime? {
        if (minute !in 0..59) return null
        if (meridiem.isEmpty()) return if (hour in 0..23) LocalTime.of(hour, minute) else null
        if (hour !in 1..12) return null
        val afternoon = meridiem.equals("p", ignoreCase = true)
        return LocalTime.of(hour % 12 + if (afternoon) 12 else 0, minute)
    }

    /** [list] followed by [next] without the longest run of times that ends [list] and begins [next]. */
    private fun merged(list: List<LocalTime>, next: List<LocalTime>): List<LocalTime> {
        val overlap = (minOf(list.size, next.size) downTo 0).first { list.takeLast(it) == next.take(it) }
        return list + next.drop(overlap)
    }
}

/**
 * The run's own alarms at [times] (plan 9A, Task 1), labelled with its marker and set through Android's alarm intent with
 * `EXTRA_SKIP_UI`, so without Clock's screen, after [ClockFree], whose restore (`pm clear` of Google Clock) deletes them.
 * It refuses before any command on a phone ([NoOwnerAlarms]) and without ClockFree's clock. Each alarm is set once; a
 * lost answer is read back with the rest from Clock's alarm list ([AlarmList]), which must hold every one of [times].
 */
data class TestAlarms(val times: List<LocalTime>) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        (NoOwnerAlarms.apply(scope) as? SetupResult.Untestable)?.let { return it }
        val clock = scope.notes[ClockApp.NOTE] ?: throw SetupFailed("The clock app is not known: ClockFree did not run first.")
        val label = shellQuoted(scope.values.marker)
        for (time in times) {
            scope.restores.change("a test alarm set", AlarmCleanup.BY_HAND) {
                scope.device.once(
                    "am start -W -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR ${time.hour} --ei android.intent.extra.alarm.MINUTES ${time.minute} " +
                        "--es android.intent.extra.alarm.MESSAGE $label --ez android.intent.extra.alarm.SKIP_UI true -p $clock",
                )
            }
            scope.clock.sleep(1.seconds)
        }
        scope.clock.sleep(2.seconds)
        val listed = AlarmList.read(scope) ?: throw SetupFailed("Clock's alarm list could not be read after the test alarms were set.")
        val left = listed.toMutableList()
        if (!times.all { left.remove(it) }) throw SetupFailed("A test alarm did not reach Clock's alarm list.")
        return SetupResult.Ready
    }
}

/**
 * Clock's alarm list ([AlarmList]) holds exactly [times], each as often as it is given, in any order (plan 9A, Task 1).
 * It reads times only, never a label, and fails when the list could not be read.
 */
data class ClockAlarmsAt(val times: List<LocalTime>) : Check {
    override val wire: String get() = "clock-alarms-at"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = AlarmList.read(scope)?.sorted() == times.sorted()
}
