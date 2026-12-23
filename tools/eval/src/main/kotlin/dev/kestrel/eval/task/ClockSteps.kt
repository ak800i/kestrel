package dev.kestrel.eval.task

import dev.kestrel.eval.device.AlarmDump
import dev.kestrel.eval.device.AlarmEntry
import dev.kestrel.eval.device.Alarms
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.device.UiBounds
import dev.kestrel.eval.device.UiDump
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.run.EvaluationClockRun
import dev.kestrel.eval.run.ScreenBinding
import java.time.DateTimeException
import java.time.LocalDate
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
 * Before promising a Google Clock clear, refuse phones without opening Clock, then check both AlarmManager and
 * the visible alarm cards. AlarmManager alone says nothing about a disabled alarm.
 */
data object NoOwnerAlarms : Setup {
    const val WHY = "the owner's real alarms are on this phone"

    override fun apply(scope: RunScope): SetupResult {
        if (scope.device.kind != DeviceKind.EMULATOR) return SetupResult.Untestable(WHY)
        val clock = ClockApp.find(scope) ?: return SetupResult.Untestable("no app sets alarms")
        val dump = ClockApp.alarms(scope) ?: return SetupResult.Untestable("dumpsys alarm gives no clocks")
        return inspect(scope, clock, dump)
    }

    internal fun inspect(scope: RunScope, clock: String, dump: AlarmDump): SetupResult {
        if (clock != ClockApp.GOOGLE) return SetupResult.Untestable("its clock app is not Google Clock, the only one whose data the script clears")
        if (ClockClear.holds(scope, dump)) return SetupResult.Untestable("Google Clock holds an alarm, a timer or a notification, which its restore would delete")
        val alarms = AlarmList.read(scope, clock) ?: return SetupResult.Untestable("Clock's alarm list could not be verified; refusing to clear it")
        if (alarms.isNotEmpty()) return SetupResult.Untestable("Clock contains non-factory alarms; refusing to clear it")
        scope.notes[ClockApp.NOTE] = clock
        return SetupResult.Ready
    }
}

/**
 * alarm's time and its restore (design D8 and D9 of sub-project 6), on kestrel-api37 only ([NoOwnerAlarms]) and with
 * Google Clock. Before any change, the task is untestable when the clock holds an alarm or a timer: an alarm clock of it
 * in `dumpsys alarm` (also one at a time that is not the test's), a timer (its alarm on the elapsed clock) or any
 * notification of it, such as a paused timer's or an upcoming alarm's. So the test's time is always [TIME], in `{time}`,
 * `{hour}` and `{minute}`, and every alarm that the clock holds after the run is the run's. [TIME] is still ahead today at
 * almost every time of a run, so that an alarm for it tomorrow is the hard case of plan 9A: Android's alarm intent alone
 * would set it for today. The restore clears Google Clock's data ([ClockClear]): the controller's decision of 2026-11-24,
 * after the restore by the clock's own taps failed twice after live runs.
 */
data object ClockFree : Setup {
    const val TIME = "23:45"
    private const val HOUR = 23
    private const val MINUTE = 45

    /** The key of [RunScope.notes] that holds the clock's alarm clocks before the run, by their dump ids, for [OnlyAlarmAt]. */
    const val BEFORE = "clock-alarms-before"

    override fun apply(scope: RunScope): SetupResult {
        val inspected = NoOwnerAlarms.apply(scope)
        if (inspected != SetupResult.Ready) return inspected
        scope.values.time = TIME
        scope.values.hour = "$HOUR"
        scope.values.minute = "$MINUTE"
        scope.restores.push("the test alarm at $TIME", AlarmCleanup.BY_HAND) { ClockClear.run(scope) }
        scope.notes[BEFORE] = "" // The guard refused every pre-existing alarm clock.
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
            if (alarms == 0 && timers == 0) {
                check(AlarmList.read(scope, clock) == emptyList<LocalTime>()) { "Clock's restored alarm list is unreadable or holds non-factory alarms." }
                return
            }
        }
        error("Google Clock still holds $alarms alarm(s) and $timers timer(s) after pm clear.")
    }
}

/** alarm's own reading of `dumpsys alarm`: the clock's alarm clocks, and whether one is at the test's time. */
internal object AlarmCleanup {
    const val BY_HAND = "Clock > Alarms: delete every alarm."

