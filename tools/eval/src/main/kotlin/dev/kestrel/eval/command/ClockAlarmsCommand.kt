package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.UiBounds
import dev.kestrel.eval.device.UiDump
import dev.kestrel.eval.run.HostScripts
import dev.kestrel.eval.run.ScreenBinding
import dev.kestrel.eval.task.ClockApp
import dev.kestrel.eval.task.PhoneAlarm
import dev.kestrel.eval.task.PhoneAlarmPage
import dev.kestrel.eval.task.PhoneAlarmRun
import dev.kestrel.eval.task.PhoneAlarmStore
import dev.kestrel.eval.task.PhoneAlarmUi
import dev.kestrel.eval.task.PhoneAlarms
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.time.LocalDateTime
import kotlin.time.Duration.Companion.seconds

internal class ClockAlarmsCommand(private val environment: Environment, command: Command.ClockAlarms) {
    private val session = Session(environment, command.device)
    private val device = session.device
    private val action = command.action

    fun execute(): Int = session.guarded {
        if (device.kind != DeviceKind.A71) throw Refusal("Clock inventory requires the A71.")
        if (device.read("dumpsys activity activities").none { Regex("""\bmKeyguardShowing=false\b""").containsMatchIn(it) }) {
            throw Refusal("The A71 is locked or its lock state is unknown.")
        }
        val clock = SamsungPhoneClock(session, environment)
        val before = when (action) {
            AlarmAction.Count -> clock.read()
            is AlarmAction.Recover -> {
                val store = PhoneAlarmStore(environment.root, action.run)
                val record = store.read()
                record.operations.singleOrNull()?.let { clock.recordRecovery(it.alarm) }
                PhoneAlarmRun(store, clock).recover()
                record.inventory
            }
            is AlarmAction.Probe -> {
                val inventory = clock.read()
                val now = clock.now()
                val record = PhoneAlarms.reserve(action.run, inventory, 1, now, listOf(action.time))
                val store = PhoneAlarmStore(environment.root, action.run)
                val run = PhoneAlarmRun(store, clock)
                store.create(record)
                try {
                    val label = record.marker + when (action.label) {
                        "distinct" -> "A"
                        "same" -> ""
                        "long25" -> "12345678901234567"
                        else -> error("Invalid probe label.")
                    }
                    val alarm = PhoneAlarm(action.time, label.take(20), rings = PhoneAlarms.firstRing(action.time, now), on = true)
                    run.create(alarm, action.skipUi, label)
                    run.disable(alarm)
                } finally {
                    run.recover()
                }
                inventory
            }
        }
        val after = clock.read()
        if (hash(before) != hash(after)) throw Refusal("Alarm inventories differ.")
        session.console.line("owner-before=${before.size} hash=${hash(before)} owner-after=${after.size} hash=${hash(after)}")
        0
    }

    private fun hash(cards: List<PhoneAlarm>): String {
        val encoded = cards.map { Json.encodeToString(it) }.sorted().joinToString("\n")
        return MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray()).joinToString("") { "%02x".format(it) }
    }

}

private class SamsungPhoneClock(private val session: Session, private val environment: Environment) : PhoneAlarmUi {
    private val device = session.device
    private val scripts = HostScripts(environment.root, environment.processes)
    private var expected: PhoneAlarm? = null
    private var button: UiBounds? = null
    private var recording = emptyList<String>()

    fun recordRecovery(alarm: PhoneAlarm) {
        recording = listOf("-Marker", alarm.label, "-Name", "on")
    }

    override fun inFront() = device.read("dumpsys window displays").any {
        Regex("""mCurrentFocus=Window\{\S+ \S+ ${Regex.escape(ClockApp.SAMSUNG)}/""").containsMatchIn(it)
    }

    private fun screen(): UiDump {
        val source = listOf("-Serial", device.serial, "-ClockReader", ProcessHandle.current().pid().toString())
        val result = scripts.run("screen.ps1", source + recording, 60.seconds)
        if (result.exitCode != 0) incomplete("screen reader")
        if (!ScreenBinding.bound(session.hooks, environment.clock)) incomplete("accessibility binding")
        return UiDump.parse(result.out)
    }

    override fun read(): List<PhoneAlarm> {
        device.once("am start -W -a android.intent.action.SHOW_ALARMS -p ${ClockApp.SAMSUNG}") ?: incomplete("launch")
        if (!inFront()) incomplete("focus")
        val day = now().toLocalDate()
        fun page(): PhoneAlarmPage {
            var window = screen()
            if (expected == null && recording.isNotEmpty() && PhoneAlarmPage.selecting(window)) {
                if (!inFront() || device.once("input keyevent KEYCODE_BACK") == null) incomplete("exit selection")
                window = screen()
            }
            return PhoneAlarmPage.read(window, day) { incomplete(it) } ?: incomplete("list structure")
        }
        var current = page()
        if (!current.scrollable) return current.cards
        fun scan(down: Boolean, establishTop: Boolean = false): List<PhoneAlarm> {
            val windows = mutableListOf(current)
            repeat(20) {
                val box = current.bounds
                val (x, y) = box.centre
                val delta = (box.bottom - box.top) / 4 * if (down) 1 else -1
                if (delta == 0 || !inFront()) incomplete()
                device.once("input swipe $x ${y + delta} $x ${y - delta} 600") ?: incomplete()
                val next = page()
                if (next.unchanged(current)) {
                    if (establishTop) return emptyList()
                    return PhoneAlarmPage.complete(if (down) windows else windows.reversed()) ?: incomplete()
                }
                windows += next
                current = next
            }
            incomplete()
        }
        scan(false, establishTop = true)
        val cards = scan(true)
        if (scan(false) != cards || day != now().toLocalDate()) incomplete()
        return cards
    }

    override fun create(alarm: PhoneAlarm, skipUi: Boolean, sentLabel: String) {
        check(alarm.days.isEmpty() && inFront())
        recording = listOf("-Marker", alarm.label, "-Name", "on")
        val extra = "android.intent.extra.alarm"
        device.once(
            "am start -W -a android.intent.action.SET_ALARM -p ${ClockApp.SAMSUNG} " +
                "--ei $extra.HOUR ${alarm.time.hour} --ei $extra.MINUTES ${alarm.time.minute} " +
                "--es $extra.MESSAGE $sentLabel --ez $extra.SKIP_UI $skipUi",
        )
    }

    private fun target(alarm: PhoneAlarm, switch: Boolean): Pair<Int, Int> {
        val tree = screen()
        val page = PhoneAlarmPage.read(tree, now().toLocalDate()) ?: incomplete("selection list")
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

    override fun delete() {
        val (x, y) = checkNotNull(button).centre
        button = null
        expected = null
        recording = emptyList()
        device.once("input tap $x $y")
    }

    override fun now(): LocalDateTime {
        val stamp = device.read("date +%Y-%m-%dT%H:%M:%S").singleOrNull() ?: incomplete("clock")
        return runCatching { LocalDateTime.parse(stamp) }.getOrNull() ?: incomplete("clock")
    }

    private fun incomplete(step: String = "scroll"): Nothing = throw Refusal("The A71 alarm inventory is incomplete ($step).")
}
