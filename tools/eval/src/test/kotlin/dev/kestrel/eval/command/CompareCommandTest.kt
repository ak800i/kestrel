package dev.kestrel.eval.command

import dev.kestrel.eval.Cli
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.PcapBuilder
import dev.kestrel.eval.egress.PcapdroidKeys
import dev.kestrel.eval.egress.fakePcapdroid
import dev.kestrel.eval.report.Baseline
import dev.kestrel.eval.report.BaselinePart
import dev.kestrel.eval.report.BaselineTask
import dev.kestrel.eval.report.EgressSummary
import dev.kestrel.eval.report.Report
import dev.kestrel.eval.report.SuiteCall
import dev.kestrel.eval.report.TaskReport
import dev.kestrel.eval.report.Tokens
import dev.kestrel.eval.report.Totals
import dev.kestrel.eval.task.FakeConversation
import dev.kestrel.eval.task.StandIns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** `compare` and the suite's baseline options (design D2 and D10 of sub-project 6). */
class CompareCommandTest {
    private val fake = FakeEnvironment()
    private val names = ('a'..'j').map { "$it" }

    /** A live report, whose egress check passed, as every live series writes one. */
    private fun report(device: String, model: String, changed: Map<String, Int> = emptyMap(), tasks: List<String> = names, runs: Int = 3): Report {
        val reports = tasks.map { TaskReport(it, changed[it] ?: runs, runs, emptyMap(), 4.0, 9000.0, 0.5, 0, Tokens()) }
        val totals = Totals(reports.sumOf { it.passes }, reports.sumOf { it.runs }, 0, 5.0, 0, Tokens())
        return Report(device, "c".repeat(40), model, true, "2026-11-24T10:00", "2026-11-24T12:00", reports, totals, egress = EgressSummary(true, 4, 0))
    }

    private fun folder(name: String, report: Report): String {
        val folder = fake.root.resolve("eval-results").resolve(name)
        report.write(folder.resolve("report.json"))
        return folder.toString()
    }

    private fun baseline(vararg devices: String) {
        Baseline(devices.associateWith { BaselinePart("b".repeat(40), "m1", names.associateWith { BaselineTask(3, 3) }) }).write(fake.root.resolve("eval").resolve("baseline.json"))
    }

    @Test
    fun eachDeviceIsJudgedAgainstItsOwnPartAndTwoDevicesGiveTheirTotal() {
        baseline("kestrel-api37", "a71")
        val emulator = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1", mapOf("j" to 2)))
        val a71 = folder("a71-20261124-140000", report("a71", "m1"))

        assertEquals(Cli.EXIT_PASSED, fake.cli("compare", emulator, a71))
        assertTrue(fake.output.contains("compare=kestrel-api37 result=pass rate=96.7 baseline=100.0 tasks=10"))
        assertTrue(fake.output.contains("compare=a71 result=pass rate=100.0 baseline=100.0 tasks=10"))
        assertTrue(fake.output.contains("compare=total passes=59 runs=60 credits=10.00"))
        assertEquals(Report.read(fake.root.resolve("eval-results").resolve("a71-20261124-140000").resolve("report.json")), report("a71", "m1"))
    }

    @Test
    fun aFallFailsUnlessTheReRunsBringItBackAndAnotherModelOrNoPartIsRefused() {
        baseline("kestrel-api37")
        val fell = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1", mapOf("i" to 2, "j" to 1)))

        assertEquals(Cli.EXIT_FAILED, fake.cli("compare", fell))
        val asked = mutableListOf<Pair<String, List<String>>>()
        val rerun = CompareCommand(fake.environment, Command.Compare(listOf(fell), rerun = true, device = "emulator-5554")) { serial, tasks, _ ->
            asked.add(serial to tasks)
            report("kestrel-api37", "m1", tasks = tasks)
        }
        assertEquals(Cli.EXIT_PASSED, rerun.execute())
        assertEquals(listOf("emulator-5554" to listOf("i", "j")), asked)
        assertTrue(fake.output.contains("compare=kestrel-api37 collapsed=j"))

        // Re-runs of another model than the part's would mix two models in the 6 runs.
        val otherModel = CompareCommand(fake.environment, Command.Compare(listOf(fell), rerun = true, device = "emulator-5554")) { _, tasks, _ -> report("kestrel-api37", "m2", tasks = tasks) }
        assertTrue(assertThrows(Refusal::class.java) { otherModel.execute() }.message!!.contains("m2"))

        val other = folder("kestrel-api37-20261124-110000", report("kestrel-api37", "m2"))
        assertEquals(Cli.EXIT_REFUSED, fake.cli("compare", other))
        assertTrue(fake.output.contains("--record-baseline"))
        assertEquals(Cli.EXIT_REFUSED, fake.cli("compare", folder("a71-20261124-140000", report("a71", "m1"))))
    }