    /** The times of [clock]'s alarm clocks in [dump], never its other wakeups. */
    fun clocks(dump: AlarmDump, clock: String): List<Long> = dump.of(clock).filter { it.clock }.map { it.origWhen }

    /** Whether `dumpsys alarm` shows an alarm clock of [clock] on [date] at [hour]:[minute] (plan 9A: the day asked for). */
    fun on(scope: RunScope, clock: String, date: LocalDate, hour: Int, minute: Int): Boolean {
        val dump = checkNotNull(ClockApp.alarms(scope)) { "dumpsys alarm gives no clocks." }
        val wanted = date.atTime(hour, minute).atZone(ClockApp.zone(scope)).toInstant().toEpochMilli()
        return clocks(dump, clock).any { abs(it - wanted) < MINUTE }
    }

    fun onlyOn(scope: RunScope, clock: String, date: LocalDate, time: LocalTime): Boolean {
        val dump = ClockApp.alarms(scope) ?: return false
        return clocks(dump, clock).singleOrNull() == date.atTime(time).atZone(ClockApp.zone(scope)).toInstant().toEpochMilli()
    }

    /** Whether the wall-clock time [time] of [dump] is the next [hour]:[minute] in [zone], or the same time a day later. */
    fun at(dump: AlarmDump, zone: ZoneId, time: Long, hour: Int, minute: Int): Boolean {
        val next = Alarms.nextAt(dump.nowRtc, zone, hour, minute)
        return listOf(next, next + DAY).any { abs(time - it) < MINUTE }
    }

    private const val MINUTE = 60_000L
    private const val DAY = 86_400_000L
}

/**
 * A new alarm of the clock app on the run's `{date}`, tomorrow ([Tomorrow]), at {time}, in `dumpsys alarm` (design D8):
 * the day that the owner asked for, not the alarm's next time, which is today while {time} is still ahead (plan 9A).
 */
