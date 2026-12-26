package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Processes
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.ShellResult
import dev.kestrel.eval.device.UiDump
import dev.kestrel.eval.task.AlarmState
import dev.kestrel.eval.task.BELGRADE
import dev.kestrel.eval.task.FakeRun
import dev.kestrel.eval.task.PhoneAlarm
import dev.kestrel.eval.task.PhoneAlarmRecord
import dev.kestrel.eval.task.PhoneOperation
import dev.kestrel.eval.task.SamsungListXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalTime

/**
 * Samsung Clock's screens as the A71's recovery reads them: an editor that an interrupted move left open is closed
 * without saving only when it is the editor of the operation that the record names as interrupted (the review of round 5).
 */
class SamsungPhoneClockTest {
    private val fixture = FakeRun(DeviceKind.A71)
    private val checkout = Path.of("").toAbsolutePath().parent.parent
    private val screens = ArrayDeque<String>()
    private val environment = Environment(
        checkout,
        { fixture.adb },
        Processes { command, _ ->
            check(command.any { it.endsWith("screen.ps1") }) { "Unexpected process" }
            ShellResult(0, if (screens.size > 1) screens.removeFirst() else screens.first(), "")
        },
        fixture.clock,
        System.out,
        {},
    )
    private val clock = ClockAlarmsCommand(environment, Command.ClockAlarms(fixture.adb.serial, AlarmAction.Recover(RUN))).clock
    private val today = LocalDate.of(2031, 2, 3)

    // The scrubbed recordings' editor shows the marker K5b5dc7b at 08:00; a node without its package is a scrubbed one.
    private val marker = "K5b5dc7b"
    private fun recorded(name: String) = SamsungListXml.fixture(name).replace(Regex("""<node resource-id="[^"]*" />"""), "")
    private val picker = recorded("picker")
    private val editor = recorded("editor")
    private val discard = recorded("discard")
    private val list = SamsungListXml.screen("Tomorrow", marker, "08:00")

    init {
        fixture.adb.props["persist.sys.timezone"] = BELGRADE.id
        fixture.adb.on("^date \\+%s$") { "${today.atTime(9, 0).atZone(BELGRADE).toEpochSecond()}" }
        fixture.adb.on("^dumpsys window displays$") { "  mCurrentFocus=Window{1f2e u0 ${SamsungListXml.APP}/${SamsungListXml.APP}.ClockPackage}" }
        fixture.adb.hook("STATE") { "screen=on" }
    }

    private fun alarm(hour: Int) = PhoneAlarm(LocalTime.of(hour, 0), marker, rings = today, on = true)

    // meetings-alarms' two grants, both moved to tomorrow, of which only the one at [moving] reached Kestrel's MOVING.
    private fun record(moving: Int) = PhoneAlarmRecord(
        RUN, emptyList(), marker, listOf(LocalTime.of(8, 0), LocalTime.of(9, 0)),
        listOf(8, 9).map { hour ->
            PhoneOperation(alarm(hour), AlarmState.CREATING, alarm(hour).copy(rings = today.plusDays(1)), modelState = "moving".takeIf { hour == moving }, grant = "g$hour")
        },
        started = null,
    )

    private fun taps() = fixture.adb.commands.filter { it.startsWith("input tap ") }

    private fun tap(xml: String, button: (dev.kestrel.eval.device.UiNode) -> Boolean): String {
        val (x, y) = UiDump.parse(xml).nodes.single(button).bounds!!.centre
        return "input tap $x $y"
    }

    @Test
    fun theEditorOfTheMovingGrantIsDiscardedBesideAnUnusedOneAndTheListIsRead() {
        screens += listOf(picker, editor, discard, list)
        clock.recordRecovery(record(moving = 8))

        val cards = clock.read()

        assertEquals(1, cards.size)
        assertEquals(
            listOf(
                tap(picker) { it.resourceId == "android:id/button2" && it.text == "Cancel" },
                tap(editor) { it.resourceId == "${SamsungListXml.APP}:id/menu_cancel" },
                tap(discard) { it.resourceId == "android:id/button2" && it.text == "Discard" },
            ),
            taps(),
        )
    }

    @Test
    fun anEditorOfAnotherAlarmThanTheInterruptedOneIsLeftAndTheRecoverySaysWhatToDoByHand() {
        screens += listOf(editor, list)
        clock.recordRecovery(record(moving = 9))

        val refusal = assertThrows(Refusal::class.java) { clock.read() }

        assertTrue(refusal.message, refusal.message!!.contains("by hand"))
        assertTrue(refusal.message, refusal.message!!.contains("clock-alarms recover $RUN"))
        assertEquals(emptyList<String>(), taps())
    }

    // Release 1.2.3: a set alarm is confirmed in the window of the list that shows it, which the clock finds by scrolling
    // from where the list stands, without a read of the whole list.
    @Test
    fun aSetAlarmIsFoundInTheWindowThatShowsItAndNowhereElse() {
        fun scrolling(xml: String) = xml.replace(Regex("""(id/alarm_list" [^>]*)scrollable="false""""), "$1scrollable=\"true\"")
        val first = scrolling(SamsungListXml.screen("Tomorrow", marker, "08:00"))
        val second = scrolling(SamsungListXml.screen("Tomorrow", marker, "09:00"))
        val set = checkNotNull(dev.kestrel.eval.task.PhoneAlarmPage.read(UiDump.parse(second), today)).cards.single()
        screens += listOf(first, second)

        assertEquals(listOf(set), clock.find(set))
        assertEquals(1, fixture.adb.commands.count { it.startsWith("input swipe ") })

        screens.clear()
        screens += first
        assertEquals(null, clock.find(set))
    }

    private companion object {
        const val RUN = "unit-editor"
    }
}
