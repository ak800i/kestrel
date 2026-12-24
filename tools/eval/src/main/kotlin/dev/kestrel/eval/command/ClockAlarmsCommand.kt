package dev.kestrel.eval.command

import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.UiBounds
import dev.kestrel.eval.device.UiDump
import dev.kestrel.eval.device.waitUntil
import dev.kestrel.eval.run.EvaluationClockRun
import dev.kestrel.eval.run.HostScripts
import dev.kestrel.eval.run.OwnerPhoneGuard
import dev.kestrel.eval.run.ScreenBinding
import dev.kestrel.eval.task.AlarmState
import dev.kestrel.eval.task.ClockApp
import dev.kestrel.eval.task.EditorExit
import dev.kestrel.eval.task.PhoneAlarm
import dev.kestrel.eval.task.PhoneAlarmPage
import dev.kestrel.eval.task.PhoneAlarmRecord
import dev.kestrel.eval.task.PhoneAlarmRun
import dev.kestrel.eval.task.PhoneAlarmStore
import dev.kestrel.eval.task.PhoneAlarmUi
import dev.kestrel.eval.task.PhoneAlarms
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class ClockAlarmsCommand(private val environment: Environment, command: Command.ClockAlarms) {
    private val session = Session(environment, command.device)
    private val device = session.device
    private val action = command.action
    internal val clock = SamsungPhoneClock(session, environment, capture = action is AlarmAction.Probe)

    fun execute(): Int = session.guarded {
        if (device.kind != DeviceKind.A71) throw Refusal("Clock inventory requires the A71.")
        OwnerPhoneGuard.requireUnlocked(device)
        var start: ZonedDateTime? = null
        val before = when (action) {
            AlarmAction.Count -> {
                start = clock.now()
                clock.read()
            }
            is AlarmAction.Recover -> {
                val store = PhoneAlarmStore(environment.root, action.run)
                val record = store.read()
                start = record.start
                EvaluationClockRun.recoverEverywhere(session.hooks, store, action.run) { PhoneAlarmRun(store, clock).recover() }
                record.inventory
            }
            is AlarmAction.Probe -> {
                val inventory = clock.read()
                val now = clock.now()
                start = now
                val record = PhoneAlarms.reserve(action.run, inventory, 1, now, listOf(action.time))
                val store = PhoneAlarmStore(environment.root, action.run)
                val run = PhoneAlarmRun(store, clock)
                store.create(record)
                try {
                    val label = when (action.label) {
                        "distinct" -> record.marker + "A"
                        "same" -> record.marker
                        "long25" -> PhoneAlarms.longProbeLabel(record.marker)
                        else -> error("Invalid probe label.")
                    }
                    val alarm = PhoneAlarm(action.time, label, rings = PhoneAlarms.firstRing(action.time, now), on = true)
                    val weekly = action.scenario in setOf("weekly", "weekly-same")
                    val base = if (weekly) alarm.copy(rings = null, days = setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)) else alarm
                    run.create(base, action.skipUi, null, interrupt = action.scenario == "interrupted")
                    val taken = when (action.scenario) {
                        "edges" -> {
                            check(inventory.size <= 40)
                            for (suffix in 'B'..'J') {
                                if (clock.scrolled) break
                                run.create(alarm.copy(label = record.marker + suffix), action.skipUi, null)
                                session.console.line("probe=edges verified=${suffix - 'A' + 1}")
                            }
                            check(clock.scrolled) { "No scrolling list within the probe bound." }
                            null
                        }
                        "interrupted" -> null
                        "distinct" -> {
                            run.disable(base)
                            run.create(alarm.copy(label = record.marker + "B"), action.skipUi, null)
                            false
                        }
                        "same", "weekly", "weekly-same" -> {
                            run.disable(base)
                            run.probe(if (action.scenario == "weekly-same") base else alarm, action.skipUi)
                        }
                        "dated" -> {
                            val target = now.toLocalDate().plusMonths(1).withDayOfMonth(5)
                            val dated = alarm.copy(rings = target)
                            run.move(alarm, dated) { clock.editor(alarm, target, "dated") }
                            run.disable(dated)
                            run.probe(alarm, action.skipUi)
                        }
                        else -> {
                            if (action.scenario != null) {
                                val target = now.toLocalDate().plusMonths(1).withDayOfMonth(5)
                                run.inspectEditor(alarm) { clock.editor(alarm, target, action.scenario) }
                            }
                            run.disable(alarm)
                            null
                        }
                    }
                    session.console.line("probe=${action.scenario ?: action.label} skipUi=${action.skipUi} taken=${taken ?: "n/a"}")
                } finally {
                    run.recover()
                }
                inventory
            }
        }
        val after = clock.read()
        val end = clock.now()
        OwnerPhoneGuard.compareAlarms(before, after, start, end, session.console)
        0
    }
}