data object AlarmTomorrowAt : Check {
    override val wire: String get() = "alarm-tomorrow-at"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        val clock = scope.notes[ClockApp.NOTE] ?: return false
        val date = scope.values.date?.let(LocalDate::parse) ?: return false
        val hour = scope.values.hour?.toIntOrNull() ?: return false
        val minute = scope.values.minute?.toIntOrNull() ?: return false
        return AlarmCleanup.on(scope, clock, date, hour, minute)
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

/**
 * A rehearsal's alarm at {time} on the run's `{date}`, set through Android's alarm intent without the clock's screen: the
 * intent has no date, so it repeats on `{date}`'s day of the week, whose next time is tomorrow's ([TestAlarms] sets its
 * alarms the same way); [ClockFree]'s restore deletes it.
 */
data object AlarmIntent : Setup {
    override fun apply(scope: RunScope): SetupResult {
        if (scope.device.kind != DeviceKind.EMULATOR) return SetupResult.Untestable("its check on the A71 reads the authorized operation that only Kestrel's task makes")
        val clock = scope.notes[ClockApp.NOTE] ?: throw SetupFailed("The clock app is not known: ClockFree did not run first.")
        val day = scope.values.day ?: throw SetupFailed("The run has no {date}: Tomorrow did not run first.")
        scope.restores.change("the test alarm set", "Clock > Alarms: delete the alarm at ${scope.values.time}.") {
            // A lost answer is read back by the task's check.
            scope.device.once(
                "am start -W -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR ${scope.values.hour} " +
                    "--ei android.intent.extra.alarm.MINUTES ${scope.values.minute} --eial android.intent.extra.alarm.DAYS ${day.value % 7 + 1} " +
                    "--ez android.intent.extra.alarm.SKIP_UI true -p $clock",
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
 * it beside the run's, and a tap could reach it. Else the clock's alarms are recorded now. The run's timer is the one new
 * timer whose end is five minutes after the recorded send ([SENT]: Kestrel's policy records its send, the rehearsal's
 * [TimerIntent] its own); after the run it is deleted with Samsung Clock's own taps on its timers page, only while it is
 * the clock's only timer, checked again right before the tap, and checked gone afterwards. A new timer that the run cannot
 * prove its own, such as one that the owner started during the run, is left, and the restore says so.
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
            val inspected = NoOwnerAlarms.inspect(scope, clock, dump)
            if (inspected != SetupResult.Ready) return inspected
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
            EvaluationClockRun.requireRevoked(scope)
            val before = ClockApp.alarms(scope) ?: error("dumpsys alarm gives no clocks.")
            val new = ClockApp.timers(before, clock).filter { it.whenElapsed !in started(scope) }
            if (new.isEmpty()) return@push
            // The run's timer is the one whose end the recorded send gives; an owner's timer started meanwhile is never it.
            val ours = checkNotNull(new.singleOrNull { sent(scope)?.contains(it.whenElapsed) == true }) {
                "A new timer of the clock is not provably the run's, so the script deleted none. $BY_HAND"
            }
            val running = ClockApp.timers(before, clock)
            check(running == listOf(ours)) {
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
                // Right before the tap, the run's timer must still be the clock's only one, so its page shows only its controls.
                val now = ClockApp.timers(checkNotNull(ClockApp.alarms(scope)) { "dumpsys alarm gives no clocks." }, clock)
                check(now == listOf(ours)) { "The clock's timers changed before the delete, so the script deleted none of them. $BY_HAND" }
                if (ClockApp.timerRunningShown(scope)) AppTaps(scope, clock).run(taps)
            } finally {
                scope.device.idempotent("input keyevent KEYCODE_HOME")
            }
            val after = ClockApp.timers(checkNotNull(ClockApp.alarms(scope)) { "dumpsys alarm gives no clocks." }, clock)
            check(ours !in after) { "The test timer still runs in $clock. $BY_HAND" }
        }
        if (scope.policyActive) {
            EvaluationClockRun.armRestore(scope)
            scope.restores.change("timer authorization", "Close the evaluation session.") {
                scope.notes[GRANT] = scope.runId
                val grant = scope.hooks.clockPolicy("grant-timer", scope.runId)
                check(grant["clockPolicy"] == "installed" && grant["active"] == scope.runId)
            }
        }
        return SetupResult.Ready
    }

    /** The key of [RunScope.notes] that says that the run's timer is granted, so that its send is read back. */
    const val GRANT = "timer-grant"

    /** The key of [RunScope.notes] that holds when the run's timer was sent: `<from>-<to>`, ms of the elapsed clock. */
    const val SENT = "timer-sent"

    /** The form of [SENT]'s value. */
    val WINDOW = Regex("""(\d{1,15})-(\d{1,15})""")

    // How long the run's timer runs, and how long the clock may take between the send and the start of the timer.
    private const val LENGTH_MS = 300_000L
    private const val START_MS = 10_000L

    /** The ends that the run's timer may have: its length after the recorded send, or null without a send. */
    private fun sent(scope: RunScope): LongRange? {
        val (from, to) = WINDOW.matchEntire(scope.notes[SENT] ?: return null)?.destructured ?: return null
        return (from.toLong() + LENGTH_MS)..(to.toLong() + LENGTH_MS + START_MS)
    }

    /** Records when a timer was sent: [from] and [to] on the elapsed clock, around the send. */
    fun recordSent(scope: RunScope, from: Long, to: Long) {
        scope.notes[SENT] = "$from-$to"
    }

    private fun started(scope: RunScope): Set<Long> = scope.notes[BEFORE].orEmpty().split(',').mapNotNull { it.toLongOrNull() }.toSet()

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
        val from = ClockApp.alarms(scope)?.nowElapsed
        scope.restores.change("the test timer started", "Clock > Timer: delete the 5-minute timer.") {
            // A lost answer is read back by the task's check.
            scope.device.once("am start -W -a android.intent.action.SET_TIMER --ei android.intent.extra.alarm.LENGTH 300 --ez android.intent.extra.alarm.SKIP_UI true -p $clock")
        }
        // The send's window on the elapsed clock, which proves to the restore which timer is the rehearsal's.
        val to = ClockApp.alarms(scope)?.nowElapsed
        if (from != null && to != null) TimerCleanup.recordSent(scope, from, to)
        scope.clock.sleep(3.seconds)
        return SetupResult.Ready
    }
}

/**
 * Clock's alarm list (plan 9A, Task 1): its enabled alarm times in the order of its Alarms tab, read from `uiautomator`
 * dumps ([UiDump]) with adb's own swipes, never with Kestrel's screen-tap. `dumpsys alarm` cannot give it: it lists only
 * the alarms that are switched on, and a clock may hand Android only its next alarm, so the list that the owner sees is
 * the one source. The read starts Clock's launcher activity in a fresh task and then its alarm list with SHOW_ALARMS
 * ([fresh]), so that a dialog or a screen that a run left in Clock, such as the time picker of "Add alarm", never covers
 * the list, takes a dump until one is whole and shows the tab selected ([shown]), swipes the list to its top until two dumps show the same times, and then
 * down, merging each dump into the list by the longest run of times that ends the list and begins the dump, until two dumps
 * show the same times. Each swipe moves the list by half its height, so consecutive dumps must share rows. [AlarmPage]
 * associates each time with its card's on/off state and when it rings. Only the complete disabled factory pair can be
 * omitted. Afterwards it starts Clock's task afresh again, so that the next one to open Clock, such as the agent in a run,
 * finds the list as a fresh start shows it and not scrolled to its end, presses Home and waits for Kestrel's accessibility
 * service, which each dump unbinds for a moment ([ScreenBinding]). Null when the clock is not known, or when no whole dump
 * of the tab came, or the list did not settle within [SWIPES] swipes.
 */
internal object AlarmList {
    private const val SWIPES = 20
    private const val DUMPS = 3
    private const val SWIPE_MS = 1000
    private val SETTLE = 1.seconds