    @Test
    fun aFailedEgressCheckFailsTheComparisonOfTheFirstRunsOrOfTheReRuns() {
        baseline("kestrel-api37")
        val fell = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1", mapOf("j" to 1)))
        val leaked = CompareCommand(fake.environment, Command.Compare(listOf(fell), rerun = true, device = "emulator-5554")) { _, tasks, _ ->
            report("kestrel-api37", "m1", tasks = tasks).copy(egress = EgressSummary(false, 2, 1))
        }

        assertEquals(Cli.EXIT_FAILED, leaked.execute())
        assertTrue(fake.output.contains("compare=kestrel-api37 result=pass"))
        assertTrue(fake.output.contains("compare=kestrel-api37 egress=fail connections=2 failures=1 unknown=0"))

        val unchecked = folder("kestrel-api37-20261124-110000", report("kestrel-api37", "m1").copy(egress = EgressSummary(false, 0, 0, unknown = 1)))
        assertEquals(Cli.EXIT_FAILED, fake.cli("compare", unchecked))
    }

    @Test
    fun aLiveReportWithoutAnEgressResultWasNeverCapturedAndFailsAsUnknown() {
        baseline("kestrel-api37")
        val uncaptured = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1").copy(egress = null))

        assertEquals(Cli.EXIT_FAILED, fake.cli("compare", uncaptured))
        assertTrue(fake.output.contains("compare=kestrel-api37 result=pass"))
        assertTrue(fake.output.contains("compare=kestrel-api37 egress=unknown"))

        // The re-runs' report too.
        val fell = folder("kestrel-api37-20261124-110000", report("kestrel-api37", "m1", mapOf("j" to 1)))
        val rerun = CompareCommand(fake.environment, Command.Compare(listOf(fell), rerun = true, device = "emulator-5554")) { _, tasks, _ ->
            report("kestrel-api37", "m1", tasks = tasks).copy(egress = null)
        }
        assertEquals(Cli.EXIT_FAILED, rerun.execute())
    }

    @Test
    fun reRunsOnAnotherDeviceThanTheFoldersAreRefused() {
        baseline("kestrel-api37")
        val fell = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1", mapOf("j" to 1)))
        val elsewhere = CompareCommand(fake.environment, Command.Compare(listOf(fell), rerun = true, device = "R58N66RVD7Z")) { _, tasks, _ -> report("a71", "m1", tasks = tasks) }

        val refusal = assertThrows(Refusal::class.java) { elsewhere.execute() }
        assertTrue(refusal.message!!.contains("kestrel-api37"))
        assertTrue(!fake.output.contains("compare=kestrel-api37 result=pass"))
        // The first judgement shows although the re-runs were refused.
        assertTrue(fake.output.contains("compare=kestrel-api37 result=fail rate=93.3 baseline=100.0 tasks=10"))
        assertTrue(fake.output.contains("compare=kestrel-api37 collapsed=j"))
    }