internal class SamsungPhoneClock(private val session: Session, private val environment: Environment, private val capture: Boolean = false) : PhoneAlarmUi {
    private val device = session.device
    private val scripts = HostScripts(environment.root, environment.processes)
    private var expected: PhoneAlarm? = null
    private var button: UiBounds? = null
    private var recording = emptyList<String>()
    private var ringDay = "tomorrow"
    private var recovery: PhoneAlarmRecord? = null
    private val sentLabels = mutableSetOf<String>()
    var scrolled = false
        private set

    override fun recordRecovery(record: PhoneAlarmRecord) {
        recovery = record
        sentLabels += record.operations.map { it.alarm.label }
        val pending = record.operations.lastOrNull { it.state != AlarmState.DELETED } ?: return
        recording = listOf("-Marker", pending.alarm.label, "-Name", "on")
    }

    override fun inFront() = focused(device)

    private fun focused(on: Device) = on.read("dumpsys window displays").any {
        Regex("""mCurrentFocus=Window\{\S+ \S+ ${Regex.escape(ClockApp.SAMSUNG)}/""").containsMatchIn(it)
    }

    internal fun screenArguments(): List<String> {
        val source = listOf("-Serial", device.serial, "-ClockReader", ProcessHandle.current().pid().toString())
        val related = if (sentLabels.size > 1) listOf("-Related", sentLabels.joinToString(",")) else emptyList()
        return if (capture) source + recording + related + listOf("-RingDay", ringDay) else source
    }

    private fun screen(): UiDump {
        val result = scripts.run("screen.ps1", screenArguments(), 60.seconds)
        if (result.exitCode != 0) incomplete("screen reader")
        if (!ScreenBinding.bound(session.hooks, environment.clock)) incomplete("accessibility binding")
        return UiDump.parse(result.out)
    }

    // Samsung Clock's alarm list in front, by its own intent; the day by which its cards' dates are read.
    private fun showList(): LocalDate {
        device.once("am start -W -a android.intent.action.SHOW_ALARMS -p ${ClockApp.SAMSUNG}") ?: incomplete("launch")
        if (!environment.clock.waitUntil(10.seconds, 500.milliseconds) { focused(device.until(it)) }) incomplete("focus")
        return now().toLocalDate()
    }

    private fun page(day: LocalDate): PhoneAlarmPage {
        var window = screen()
        recovery?.let { window = leaveEditor(window, it) }
        if (expected == null && recording.isNotEmpty() && PhoneAlarmPage.selecting(window)) {
            if (!inFront() || device.once("input keyevent KEYCODE_BACK") == null) incomplete("exit selection")
            window = screen()
        }
        return PhoneAlarmPage.read(window, day) { incomplete(it) } ?: incomplete("list structure")
    }

    override fun read(): List<PhoneAlarm> {
        val day = showList()
        var current = page(day)
        if (!current.scrollable) return current.cards
        fun scan(down: Boolean, establishTop: Boolean = false): List<PhoneAlarm> {
            val windows = mutableListOf(current)
            repeat(MAX_SCROLLS) {
                swipe(current.bounds, down)
                val next = page(day)
                if (next.unchanged(current)) {
                    // At the list's end the window must show its last row whole, never only its empty sliver.
                    if (if (down) next.cutBottom else next.cutTop) incomplete("list end")
                    if (establishTop) return emptyList()
                    return PhoneAlarmPage.complete(if (down) windows else windows.reversed()) ?: incomplete()
                }
                windows += next
                if (next.rowsChanged(current)) scrolled = true
                current = next
            }
            incomplete()
        }
        scan(false, establishTop = true)
        val cards = scan(true)
        if (scan(false) != cards || day != now().toLocalDate()) incomplete()
        return cards
    }

    override fun find(alarm: PhoneAlarm): List<PhoneAlarm>? {
        val day = showList()
        var current = page(day)
        for (down in listOf(true, false)) {
            var swipes = 0
            while (alarm !in current.cards && current.scrollable && swipes++ < MAX_SCROLLS) {
                swipe(current.bounds, down)
                val next = page(day)
                if (next.unchanged(current)) break
                if (next.rowsChanged(current)) scrolled = true
                current = next
            }
        }
        return current.cards.takeIf { alarm in it }
    }