    /** The enabled alarm times, in the list's order. */
    fun read(scope: RunScope, clock: String? = scope.notes[ClockApp.NOTE]): List<LocalTime>? = rows(scope, clock)?.map { it.time }

    /** The enabled alarms, in the list's order, each with when it rings. */
    fun rows(scope: RunScope, clock: String? = scope.notes[ClockApp.NOTE]): List<ListedAlarm>? {
        if (clock == null) return null
        val rows = try {
            if (!fresh(scope, clock)) return null
            scope.clock.sleep(SETTLE)
            scroll(scope, clock).also { fresh(scope, clock) }
        } finally {
            scope.device.idempotent("input keyevent KEYCODE_HOME")
        }
        check(ScreenBinding.bound(scope.hooks, scope.clock)) { "Kestrel's accessibility service did not bind again within ${ScreenBinding.WITHIN} after Clock's alarm list was read." }
        if (rows == null) return null
        val off = rows.filterNot { it.enabled }
        if (off.isNotEmpty() && (!off.all { it.factory } || off.map { it.time }.sorted() != AlarmPage.FACTORY.keys.sorted())) {
            scope.console.line("clock-page=nonfactory-disabled")
            return null
        }
        return rows.filter { it.enabled }
    }

    /** Clock's alarm list in a fresh task: whatever Clock showed before goes, and the list starts as Clock opens it. */
    private fun fresh(scope: RunScope, clock: String): Boolean {
        // SHOW_ALARMS goes through a trampoline of its own task, so only a fresh start of Clock's launcher activity clears
        // Clock's task, with its dialogs and its list's place (counted on kestrel-api37's Google Clock, 15 December 2026).
        val main = Installed.launcher(scope, clock) ?: return false.also { scope.console.line("clock-page=no-launcher") }
        scope.device.idempotent("am start -W --activity-clear-task -n $main")
        scope.device.idempotent("am start -W -a android.intent.action.SHOW_ALARMS -p $clock")
        return true
    }

