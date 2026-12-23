package dev.kestrel.eval.command

import dev.kestrel.eval.Cli
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.device.Processes
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.ShellResult
import dev.kestrel.eval.run.AccountsChanged
import dev.kestrel.eval.task.ClockApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class OwnerPhoneGuardTest {
    private val fake = FakeEnvironment()
    private val phone = FakeAdb("R58N66RVD7Z", "SM-A715F", "", 33)
    private var accounts = "Account {name=test, type=com.google}"
    private var provider = "standin=off profile=copilot copilot=1 id=fake-id credential=present"
    private var owner = "store=a1 folder=b1 ownerFolder=none memory=c1 settings=d1 usage=e1"
    private val order = mutableListOf<String>()

    init {
        fake.devices[phone.serial] = phone
        phone.on("^dumpsys account$") { accounts }
        phone.hook("PROVIDER_STANDIN") { provider }
        phone.hook("CUSTOMIZATION_EVAL") { order += "read"; owner }
        phone.props["persist.sys.timezone"] = "Europe/Belgrade"
    }

    private val session = Session(fake.environment, phone.serial)

    @Test fun aLockedOwnerPhoneCannotBeginEvaluationPreflight() {
        phone.on("^dumpsys activity activities$") { "mKeyguardShowing=true" }
        val failure = assertThrows(Refusal::class.java) { session.prepare(listOf(dev.kestrel.eval.task.ClockTasks.ALARM), false, emptyList()) }
        assertTrue(failure.message.orEmpty().contains("locked"))
        assertTrue(phone.commands.none { it.startsWith("pm ") || it.startsWith("input ") || it.startsWith("am ") })
    }

    @Test fun aTransientLauncherAfterShowAlarmsWaitsForClockBeforeReading() {
        phone.on("^dumpsys activity activities$") { "mKeyguardShowing=false" }
        phone.on("^am start .*SHOW_ALARMS.*") { "Status: ok" }
        var reads = 0
        phone.on("^dumpsys window displays$") {
            val app = if (reads++ == 0) "android.launcher" else ClockApp.SAMSUNG
            "mCurrentFocus=Window{123 u0 $app/.Main}"
        }
        phone.on("^date \\+%s$") { "1927872000" }
        phone.hook("STATE") { "screen=on" }
        fake.cli("clock-alarms", "count", "--device", phone.serial)
        assertTrue(reads >= 2)
        assertTrue(fake.processes.any { args -> args.any { it.endsWith("screen.ps1") } })
    }

    @Test fun onlyNamedProbeCasesCanEnterTheAlarmHarness() {
        val args = listOf("clock-alarms", "probe", "--run", "unit", "--device", phone.serial, "--label", "same", "--time", "15:00", "--case")
        for (scenario in listOf("same", "distinct", "weekly", "weekly-same", "dated", "discard", "interrupted", "edges")) {
            val parsed = Arguments.parse(args + scenario) as Command.ClockAlarms
            assertEquals(scenario, (parsed.action as AlarmAction.Probe).scenario)
        }
        assertThrows(UsageError::class.java) { Arguments.parse(args + "unknown") }
    }

    @Test fun theEditorProbeRequiresTheGuardedPhoneAndAFreshRecord() {
        phone.on("^dumpsys activity activities$") { "mKeyguardShowing=true" }
        val args = arrayOf("clock-alarms", "probe", "--run", "unit", "--device", phone.serial, "--label", "distinct", "--time", "15:00")
        assertEquals(Cli.EXIT_REFUSED, fake.cli(*args, "--case", "editor"))
        assertTrue(fake.output.contains("locked"))
        assertTrue(phone.commands.none { it.startsWith("input ") || it.startsWith("am ") })
    }

    @Test fun theProbeDisablesItsOwnCardThenVerifiesSelectionAndRemoval() {
        val app = ClockApp.SAMSUNG
        val root = Path.of("").toAbsolutePath().parent.parent
        val run = "unit-${UUID.randomUUID()}"
        val record = root.resolve("eval/local/recovery/$run.json")
        val output = ByteArrayOutputStream()
        var label: String? = null
        var selected = false
        var on = true
        fun node(id: String, extra: String = "", children: String = "") = """<node package="$app" resource-id="$app:id/$id" $extra>$children</node>"""
        fun row(name: String, time: String, top: Int, test: Boolean): String {
            val end = top + 200
            val box = """bounds="[0,$top][1000,$end]" enabled="true" long-clickable="true""""
            val state = when {
                selected && test -> "Selected"
                test && !on -> "Off, Double tap to edit."
                else -> "On, Double tap to edit."
            }
            val item = node(
                "alarm_list_item", """$box content-desc="$time, Today, $name, $state"""",
                node("alarm_item_time", """text="$time"""") + node("alarm_name", """text="$name"""") +
                    if (selected) {
                        node("alarm_list_checkbox", """checkable="true" checked="$test"""")
                    } else {
                        node("alarm_onoff_switch", """checkable="true" checked="${!test || on}" enabled="true" clickable="true" bounds="[800,$top][1000,$end]"""")
                    },
            )
            return node("alarm_list_cardView", children = item)
        }
        val env = Environment(
            root, { phone },
            Processes { command, _ ->
                check(command.any { it.endsWith("screen.ps1") })
                val rows = row("synthetic-private", "12:00", 100, false) + (label?.let { row(it, "15:00", 400, true) } ?: "")
                val controls = if (selected) {
                    node("title", """text="1 selected"""") +
                        node("delete", """text="Delete" enabled="true" clickable="true" bounds="[0,900][1000,1000]"""")
                } else {
                    ""
                }
                ShellResult(0, "<hierarchy>" + node("alarm_list", """bounds="[0,0][1000,800]"""", rows) + controls + "</hierarchy>", "")
            },
            fake.clock, PrintStream(output), {}, { fake.environment.avds },
        )
        phone.hook("STATE") { "screen=on" }
        phone.on("^dumpsys activity activities$") { "mKeyguardShowing=false" }
        phone.on("^am start .*SHOW_ALARMS.*") { "Status: ok" }
        phone.on("^dumpsys window displays$") { "mCurrentFocus=Window{123 u0 $app/.Main}" }
        phone.on("^date \\+%s$") { "1927872000" }
        phone.on("^am start .*SET_ALARM.*MESSAGE (K[0-9a-f]{7}A) .*") {
            check(Files.exists(record))
            label = it.groupValues[1]
            "Status: ok"
        }
        phone.on("^input tap 900 500$") { on = false; "" }
        phone.on("^input swipe 500 500 500 500 800$") { selected = true; "" }
        phone.on("^input tap 500 950$") { check(selected); label = null; selected = false; "" }
        try {
            val result = Cli(env).run(listOf("clock-alarms", "probe", "--device", phone.serial, "--run", run, "--time", "15:00", "--label", "distinct"))
            assertEquals(0, result)
            assertFalse(on)
            assertEquals(null, label)
            assertTrue(Files.notExists(record))
            assertFalse(output.toString().contains("synthetic-private"))
            assertTrue(phone.commands.none { "force-stop" in it || "pm clear" in it })
        } finally {
            Files.deleteIfExists(record)
        }
    }

    @Test fun recoveryOfAMissingRecordDoesNotEvenLaunchClock() {
        phone.on("^dumpsys activity activities$") { "mKeyguardShowing=false" }
        assertEquals(Cli.EXIT_FAILED, fake.cli("clock-alarms", "recover", "--device", phone.serial, "--run", "missing"))
        assertTrue(fake.output.contains("Missing alarm recovery record"))
        assertTrue(phone.commands.none { it.startsWith("am ") || it.startsWith("input ") })
    }

    @Test fun aProbeCannotSupplyAnArbitraryLabelOrRunOnTheEmulator() {
        val fixed = arrayOf("clock-alarms", "probe", "--run", "unit", "--time", "15:00")
        assertEquals(Cli.EXIT_REFUSED, fake.cli(*fixed, "--device", phone.serial, "--label", "other"))
        assertTrue(fake.output.contains("distinct"))
        assertEquals(Cli.EXIT_REFUSED, fake.cli(*fixed, "--device", fake.adb.serial, "--label", "distinct"))
        assertTrue(fake.output.contains("requires the A71"))
        assertTrue((phone.commands + fake.adb.commands).none { it.startsWith("am ") || it.startsWith("input ") })
    }

    @Test fun aLockedPhoneStopsTheInventoryBeforeLaunchingClock() {
        phone.on("^dumpsys activity activities$") { "mKeyguardShowing=true" }
        assertEquals(Cli.EXIT_REFUSED, fake.cli("clock-alarms", "count", "--device", phone.serial))
        assertTrue(fake.output.contains("locked"))
        assertTrue(phone.commands.none { it.startsWith("am ") || it.startsWith("input ") })
    }

    @Test fun anotherForegroundAppStopsBeforeAnyScreenAction() {
        phone.on("^dumpsys activity activities$") { "mKeyguardShowing=false" }
        phone.on("^am start .*SHOW_ALARMS.*") { "Status: ok" }
        phone.on("^dumpsys window displays$") { "mCurrentFocus=Window{123 u0 other.app/.Main}" }
        assertEquals(Cli.EXIT_REFUSED, fake.cli("clock-alarms", "count", "--device", phone.serial))
        assertTrue(fake.output.contains("incomplete"))
        assertTrue(phone.commands.none { it.startsWith("input ") || "force-stop" in it || "pm clear" in it })
    }

    @Test
    fun nonLiveReadsBeforeAndAfterRestoresEvenWithAnAbsentCredential() {
        provider = provider.replace("present", "missing")
        session.guarded {
            order += "body"
            session.restores.push("test", "restore") { order += "restore"; owner = owner.replace("a2", "a1") }
            owner = owner.replace("a1", "a2")
        }
        assertEquals(listOf("read", "body", "restore", "read"), order)
    }

    @Test
    fun aLiveRunWithoutACredentialStopsBeforePreflight() {
        provider = provider.replace("present", "missing")
        assertEquals(Cli.EXIT_REFUSED, fake.cli("run", "--device", phone.serial, "--task", "dark-mode", "--live"))
        assertTrue(fake.output.contains("credential"))
        assertTrue(phone.commands.none { it.startsWith("pm ") || it.startsWith("am ") })
    }

    @Test
    fun anUnreadableOwnerStatePreventsTheBody() {
        for (answer in listOf("ownerFolder=none", "store=a1 folder=b1", "store=a1 folder=b1 ownerFolder=present")) {
            owner = answer
            var ran = false
            assertThrows(Refusal::class.java) { session.guarded { ran = true } }
            assertFalse(ran)
        }
    }

    @Test
    fun aDifferentGoogleAccountCountFails() {
        assertThrows(AccountsChanged::class.java) { session.guarded { accounts += "\n$accounts" } }
    }

    @Test
    fun aLostCredentialFails() {
        assertThrows(AccountsChanged::class.java) { session.guarded { provider = provider.replace("present", "missing") } }
    }

    @Test
    fun aReplacedOrDeletedProfileFailsWithoutPrintingIds() {
        val initial = provider
        for (after in listOf(initial.replace("fake-id", "new-id"), "standin=off profile=none copilot=0 id=none credential=none")) {
            provider = initial
            val error = assertThrows(AccountsChanged::class.java) { session.guarded { provider = after } }
            assertFalse(error.message.orEmpty().contains("fake-id"))
        }
    }

    @Test
    fun aChangedStoreOrFolderFails() {
        val initial = owner
        for (after in listOf(initial.replace("a1", "a2"), initial.replace("b1", "b2"), initial.replace("none", "present"))) {
            owner = initial
            assertThrows(AccountsChanged::class.java) { session.guarded { owner = after } }
        }
    }

    @Test
    fun theOriginalFailureKeepsTheOwnerCheckFailureAsSuppressed() {
        val original = IllegalStateException("body")
        val failure = assertThrows(IllegalStateException::class.java) {
            session.guarded { owner = owner.replace("a1", "a2"); throw original }
        }
        assertSame(original, failure)
        assertTrue(failure.suppressed.single() is AccountsChanged)
    }
}