    override fun create(alarm: PhoneAlarm, skipUi: Boolean) {
        check(inFront())
        sentLabels += alarm.label
        ringDay = if (alarm.rings == now().toLocalDate()) "today" else "tomorrow"
        recording = listOf("-Marker", alarm.label, "-Name", "on")
        val extra = "android.intent.extra.alarm"
        val days = if (alarm.days.isEmpty()) "" else " --eial $extra.DAYS " + alarm.days.joinToString(",") { (it.value % 7 + 1).toString() }
        device.once(
            "am start -W -a android.intent.action.SET_ALARM -p ${ClockApp.SAMSUNG} " +
                "--ei $extra.HOUR ${alarm.time.hour} --ei $extra.MINUTES ${alarm.time.minute} " +
                "--es $extra.MESSAGE ${alarm.label} --ez $extra.SKIP_UI $skipUi$days",
        )
        if (!skipUi && inFront()) {
            recording = listOf("-Marker", alarm.label, "-Name", "launched")
            screen()
            recording = listOf("-Marker", alarm.label, "-Name", "on")
        }
    }

    fun editor(alarm: PhoneAlarm, target: LocalDate, scenario: String) {
        val (x, y) = target(alarm, switch = false)
        recording = listOf("-Marker", alarm.label, "-Name", "editor")
        device.once("input tap $x $y")
        val editor = screen()
        val date = PhoneAlarmPage.dateButton(editor, alarm)
        check(date != null && inFront()) { "The marked editor could not be verified." }
        recording = listOf("-Marker", alarm.label, "-Name", "picker")
        device.once("input tap ${date.centre.first} ${date.centre.second}")
        val next = PhoneAlarmPage.pick(screen(), target)
        check(next != null && inFront()) { "The next month could not be verified." }
        recording = listOf("-Marker", alarm.label, "-Name", "picker-next")
        device.once("input tap ${next.centre.first} ${next.centre.second}")
        val day = PhoneAlarmPage.pick(screen(), target)
        check(day != null && inFront()) { "The requested day could not be verified." }
        recording = listOf("-Marker", alarm.label, "-Name", "picker-chosen")
        device.once("input tap ${day.centre.first} ${day.centre.second}")
        val done = PhoneAlarmPage.confirm(screen(), target)
        check(done != null && inFront()) { "Date selection was not confirmed." }
        if (scenario == "editor") {
            device.once("input keyevent KEYCODE_BACK")
            recording = listOf("-Marker", alarm.label, "-Name", "editor")
            check(PhoneAlarmPage.dateButton(screen(), alarm) != null && inFront())
            device.once("input keyevent KEYCODE_BACK")
        } else {
            device.once("input tap ${done.centre.first} ${done.centre.second}")
            recording = listOf("-Marker", alarm.label, "-Name", "dated-editor")
            val changed = screen()
            check(PhoneAlarmPage.dateButton(changed, alarm) != null && inFront())
            if (scenario == "dated") {
                val save = checkNotNull(PhoneAlarmPage.save(changed, target)) { "The editor does not prove the requested date." }
                check(inFront())
                device.once("input tap ${save.centre.first} ${save.centre.second}")
                recording = listOf("-Marker", alarm.label, "-Name", "dated")
                return
            }
            device.once("input keyevent KEYCODE_BACK")
            recording = listOf("-Marker", alarm.label, "-Name", "discard")
            val dialog = screen()
            if (dialog.nodes.none { it.resourceId == "${ClockApp.SAMSUNG}:id/alarm_list" }) {
                val discard = checkNotNull(
                    dialog.nodes.singleOrNull {
                        it.packageName == ClockApp.SAMSUNG && it.text == "Discard" && it.enabled && it.clickable
                    }?.bounds,
                )
                check(inFront())
                device.once("input tap ${discard.centre.first} ${discard.centre.second}")
            }
        }
        recording = emptyList()
    }