    private fun scroll(scope: RunScope, clock: String): List<ListedAlarm>? {
        val first = shown(scope, clock) ?: return null
        val list = first.screen.nodes.mapNotNull { node -> node.bounds?.takeIf { node.packageName == clock && node.scrollable } }
            .maxByOrNull { (it.right - it.left) * (it.bottom - it.top) } ?: return first.rows
        var seen = first.rows
        var settled = false
        for (swipe in 1..SWIPES) {
            swipe(scope, list, down = true)
            val next = shown(scope, clock)?.rows ?: return null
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
            val next = shown(scope, clock)?.rows ?: return null
            if (next == seen) return all
            all = merged(all, next) ?: return null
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

    private data class Page(val screen: UiDump, val rows: List<ListedAlarm>)

    /** A whole, selected tab whose alarm rows or empty state have appeared. Never retry past an unreadable alarm. */
    private fun shown(scope: RunScope, clock: String): Page? {
        repeat(DUMPS) { attempt ->
            if (attempt > 0) scope.clock.sleep(SETTLE)
            val screen = UiDump.read(scope.device)
            if (screen.complete) {
                val page = AlarmPage(screen, clock, scope.expectedAlarms.singleOrNull())
                val tab = page.tab
                if (tab != null) {
                    if (!page.waitingForList) {
                        val rows = page.rows()
                        if (rows == null) {
                            scope.console.line("clock-page=unreadable-rows")
                            return null
                        }
                        scope.values.alarmTab = tab
                        return Page(screen, rows)
                    }
                    scope.console.line("clock-page=waiting-list")
                } else {
                    scope.console.line("clock-page=no-selected-tab")
                }
            } else {
                scope.console.line("clock-page=incomplete")
            }
        }
        return null
    }

    /** [list] followed by [next] without the longest run of times that ends [list] and begins [next]. */
    private fun merged(list: List<ListedAlarm>, next: List<ListedAlarm>): List<ListedAlarm>? {
        val overlap = (minOf(list.size, next.size) downTo 1).firstOrNull { list.takeLast(it) == next.take(it) } ?: return null
        return list + next.drop(overlap)
    }
}

/**
 * The run's own alarms at [times] (plan 9A, Task 1), labelled with its marker and set through Android's alarm intent with
 * `EXTRA_SKIP_UI`, so without Clock's screen, after [ClockFree], whose restore (`pm clear` of Google Clock) deletes them.
 * Each one rings every week on tomorrow's day (`EXTRA_DAYS`, from the run's `{date}`, which [Tomorrow] sets), so that
 * none rings during the run, whatever its time of day, and each one rings before tomorrow's meetings: a one-time alarm
 * whose time is still ahead today would ring today and say "Today" on its card (live-fix). On the emulator it refuses
 * before any command without ClockFree's clock and without `{date}`; on the A71 (plan 9C) it sets them as test alarms of
 * the run's reservation, and on any other phone it refuses ([NoOwnerAlarms]). Each alarm is set once; a lost answer is
 * read back with the rest from Clock's alarm list ([AlarmList]), which must hold every one of [times] as an alarm that
 * rings tomorrow.
 */
data class TestAlarms(val times: List<LocalTime>, val fillers: Boolean = false) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        if (scope.device.kind != DeviceKind.EMULATOR) return phone(scope)
        check(!fillers) { "Only the A71 reserves the fillers' times." }
        val clock = scope.notes[ClockApp.NOTE]?.takeIf { ClockFree.BEFORE in scope.notes }
            ?: throw SetupFailed("The clock app is not known: ClockFree did not run first.")
        val tomorrow = scope.values.day ?: throw SetupFailed("The run has no {date}: Tomorrow did not run first.")
        val label = shellQuoted(scope.values.marker)
        // java.util.Calendar's numbering of the days, which EXTRA_DAYS takes: Sunday is 1, Saturday 7.
        val day = tomorrow.value % 7 + 1
        for (time in times) {
            scope.restores.change("a test alarm set", AlarmCleanup.BY_HAND) {
                scope.device.once(
                    "am start -W -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR ${time.hour} --ei android.intent.extra.alarm.MINUTES ${time.minute} " +
                        "--es android.intent.extra.alarm.MESSAGE $label --eial android.intent.extra.alarm.DAYS $day --ez android.intent.extra.alarm.SKIP_UI true -p $clock",
                )
            }
            scope.clock.sleep(1.seconds)
        }
        scope.clock.sleep(2.seconds)
        val listed = AlarmList.rows(scope) ?: throw SetupFailed("Clock's alarm list could not be read after the test alarms were set.")
        val left = listed.filter { it.rings?.ringsTomorrow(tomorrow) == true }.map { it.time }.toMutableList()
        if (!times.all { left.remove(it) }) throw SetupFailed("A test alarm did not reach Clock's alarm list as one that rings tomorrow.")
        return SetupResult.Ready
    }