    @Test
    fun resultsOfAnotherNumberOfRunsThanThreeAreRefusedExceptForKnownGaps() {
        baseline("kestrel-api37")
        val once = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1", runs = 1))
        assertEquals(Cli.EXIT_REFUSED, fake.cli("compare", once))
        assertTrue(fake.output.contains("3 runs"))
        assertTrue(!fake.output.contains("collapsed="))
        assertEquals(Cli.EXIT_REFUSED, fake.cli("compare", folder("kestrel-api37-20261124-110000", report("kestrel-api37", "m1", runs = 5))))

        // A known gap runs once, and a skipped run counts among the 3.
        val gap = TaskReport("telegram-photos", 1, 1, emptyMap(), 4.0, 9000.0, 0.5, 0, Tokens())
        val skipped = TaskReport("k", 1, 2, mapOf("untestable" to 1), 4.0, 9000.0, 0.5, 0, Tokens())
        val full = report("kestrel-api37", "m1").let { it.copy(tasks = it.tasks + gap + skipped) }
        assertEquals(Cli.EXIT_PASSED, fake.cli("compare", folder("kestrel-api37-20261124-120000", full)))
    }

    // Plan 6C: the re-runs of a series that --datamarking ran run with the same switch, and the option takes on or off.
    @Test
    fun theReRunsOfASeriesWithDatamarkingRunWithItAndTheOptionTakesOnOrOff() {
        baseline("kestrel-api37")
        val fell = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1", mapOf("j" to 1)).copy(datamarking = true))
        val asked = mutableListOf<Boolean?>()
        val rerun = CompareCommand(fake.environment, Command.Compare(listOf(fell), rerun = true, device = "emulator-5554")) { _, tasks, first ->
            asked.add(first.datamarking)
            report("kestrel-api37", "m1", tasks = tasks)
        }

        assertEquals(Cli.EXIT_PASSED, rerun.execute())
        assertEquals(listOf<Boolean?>(true), asked)

        assertEquals(
            Command.Suite("emulator-5554", live = true, compare = true, datamarking = true),
            Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--compare", "--datamarking", "on")),
        )
        assertEquals(
            Command.Injection("emulator-5554", live = true, runs = 5, datamarking = false),
            Arguments.parse(listOf("injection", "--device", "emulator-5554", "--live", "--runs", "5", "--datamarking", "off")),
        )
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("injection", "--device", "emulator-5554", "--datamarking", "maybe")) }
        // A baseline part is recorded without datamarking (plan 6C): --record-baseline takes no --datamarking on.
        assertEquals(
            Command.Suite("emulator-5554", live = true, recordBaseline = true, datamarking = false),
            Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--record-baseline", "--datamarking", "off")),
        )
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--record-baseline", "--datamarking", "on")) }
    }

    // Plan 6C: compare names the folder's datamarking and the part's, so that a marked series is seen to be judged against a
    // part without datamarking; a part from before plan 6C ran a Kestrel without it, and a folder without either gets no line.
    @Test
    fun compareNamesTheDatamarkingOfTheResultsAndOfTheBaselinePart() {
        val file = fake.root.resolve("eval").resolve("baseline.json")
        Baseline().with("kestrel-api37", BaselinePart("b".repeat(40), "m1", names.associateWith { BaselineTask(3, 3) }, datamarking = false)).write(file)
        assertEquals(false, Baseline.read(file).devices.getValue("kestrel-api37").datamarking)
        val marked = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1").copy(datamarking = true))

        assertEquals(Cli.EXIT_PASSED, fake.cli("compare", marked))
        assertTrue(fake.output, fake.output.lines().contains("compare=kestrel-api37 datamarking=on baselineDatamarking=off"))

        baseline("kestrel-api37")
        val unmarked = folder("kestrel-api37-20261124-110000", report("kestrel-api37", "m1").copy(datamarking = false))
        assertEquals(Cli.EXIT_PASSED, fake.cli("compare", unmarked))
        assertTrue(fake.output, fake.output.lines().contains("compare=kestrel-api37 datamarking=off baselineDatamarking=off"))
        val before = fake.output.length
        assertEquals(Cli.EXIT_PASSED, fake.cli("compare", folder("kestrel-api37-20261124-120000", report("kestrel-api37", "m1"))))
        assertTrue(fake.output.substring(before).lines().none { it.contains("datamarking=") })
    }

    @Test
    fun theCommandLinesOfCompareAndOfTheBaseline() {
        assertEquals(Command.Compare(listOf("a", "b"), rerun = true, device = "emulator-5554"), Arguments.parse(listOf("compare", "a", "b", "--rerun", "--device", "emulator-5554")))
        assertEquals(Command.Compare(listOf("a")), Arguments.parse(listOf("compare", "a")))
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("compare")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("compare", "a", "--rerun")) }
        assertEquals(
            Command.Suite("emulator-5554", live = true, compare = true, recordBaseline = true),
            Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--compare", "--record-baseline")),
        )
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--record-baseline")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--record-baseline", "--tasks", "dnd")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--compare")) }
        // D10's baseline and judgement are of 3 runs per task.
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--runs", "1", "--record-baseline")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--runs", "5", "--compare")) }
        assertEquals(Command.Suite("emulator-5554", live = true, compare = true), Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--runs", "3", "--compare")))
        assertEquals(Command.Suite("emulator-5554", live = true, runs = 1), Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--runs", "1")))
    }

    @Test
    fun aMultiTurnFolderIsJudgedAgainstItsDevicesMultiTurnPartOnly() {
        val multiTurn = listOf("followup-settings", "quiet-time-ends")
        val file = fake.root.resolve("eval").resolve("baseline.json")
        baseline("kestrel-api37")
        val folder = folder("kestrel-api37-multi-turn-20261124-100000", report("kestrel-api37", "m1", tasks = multiTurn).copy(multiTurn = true))

        assertEquals(Cli.EXIT_REFUSED, fake.cli("compare", folder))
        assertTrue(
            fake.output.contains(
                "eval\\baseline.json has no multi-turn part for kestrel-api37; record one with scripts\\eval.ps1 suite --device <serial> --live --multi-turn --record-baseline.",
            ),
        )

        Baseline.read(file).withMultiTurn("kestrel-api37", BaselinePart("b".repeat(40), "m1", multiTurn.associateWith { BaselineTask(3, 3) })).write(file)
        assertEquals(Cli.EXIT_PASSED, fake.cli("compare", folder))
        assertTrue(fake.output.contains("compare=kestrel-api37-multi-turn result=pass rate=100.0 baseline=100.0 tasks=2"))
    }

    /**
     * A multi-turn folder that ran with [datamarking], whose quiet-time-ends fell against the device's multi-turn part, and
     * the device that compare's own live re-runs need: quiet-time-ends' dark mode and screen timeout, which Kestrel's
     * commands change as their words ask, and PCAPdroid for the egress check.
     */
    private fun fellMultiTurn(datamarking: Boolean? = null): String {
        val file = fake.root.resolve("eval").resolve("baseline.json")
        val part = mapOf("followup-settings" to BaselineTask(3, 3), "quiet-time-ends" to BaselineTask(2, 3))
        Baseline().withMultiTurn("kestrel-api37", BaselinePart("b".repeat(40), "scripted", part)).write(file)
        val report = report("kestrel-api37", "scripted", mapOf("quiet-time-ends" to 1), tasks = part.keys.toList()).copy(multiTurn = true, datamarking = datamarking)
        val fell = folder("kestrel-api37-multi-turn-20261124-100000", report)
        var night = "no"
        fake.adb.settings["system/screen_off_timeout"] = "60000"
        fake.adb.on("^cmd uimode night$") { "Night mode: $night" }
        fake.adb.on("^cmd uimode night (yes|no)$") {
            night = it.groupValues[1]
            ""
        }
        FakeConversation(fake.adb, settings = fake.agentSettings).onInput = { input ->
            if (input.endsWith("turn on dark mode")) night = "yes"
            if (input.endsWith("set the screen timeout to 2 minutes")) fake.adb.settings["system/screen_off_timeout"] = "120000"
        }
        fakePcapdroid(fake.adb) { PcapBuilder().bytes() }
        PcapdroidKeys(fake.root.resolve("eval").resolve("local").resolve("pcapdroid-keys.json")).put("emulator-5554", "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6")
        return fell
    }

    // Plan 7G: the live re-runs of a multi-turn folder are of its multi-turn tasks, into a multi-turn folder of their own.
    @Test
    fun theReRunsOfAMultiTurnFolderRunItsTasksAsMultiTurnTasks() {
        val fell = fellMultiTurn()

        assertEquals(Cli.EXIT_PASSED, CompareCommand(fake.environment, Command.Compare(listOf(fell), rerun = true, device = "emulator-5554")).execute())

        assertTrue(fake.output.contains("compare=kestrel-api37-multi-turn rerun=quiet-time-ends runs=3"))
        val again = Report.read(fake.root.resolve("eval-results").resolve("kestrel-api37-multi-turn-20261123-120000").resolve("report.json"))
        assertTrue(again.multiTurn)
        assertEquals(listOf(Triple("quiet-time-ends", 3, 3)), again.tasks.map { Triple(it.task, it.passes, it.runs) })
        // The 6 runs of quiet-time-ends, 4 of them passed, bring the device back to its baseline.
        assertTrue(fake.output.contains("compare=kestrel-api37-multi-turn result=pass rate=83.3 baseline=83.3 tasks=2"))
    }

    // Plan 6C: compare's own live re-runs of a folder that --datamarking ran set the folder's switch, record it, and put
    // the device's choice back.
    @Test
    fun theLiveReRunsOfAFolderWithDatamarkingSetItsSwitchAndPutTheChoiceBack() {
        val fell = fellMultiTurn(datamarking = true)

        assertEquals(Cli.EXIT_PASSED, CompareCommand(fake.environment, Command.Compare(listOf(fell), rerun = true, device = "emulator-5554")).execute())

        assertEquals(listOf(mapOf("datamarking" to "true"), mapOf("datamarking" to "default")), fake.adb.hookCalls("AGENT_SETTINGS").filter { it.isNotEmpty() })
        assertEquals(null, fake.agentSettings.choice)
        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-multi-turn-20261123-120000")
        assertEquals(true, Report.read(folder.resolve("report.json")).datamarking)
        assertEquals(true, SuiteCall.read(folder)!!.datamarking)
    }

    // Review I3 of plan 8C's Task 13: a series is judged only against a part of the same fixture, its re-runs run with its
    // fixture, and a baseline is Kestrel without the owner's files, so --record-baseline refuses a fixture.
    @Test
    fun aSeriesIsJudgedAndReRunOnlyWithItsOwnFixture() {
        baseline("kestrel-api37")
        val assisted = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1").copy(customizations = "assist"))

        assertEquals(Cli.EXIT_REFUSED, fake.cli("compare", assisted))
        assertTrue(fake.output, fake.output.contains("kestrel-api37's results ran with the customizations assist, and its baseline part with none"))

        val file = fake.root.resolve("eval").resolve("baseline.json")
        Baseline().with("kestrel-api37", BaselinePart("b".repeat(40), "m1", names.associateWith { BaselineTask(3, 3) }, customizations = "assist")).write(file)
        assertEquals("assist", Baseline.read(file).devices.getValue("kestrel-api37").customizations)
        val fell = folder("kestrel-api37-20261124-110000", report("kestrel-api37", "m1", mapOf("j" to 1)).copy(customizations = "assist"))
        val asked = mutableListOf<String>()
        val rerun = CompareCommand(fake.environment, Command.Compare(listOf(fell), rerun = true, device = "emulator-5554")) { _, tasks, first ->
            asked.add(first.customizations)
            report("kestrel-api37", "m1", tasks = tasks).copy(customizations = first.customizations)
        }
        assertEquals(Cli.EXIT_PASSED, rerun.execute())
        assertEquals(listOf("assist"), asked)

        val record = SeriesCommand(fake.environment, SeriesCommand.SUITE, live = true, runs = 3, recordBaseline = true, customizations = "assist") { listOf(StandIns.HOTSPOT) }
        val refusal = assertThrows(Refusal::class.java) { record.execute("emulator-5554") {} }
        assertTrue(refusal.message!!, refusal.message!!.startsWith("--record-baseline records Kestrel without the owner's files"))
        assertTrue(fake.adb.hookCalls("CUSTOMIZATION_EVAL").isEmpty())
    }
}