    /**
     * Recovery's way from Samsung Clock's editor, its date picker or its dialog of unsaved changes, which [first] shows, to
     * the list, without saving ([PhoneAlarmPage.exit]): only the editor of an operation of [record] whose recorded state
     * says that its editor may be open is closed, after its label and time are checked (the review of plan 9C's round 5).
     * Any other editor, or one that does not close within [MAX_EXITS] presses, stops the recovery with what to do by hand.
     */
    private fun leaveEditor(first: UiDump, record: PhoneAlarmRecord): UiDump {
        val interrupted = record.operations.filter { it.mayShowEditor }.map { it.alarm }
        var window = first
        var verified = false
        repeat(MAX_EXITS) {
            when (val exit = PhoneAlarmPage.exit(window, interrupted, verified)) {
                null -> return window
                EditorExit.Foreign -> byHand(record.run)
                is EditorExit.Press -> {
                    verified = exit.verified
                    session.console.line("Recovery: closing ${if (exit.verified) "the interrupted test alarm's editor" else "a clock dialog"} without saving.")
                    if (!inFront() || device.once("input tap ${exit.button.centre.first} ${exit.button.centre.second}") == null) incomplete("cancel editor")
                    window = screen()
                }
            }
        }
        if (PhoneAlarmPage.exit(window, interrupted, verified) != null) byHand(record.run)
        return window
    }

    private fun byHand(run: String): Nothing = throw Refusal(
        "Samsung Clock shows an alarm editor, its date picker or its dialog that this recovery may not close, so it must be closed by hand: " +
            "in Samsung Clock press Cancel, then Discard, never Save, until the list of alarms shows; then run clock-alarms recover $run again. " +
            "The recovery record is kept.",
    )

    private fun swipe(box: UiBounds, down: Boolean) {
        val (x, y) = box.centre
        val delta = (box.bottom - box.top) / 4 * if (down) 1 else -1
        if (delta == 0 || !inFront()) incomplete()
        device.once("input swipe $x ${y + delta} $x ${y - delta} 600") ?: incomplete()
    }

    private fun target(alarm: PhoneAlarm, switch: Boolean): Pair<Int, Int> {
        recording = listOf("-Marker", alarm.label, "-Name", if (alarm.on) "on" else "off")
        var tree = screen()
        var page = PhoneAlarmPage.read(tree, now().toLocalDate()) ?: incomplete("selection list")
        for (step in 1..20) {
            if (page.indexOf(alarm) != null || !page.scrollable) break
            swipe(page.bounds, down = true)
            tree = screen()
            val next = PhoneAlarmPage.read(tree, now().toLocalDate()) ?: incomplete("selection list")
            if (next.unchanged(page)) break
            page = next
        }
        val index = page.indexOf(alarm) ?: incomplete("selection identity")
        val target = if (switch) page.switches[index] ?: incomplete("switch") else page.targets[index]
        check(target.left >= page.bounds.left && target.right <= page.bounds.right && target.top >= page.bounds.top && target.bottom <= page.bounds.bottom)
        check(target.left < target.right && target.top < target.bottom)
        if (!switch) check(tree.nodes.any { it.bounds == target && it.longClickable && it.enabled })
        check(inFront())
        return target.centre
    }

    override fun disable(alarm: PhoneAlarm) {
        val (x, y) = target(alarm, switch = true)
        recording = listOf("-Marker", alarm.label, "-Name", "off")
        device.once("input tap $x $y")
    }

    override fun select(alarm: PhoneAlarm) {
        val (x, y) = target(alarm, switch = false)
        expected = alarm
        recording = listOf("-Marker", alarm.label, "-Name", "selected")
        device.once("input swipe $x $y $x $y 800")
    }

    override fun selected(): List<PhoneAlarm>? {
        val card = expected ?: return null
        button = PhoneAlarmPage.deletion(screen(), card, now().toLocalDate())
        return if (button == null) null else listOf(card)
    }

    override fun shown(): List<PhoneAlarm>? = PhoneAlarmPage.read(screen(), now().toLocalDate())?.cards

    override fun delete() {
        val (x, y) = checkNotNull(button).centre
        button = null
        expected = null
        recording = emptyList()
        device.once("input tap $x $y")
        session.console.line("Recovery: checking the removal where the list shows it.")
    }

    // The device's instant in its own zone: the zone that Samsung Clock rings in, read each time, never assumed.
    override fun now(): ZonedDateTime {
        val seconds = device.read("date +%s").singleOrNull()?.trim()?.toLongOrNull() ?: incomplete("clock")
        val zone = runCatching { ZoneId.of(device.read("getprop persist.sys.timezone").joinToString("").trim()) }.getOrNull() ?: incomplete("zone")
        return Instant.ofEpochSecond(seconds).atZone(zone)
    }

    private fun incomplete(step: String = "scroll"): Nothing = throw Refusal("The A71 alarm inventory is incomplete ($step).")

    private companion object {
        // The presses that leave an interrupted editor: the picker's Cancel, the dialog's Cancel, the editor's Cancel and
        // Discard, with room for one more.
        const val MAX_EXITS = 6

        // The swipes of one direction through the list, in a read of it or in a search of one card.
        const val MAX_SCROLLS = 20
    }
}