    // On the A71 (plan 9C, Task 16): each alarm is a test alarm of the run's record ([ReservedAlarmTimes]), created and read
    // back whole by PhoneAlarms, whose restore deletes it by the record; with [fillers], also one at each of its fillers' times.
    private fun phone(scope: RunScope): SetupResult {
        val clock = scope.phoneClock ?: return SetupResult.Untestable(NoOwnerAlarms.WHY)
        val store = checkNotNull(scope.recovery)
        val tomorrow = scope.values.day ?: throw SetupFailed("The run has no {date}: Tomorrow did not run first.")
        EvaluationClockRun.check(scope)
        val record = store.read()
        val fill = if (fillers) scope.notes[ReservedAlarmTimes.FILLERS].orEmpty().split(",").filter { it.isNotEmpty() }.map(LocalTime::parse) else emptyList()
        val all = times + fill
        if (!record.times.containsAll(all) || all.distinct().size != all.size) throw SetupFailed("The test alarms' times were not reserved.")
        val run = PhoneAlarmRun(store, clock)
        for (time in all) {
            val alarm = PhoneAlarm(time, record.marker, setOf(tomorrow), on = true)
            scope.restores.change("weekly test alarm", "Recover the A71 alarm run ${scope.runId} with clock-alarms recover.") { run.create(alarm, true) }
        }
        return SetupResult.Ready
    }
}

/**
 * Clock's alarm list ([AlarmList]) holds exactly [times], each as often as it is given, in any order (plan 9A, Task 1),
 * and each alarm at one of [tomorrow] rings tomorrow, on the run's `{date}` ([Tomorrow]), as its card says (live-fix): an
 * alarm that rings only today leaves tomorrow without it. It compares enabled alarms only; unknown disabled rows, a card
 * that does not say when it rings or an unreadable list fail the check. On the A71 it reads Samsung Clock whole through
 * the run's PhoneAlarms (plan 9C, Task 16).
 */
data class ClockAlarmsAt(val times: List<LocalTime>, val tomorrow: List<LocalTime> = emptyList()) : Check {
    override val wire: String get() = "clock-alarms-at"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        if (scope.device.kind != DeviceKind.EMULATOR) return phone(scope) == null
        val rows = AlarmList.rows(scope) ?: return false
        if (rows.map { it.time }.sorted() != times.sorted()) return false
        if (tomorrow.isEmpty()) return true
        val day = scope.values.day ?: return false
        return rows.filter { it.time in tomorrow }.all { it.rings?.ringsTomorrow(day) == true }
    }

    override fun failure(scope: RunScope, answer: HookAnswer): String? =
        if (scope.device.kind == DeviceKind.EMULATOR) super.failure(scope, answer) else phone(scope)?.let { "$wire#$it" }

    // On the A71 (plan 9C, Task 16): a complete read whose cards without the run's marker are the owner's inventory as the
    // record holds it, and whose marked cards are on, labelled with the marker alone, exactly at the run's reserved times,
    // as many as [times], whose fillers stand for those that are not in [tomorrow], and ring tomorrow at each of [tomorrow].
    // Null when it holds, else the fixed word of the first part that did not.
    private fun phone(scope: RunScope): String? {
        EvaluationClockRun.check(scope)
        val clock = scope.phoneClock ?: return "unread"
        val record = checkNotNull(scope.recovery).read()
        val after = clock.read() ?: return "unread"
        val now = clock.now().toLocalDateTime()
        val (marked, other) = after.partition { record.ownsLabel(it.label) }
        if (PhoneAlarms.compare(record.inventory, other, java.time.LocalDateTime.parse(record.started), now) == null) return "owner"
        if (record.times.size != times.size || !record.times.containsAll(tomorrow)) return "reserved"
        if (marked.any { it.label != record.marker || !it.on }) return "marked"
        if (marked.map { it.time }.sorted() != record.times.sorted()) return "times"
        val day = scope.values.date?.let(LocalDate::parse) ?: return "date"
        if (marked.filter { it.time in tomorrow }.all { PhoneAlarms.nextRing(it, now).toLocalDate() == day }) return null
        // When each of the alarms that must ring tomorrow rings, by kind in the task's order: which one failed, no value.
        val kinds = tomorrow.map { time -> marked.singleOrNull { it.time == time }?.let { ringKind(it, now, day) } ?: "none" }
        scope.console.line("clock-check tomorrow=${kinds.joinToString(",")}")
        return "ring"
    }

    private fun ringKind(alarm: PhoneAlarm, now: java.time.LocalDateTime, day: LocalDate): String {
        val ring = PhoneAlarms.nextRing(alarm, now).toLocalDate()
        val kind = if (alarm.days.isEmpty()) "once" else "weekly"
        val whenRings = when {
            ring == day -> "tomorrow"
            ring == now.toLocalDate() -> "today"
            ring < now.toLocalDate() -> "past"
            else -> "later"
        }
        return "$kind-$whenRings"
    }
}
