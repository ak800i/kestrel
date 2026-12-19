package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.UiDump
import dev.kestrel.eval.run.HostScripts
import dev.kestrel.eval.run.ScreenBinding
import dev.kestrel.eval.task.ClockApp
import dev.kestrel.eval.task.PhoneAlarm
import dev.kestrel.eval.task.PhoneAlarmPage
import dev.kestrel.eval.task.PhoneAlarms
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.time.LocalDateTime
import kotlin.time.Duration.Companion.seconds

internal class ClockAlarmsCommand(private val environment: Environment, command: Command.ClockAlarms) {
    private val session = Session(environment, command.device)
    private val device = session.device
    private val scripts = HostScripts(environment.root, environment.processes)

    fun execute(): Int = session.guarded {
        if (device.kind != DeviceKind.A71) throw Refusal("Clock inventory requires the A71.")
        if (device.read("dumpsys activity activities").none { Regex("""\bmKeyguardShowing=false\b""").containsMatchIn(it) }) {
            throw Refusal("The A71 is locked or its lock state is unknown.")
        }
        val before = inventory()
        val after = inventory()
        if (hash(before) != hash(after)) throw Refusal("Alarm inventories differ.")
        session.console.line("owner-before=${before.size} hash=${hash(before)} owner-after=${after.size} hash=${hash(after)}")
        0
    }

    private fun hash(cards: List<PhoneAlarm>): String {
        val encoded = cards.map { Json.encodeToString(it) }.sorted().joinToString("\n")
        return MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun inFront() = device.read("dumpsys window displays").any {
        Regex("""mCurrentFocus=Window\{\S+ \S+ ${Regex.escape(ClockApp.SAMSUNG)}/""").containsMatchIn(it)
    }

    private fun inventory(): List<PhoneAlarm> {
        device.once("am start -W -a android.intent.action.SHOW_ALARMS -p ${ClockApp.SAMSUNG}") ?: incomplete("launch")
        if (!inFront()) incomplete("focus")
        val day = now().toLocalDate()
        fun page(): PhoneAlarmPage {
            val result = scripts.run("screen.ps1", listOf("-Serial", device.serial, "-ClockReader", ProcessHandle.current().pid().toString()), 60.seconds)
            if (result.exitCode != 0) incomplete("screen reader")
            if (!ScreenBinding.bound(session.hooks, environment.clock)) incomplete("accessibility binding")
            return PhoneAlarmPage.read(UiDump.parse(result.out), day) { incomplete(it) } ?: incomplete("list structure")
        }
        var current = page()
        if (!current.scrollable) return current.cards
        fun scan(down: Boolean): List<PhoneAlarm> {
            val windows = mutableListOf(current.cards)
            repeat(20) {
                val box = current.bounds
                val (x, y) = box.centre
                val delta = (box.bottom - box.top) / 4 * if (down) 1 else -1
                if (delta == 0 || !inFront()) incomplete()
                device.once("input swipe $x ${y + delta} $x ${y - delta} 600") ?: incomplete()
                val next = page()
                if (next.cards == current.cards && next.targets == current.targets) {
                    return PhoneAlarms.join(if (down) windows else windows.reversed()) ?: incomplete()
                }
                if (next.cards != current.cards) windows += next.cards
                current = next
            }
            incomplete()
        }
        scan(false)
        val cards = scan(true)
        if (scan(false) != cards || day != now().toLocalDate()) incomplete()
        return cards
    }

    private fun now(): LocalDateTime {
        val stamp = device.read("date +%Y-%m-%dT%H:%M:%S").singleOrNull() ?: incomplete("clock")
        return runCatching { LocalDateTime.parse(stamp) }.getOrNull() ?: incomplete("clock")
    }

    private fun incomplete(step: String = "scroll"): Nothing = throw Refusal("The A71 alarm inventory is incomplete ($step).")
}
