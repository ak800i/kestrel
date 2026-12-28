package dev.kestrel.eval.command

import dev.kestrel.eval.Cli
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.PcapBuilder
import dev.kestrel.eval.egress.PcapdroidKeys
import dev.kestrel.eval.egress.fakePcapdroid
import dev.kestrel.eval.report.Baseline
import dev.kestrel.eval.report.BaselinePart
import dev.kestrel.eval.report.BaselineTask
import dev.kestrel.eval.report.CompareRecord
import dev.kestrel.eval.report.EgressSummary
import dev.kestrel.eval.report.KestrelBuild
import dev.kestrel.eval.report.PlannedRuns
import dev.kestrel.eval.report.Report
import dev.kestrel.eval.report.SeriesFiles
import dev.kestrel.eval.report.SuiteCall
import dev.kestrel.eval.report.TaskReport
import dev.kestrel.eval.report.Tokens
import dev.kestrel.eval.report.Totals
import dev.kestrel.eval.run.BudgetReached
import dev.kestrel.eval.run.SeriesNetwork
import dev.kestrel.eval.task.FakeConversation
import dev.kestrel.eval.task.StandIns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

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

    /**
     * A series' results folder as a live series writes it ([SeriesFiles]): its call with the one install of Kestrel, its
     * runs' lines, each task's passes, fails and skipped runs at 0.20 AI Credits each, and [report] as its `report.json`.
     */
    private fun folder(name: String, report: Report): String {
        val folder = fake.root.resolve("eval-results").resolve(name)
        val call = SuiteCall(
            report.device, report.live, 3, report.tasks.map { it.task }, report.commit, BUILD, multiTurn = report.multiTurn, datamarking = report.datamarking,
            datamarkingState = report.datamarking ?: false, customizations = report.customizations, plan = report.tasks.map { PlannedRuns(it.task, 3) },
        )
        call.write(folder)
        val lines = report.tasks.flatMap { task ->
            val results = List(task.passes) { "pass end=FINISHED check=pass" } + List(task.runs - task.passes) { "fail end=FINISHED check=fail" }
            val reasons = List(task.passes) { "ok" } + List(task.runs - task.passes) { "check" } + task.skipped.flatMap { (reason, count) -> List(count) { reason } }
            val all = results + task.skipped.values.flatMap { count -> List(count) { "skipped end=none check=skipped" } }
            listOf("2026-11-24 10:00:00\tsuite\t${task.task} on ${report.device}, ${all.size} runs") + all.mapIndexed { index, result ->
                "2026-11-24 10:00:01\ttask\ttask=${task.task} run=${index + 1} result=$result steps=4 workMs=9000 credits=0.20 model=${report.model} in=0 out=0 " +
                    "cacheRead=0 cacheWrite=0 reason=${reasons[index]}"
            }
        }
        Files.write(folder.resolve("runs.txt"), lines)
        report.write(folder.resolve("report.json"))
        return folder.toString()
    }

    /** The folder of re-runs that [folder] writes, as the re-runs give it to compare. */
    private fun series(name: String, report: Report): SeriesFiles = SeriesFiles.read(Path.of(folder(name, report)))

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
        assertTrue(fake.output.contains("compare=total passes=59 runs=60 credits=12.00"))
        assertEquals(Report.read(fake.root.resolve("eval-results").resolve("a71-20261124-140000").resolve("report.json")), report("a71", "m1"))
    }

    // The baseline is Kestrel's with restricted network access (web research plan, Task 8).
    @Test
    fun aSeriesWithWebAccessIsNotJudgedAgainstTheBaseline() {
        baseline("kestrel-api37")
        val folder = Path.of(folder("kestrel-api37-20261228-100000", report("kestrel-api37", "m1")))
        SuiteCall.read(folder)!!.copy(network = SeriesNetwork.FULL).write(folder)

        assertEquals(Cli.EXIT_REFUSED, fake.cli("compare", folder.toString()))
        assertTrue(fake.output, "compare judges series with restricted network access" in fake.output)
    }

    @Test
    fun aFallFailsUnlessTheReRunsBringItBackAndAnotherModelOrNoPartIsRefused() {
        baseline("kestrel-api37")
        val fell = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1", mapOf("i" to 2, "j" to 1)))

        assertEquals(Cli.EXIT_FAILED, fake.cli("compare", fell))
        val asked = mutableListOf<Pair<String, List<String>>>()
        val rerun = CompareCommand(fake.environment, Command.Compare(listOf(listOf(fell)), rerun = true, device = "emulator-5554")) { serial, tasks, _ ->
            asked.add(serial to tasks)
            series(RERUNS, report("kestrel-api37", "m1", tasks = tasks))
        }
        assertEquals(Cli.EXIT_PASSED, rerun.execute())
        assertEquals(listOf("emulator-5554" to listOf("i", "j")), asked)
        assertTrue(fake.output.contains("compare=kestrel-api37 collapsed=j"))

        // Re-runs of another model than the part's would mix two models in the 6 runs.
        val otherModel = CompareCommand(fake.environment, Command.Compare(listOf(listOf(fell)), rerun = true, device = "emulator-5554")) { _, tasks, _ ->
            series(RERUNS, report("kestrel-api37", "m2", tasks = tasks))
        }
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
        val leaked = CompareCommand(fake.environment, Command.Compare(listOf(listOf(fell)), rerun = true, device = "emulator-5554")) { _, tasks, _ ->
            series(RERUNS, report("kestrel-api37", "m1", tasks = tasks).copy(egress = EgressSummary(false, 2, 1)))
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
        val rerun = CompareCommand(fake.environment, Command.Compare(listOf(listOf(fell)), rerun = true, device = "emulator-5554")) { _, tasks, _ ->
            series(RERUNS, report("kestrel-api37", "m1", tasks = tasks).copy(egress = null))
        }
        assertEquals(Cli.EXIT_FAILED, rerun.execute())
    }

    @Test
    fun reRunsOnAnotherDeviceThanTheFoldersAreRefused() {
        baseline("kestrel-api37")
        val fell = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1", mapOf("j" to 1)))
        val elsewhere = CompareCommand(fake.environment, Command.Compare(listOf(listOf(fell)), rerun = true, device = "R58N66RVD7Z")) { _, tasks, _ ->
            series("a71-20261124-130000", report("a71", "m1", tasks = tasks))
        }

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
        val rerun = CompareCommand(fake.environment, Command.Compare(listOf(listOf(fell)), rerun = true, device = "emulator-5554")) { _, tasks, first ->
            asked.add(first.datamarking)
            series(RERUNS, report("kestrel-api37", "m1", tasks = tasks).copy(datamarking = first.datamarking))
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
        assertEquals(
            Command.Compare(listOf(listOf("a"), listOf("b")), rerun = true, device = "emulator-5554"),
            Arguments.parse(listOf("compare", "a", "b", "--rerun", "--device", "emulator-5554")),
        )
        assertEquals(Command.Compare(listOf(listOf("a"))), Arguments.parse(listOf("compare", "a")))
        // Plan 8I, change 13: a series of several folders is named with +.
        assertEquals(Command.Compare(listOf(listOf("a", "b"), listOf("c"))), Arguments.parse(listOf("compare", "a+b", "c")))
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("compare", "a+")) }
        assertEquals(Command.Savings(listOf("a"), listOf("b", "c")), Arguments.parse(listOf("savings", "a", "b+c")))
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("savings", "a")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("savings", "a", "b", "c")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("compare")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("compare", "a", "--rerun")) }
        assertEquals(
            Command.Suite("emulator-5554", live = true, compare = true, recordBaseline = true),
            Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--compare", "--record-baseline")),
        )
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--record-baseline")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--record-baseline", "--tasks", "dnd")) }
        // Plan 9A, Task 1: with --multi-turn, --tasks records only the named tasks' entries.
        assertEquals(
            Command.Suite("emulator-5554", live = true, tasks = listOf("meetings-alarms"), recordBaseline = true, multiTurn = true),
            Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--multi-turn", "--tasks", "meetings-alarms", "--record-baseline")),
        )
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--multi-turn", "--tasks", "meetings-alarms", "--record-baseline")) }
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

        Baseline.read(file).with("kestrel-api37", BaselinePart("b".repeat(40), "m1", multiTurn.associateWith { BaselineTask(3, 3) }), multiTurn = true).write(file)
        assertEquals(Cli.EXIT_PASSED, fake.cli("compare", folder))
        assertTrue(fake.output.contains("compare=kestrel-api37-multi-turn result=pass rate=100.0 baseline=100.0 tasks=2"))
    }

    // Behaviour 5 of plan 9A, Task 1: a multi-turn task that the device's multi-turn part does not hold is judged by 3 of 3
    // alone, and the others against the part as before; once the part holds its entry, it is judged as the others.
    @Test
    fun aMultiTurnTaskWithoutAnEntryIsJudgedAloneAndWithOneAsTheOthers() {
        val file = fake.root.resolve("eval").resolve("baseline.json")
        val recorded = listOf("followup-settings", "quiet-time-ends")
        Baseline().with("kestrel-api37", BaselinePart("b".repeat(40), "m1", recorded.associateWith { BaselineTask(3, 3) }), multiTurn = true).write(file)
        val tasks = recorded + "meetings-alarms"
        val failing = folder("kestrel-api37-multi-turn-20261124-100000", report("kestrel-api37", "m1", mapOf("meetings-alarms" to 2), tasks = tasks).copy(multiTurn = true))
        val passing = folder("kestrel-api37-multi-turn-20261124-110000", report("kestrel-api37", "m1", tasks = tasks).copy(multiTurn = true))

        var from = fake.output.length
        assertEquals(Cli.EXIT_FAILED, fake.cli("compare", failing))
        assertEquals(
            listOf("compare=kestrel-api37-multi-turn result=pass rate=100.0 baseline=100.0 tasks=2", "compare=kestrel-api37-multi-turn no-baseline=meetings-alarms result=fail"),
            fake.output.substring(from).lines().filter { it.startsWith("compare=") },
        )
        assertEquals(mapOf("meetings-alarms" to false), CompareRecord.read(Path.of(failing))!!.final.noBaseline)
        from = fake.output.length
        assertEquals(Cli.EXIT_PASSED, fake.cli("compare", passing))
        assertTrue(fake.output, fake.output.substring(from).lines().contains("compare=kestrel-api37-multi-turn no-baseline=meetings-alarms result=pass"))

        val entry = BaselinePart("e".repeat(40), "m1", mapOf("meetings-alarms" to BaselineTask(3, 3)), datamarking = false)
        Baseline.read(file).withTasks("kestrel-api37", entry, multiTurn = true).write(file)
        from = fake.output.length
        assertEquals(Cli.EXIT_FAILED, fake.cli("compare", failing))
        assertEquals(
            listOf("compare=kestrel-api37-multi-turn result=fail rate=88.9 baseline=100.0 tasks=3", "compare=kestrel-api37-multi-turn fell=meetings-alarms"),
            fake.output.substring(from).lines().filter { it.startsWith("compare=") },
        )
    }

    // Plan 9A, Task 1: the model is checked per task, against an entry's own model where it has one.
    @Test
    fun theModelIsCheckedPerTaskAgainstAnEntrysOwnModel() {
        val file = fake.root.resolve("eval").resolve("baseline.json")
        val recorded = listOf("followup-settings", "quiet-time-ends")
        Baseline().with("kestrel-api37", BaselinePart("b".repeat(40), "m1", recorded.associateWith { BaselineTask(3, 3) }), multiTurn = true)
            .withTasks("kestrel-api37", BaselinePart("e".repeat(40), "m2", mapOf("meetings-alarms" to BaselineTask(3, 3))), multiTurn = true).write(file)
        val all = folder("kestrel-api37-multi-turn-20261124-100000", report("kestrel-api37", "m1", tasks = recorded + "meetings-alarms").copy(multiTurn = true))
        val old = folder("kestrel-api37-multi-turn-20261124-110000", report("kestrel-api37", "m1", tasks = recorded).copy(multiTurn = true))
        val new = folder("kestrel-api37-multi-turn-20261124-120000", report("kestrel-api37", "m2", tasks = listOf("meetings-alarms")).copy(multiTurn = true))

        assertEquals(Cli.EXIT_REFUSED, fake.cli("compare", all))
        assertTrue(
            fake.output,
            fake.output.contains(
                "kestrel-api37's results used the model m1, and the entry of meetings-alarms in its baseline multi-turn part m2; record a new one with " +
                    "scripts\\eval.ps1 suite --device <serial> --live --multi-turn --tasks meetings-alarms --record-baseline.",
            ),
        )
        assertEquals(Cli.EXIT_PASSED, fake.cli("compare", old))
        assertEquals(Cli.EXIT_PASSED, fake.cli("compare", new))
        assertEquals(Cli.EXIT_REFUSED, fake.cli("compare", folder("kestrel-api37-multi-turn-20261124-130000", report("kestrel-api37", "m2", tasks = recorded).copy(multiTurn = true))))
        assertTrue(fake.output.contains("kestrel-api37's results used the model m2, and its baseline multi-turn part m1;"))
    }

    // Behaviour 6 of plan 9A, Task 1: a live multi-turn series of --tasks with --record-baseline adds or replaces only those
    // tasks' entries in the device's multi-turn part, with the series' commit and model, and leaves the rest as it was.
    @Test
    fun recordBaselineOfMultiTurnTasksReplacesOnlyTheirEntries() {
        fellMultiTurn()
        val file = fake.root.resolve("eval").resolve("baseline.json")
        val suitePart = BaselinePart("a".repeat(40), "m0", mapOf("dark-mode" to BaselineTask(3, 3)))
        Baseline.read(file).with("kestrel-api37", suitePart).write(file)
        val before = Baseline.read(file).multiTurn.getValue("kestrel-api37")

        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--live", "--multi-turn", "--tasks", "quiet-time-ends", "--record-baseline"))

        val after = Baseline.read(file)
        val part = after.multiTurn.getValue("kestrel-api37")
        assertEquals(BaselineTask(3, 3, FakeEnvironment.COMMIT, "scripted"), part.tasks["quiet-time-ends"])
        assertEquals(before.copy(tasks = before.tasks + ("quiet-time-ends" to part.tasks.getValue("quiet-time-ends"))), part)
        assertEquals(mapOf("kestrel-api37" to suitePart), after.devices)
        assertTrue(
            fake.output,
            fake.output.contains("eval\\baseline.json now holds the entries of quiet-time-ends in the multi-turn part of kestrel-api37, commit ${FakeEnvironment.COMMIT}, model scripted."),
        )
    }

    /**
     * A multi-turn folder that ran with [datamarking], whose quiet-time-ends fell against the device's multi-turn part, and
     * the device that compare's own live re-runs need: quiet-time-ends' dark mode and screen timeout, which Kestrel's
     * commands change as their words ask, and PCAPdroid for the egress check.
     */
    private fun fellMultiTurn(datamarking: Boolean? = null): String {
        val file = fake.root.resolve("eval").resolve("baseline.json")
        val part = mapOf("followup-settings" to BaselineTask(3, 3), "quiet-time-ends" to BaselineTask(2, 3))
        Baseline().with("kestrel-api37", BaselinePart("b".repeat(40), "scripted", part), multiTurn = true).write(file)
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

        assertEquals(Cli.EXIT_PASSED, CompareCommand(fake.environment, Command.Compare(listOf(listOf(fell)), rerun = true, device = "emulator-5554")).execute())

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

        assertEquals(Cli.EXIT_PASSED, CompareCommand(fake.environment, Command.Compare(listOf(listOf(fell)), rerun = true, device = "emulator-5554")).execute())

        assertEquals(listOf(mapOf("datamarking" to "true"), mapOf("datamarking" to "default")), fake.adb.hookCalls("AGENT_SETTINGS").filter { it.isNotEmpty() })
        assertEquals(null, fake.agentSettings.choice)
        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-multi-turn-20261123-120000")
        assertEquals(true, Report.read(folder.resolve("report.json")).datamarking)
        assertEquals(true, SuiteCall.read(folder)!!.datamarking)
    }

    /**
     * The hotspot task live on the scripted device: each command turns the hotspot on when [works] says so for the command's
     * number, each run's setup turns it off again, and PCAPdroid captures the series; returns the commands' count.
     */
    private fun hotspot(works: (Int) -> Boolean): () -> Int {
        var on = false
        var commands = 0
        fake.adb.on("^dumpsys tethering$") { if (on) "  wlan1 - TetheredState" else "  wlan1 - AvailableState" }
        fake.adb.on("^cmd wifi stop-softap$") { on = false; "" }
        fake.adb.on("^dumpsys connectivity$") { "  Capabilities: INTERNET&NOT_RESTRICTED&VALIDATED Transports: WIFI" }
        fake.adb.hook("VOICE") {
            commands++
            if (works(commands)) on = true
            "sent"
        }
        fakePcapdroid(fake.adb) { PcapBuilder().bytes() }
        PcapdroidKeys(fake.root.resolve("eval").resolve("local").resolve("pcapdroid-keys.json")).put("emulator-5554", "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6")
        return { commands }
    }

    // Behaviour 2 of plan 8I, Task 5 (change 9): a fixture's series is judged by 22.9.2's rule against its device's none part,
    // which its line says, and its re-runs run with its fixture; re-runs of another fixture are refused.
    @Test
    fun anAssistSeriesIsJudgedAgainstTheDevicesNonePartAndReRunWithItsFixture() {
        baseline("kestrel-api37")
        val fell = folder("kestrel-api37-20261124-110000", report("kestrel-api37", "m1", mapOf("j" to 1)).copy(customizations = "assist"))
        val asked = mutableListOf<String>()
        val rerun = CompareCommand(fake.environment, Command.Compare(listOf(listOf(fell)), rerun = true, device = "emulator-5554")) { _, tasks, first ->
            asked.add(first.customizations)
            series(RERUNS, report("kestrel-api37", "m1", tasks = tasks).copy(customizations = first.customizations))
        }

        assertEquals(Cli.EXIT_PASSED, rerun.execute())

        assertEquals(listOf("assist"), asked)
        assertTrue(fake.output, fake.output.lines().contains("compare=kestrel-api37 fixture=assist against=none"))
        assertTrue(fake.output, fake.output.lines().contains("compare=kestrel-api37 result=pass rate=96.7 baseline=100.0 tasks=10"))
        val otherFixture = CompareCommand(fake.environment, Command.Compare(listOf(listOf(fell)), rerun = true, device = "emulator-5554")) { _, tasks, _ ->
            series(RERUNS, report("kestrel-api37", "m1", tasks = tasks))
        }
        assertTrue(assertThrows(Refusal::class.java) { otherFixture.execute() }.message!!.contains("customizations"))
    }

    // Behaviour 3 of plan 8I, Task 5: without the device's none part, a fixture's series has nothing to be judged against.
    @Test
    fun anAssistSeriesIsRefusedWhenItsDeviceHasNoNonePart() {
        val file = fake.root.resolve("eval").resolve("baseline.json")
        Baseline().with("kestrel-api37", BaselinePart("d".repeat(40), "m1", names.associateWith { BaselineTask(3, 3) }, datamarking = true, customizations = "assist")).write(file)
        val assisted = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1").copy(customizations = "assist"))

        assertEquals(Cli.EXIT_REFUSED, fake.cli("compare", assisted))

        assertTrue(fake.output, fake.output.contains("eval\\baseline.json has no part for kestrel-api37; record one with scripts\\eval.ps1 suite --device <serial> --live --record-baseline."))
        assertTrue(fake.output, fake.output.lines().none { it.startsWith("compare=kestrel-api37 result=") })
    }

    // Behaviour 4 of plan 8I, Task 5: the fixture's own part gives a reference line, which never decides: the exit code
    // follows only the judgement against the none part.
    @Test
    fun theReferenceLineComesFromTheFixturesPartAndOnlyTheNoneJudgementDecides() {
        val file = fake.root.resolve("eval").resolve("baseline.json")
        val twoOfThree = names.associateWith { BaselineTask(2, 3) }
        val all = names.associateWith { BaselineTask(3, 3) }
        // a and b fell to 0 of 3, so the rate is 80.0.
        val assisted = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1", mapOf("a" to 0, "b" to 0)).copy(customizations = "assist"))

        Baseline().with("kestrel-api37", BaselinePart("b".repeat(40), "m1", twoOfThree))
            .with("kestrel-api37", BaselinePart("d".repeat(40), "m1", all, datamarking = true, customizations = "assist")).write(file)
        assertEquals(Cli.EXIT_PASSED, fake.cli("compare", assisted))
        assertTrue(fake.output, fake.output.lines().contains("compare=kestrel-api37 result=pass rate=80.0 baseline=66.7 tasks=10"))
        assertTrue(fake.output, fake.output.lines().contains("compare=kestrel-api37 reference=assist rate=80.0 baseline=100.0"))

        Baseline().with("kestrel-api37", BaselinePart("b".repeat(40), "m1", all))
            .with("kestrel-api37", BaselinePart("d".repeat(40), "m1", twoOfThree, datamarking = true, customizations = "assist")).write(file)
        assertEquals(Cli.EXIT_FAILED, fake.cli("compare", assisted))
        assertTrue(fake.output, fake.output.lines().contains("compare=kestrel-api37 result=fail rate=80.0 baseline=100.0 tasks=10"))
        assertTrue(fake.output, fake.output.lines().contains("compare=kestrel-api37 reference=assist rate=80.0 baseline=66.7"))
    }

    // Behaviour 5 of plan 8I, Task 5 (change 13): compare judges a series of several folders over their merged runs, and
    // writes compare.json into the newest folder, with the merged folders and the re-runs' folder.
    @Test
    fun compareWritesItsJudgementOfTheMergedFoldersIntoTheNewestFolder() {
        baseline("kestrel-api37")
        val first = folder("kestrel-api37-20261124-100000", report("kestrel-api37", "m1", mapOf("j" to 2)))
        // The later folder's j replaces the first folder's j whole, and falls to 1 of 3.
        val later = folder("kestrel-api37-20261124-140000", report("kestrel-api37", "m1", mapOf("j" to 1), tasks = listOf("j")).copy(start = "2026-11-24T14:00"))
        val compare = CompareCommand(fake.environment, Command.Compare(listOf(listOf(first, later)), rerun = true, device = "emulator-5554")) { _, tasks, _ ->
            series(RERUNS, report("kestrel-api37", "m1", tasks = tasks))
        }

        assertEquals(Cli.EXIT_PASSED, compare.execute())

        assertTrue(fake.output, fake.output.lines().contains("compare=kestrel-api37 superseded=kestrel-api37-20261124-100000 by=kestrel-api37-20261124-140000 tasks=j runs=3"))
        assertTrue(fake.output, fake.output.lines().contains("compare=kestrel-api37 rerun=j runs=3"))
        val record = CompareRecord.read(Path.of(later))!!
        assertEquals(listOf("kestrel-api37-20261124-100000", "kestrel-api37-20261124-140000", RERUNS), record.folders)
        assertEquals(RERUNS, record.rerunFolder)
        assertEquals("kestrel-api37" to "none", record.label to record.against)
        assertEquals(listOf(false, true), listOf(record.first.passed, record.final.passed))
        assertEquals(listOf("j"), record.first.fell)
        assertEquals(EgressSummary(true, 12, 0), record.egress)
        assertEquals(null, record.reference)
        assertEquals(null, CompareRecord.read(Path.of(first)))
    }

    // Behaviour 6 of plan 8I, Task 5 (change 10, m5): a fixture's part is recorded only with --compare, after the call's
    // final judgement passed, from the series' first 3 runs per task, with the datamarking that its runs used, Kestrel's own.
    @Test
    fun aFixturesPartIsRecordedOnlyAfterItsJudgementPassedFromItsFirstRuns() {
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--record-baseline", "--customizations", "assist")) }
        assertEquals(
            Command.Suite("emulator-5554", live = true, compare = true, recordBaseline = true, customizations = "assist"),
            Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--compare", "--record-baseline", "--customizations", "assist")),
        )
        // A series that records a fixture's part without --compare, as a resumed one could, is refused before it opens a session.
        val unjudged = SeriesCommand(fake.environment, SeriesCommand.SUITE, live = true, runs = 3, recordBaseline = true, customizations = "assist") { listOf(StandIns.HOTSPOT) }
        assertTrue(assertThrows(Refusal::class.java) { unjudged.execute("emulator-5554") {} }.message!!.contains("--compare"))
        assertTrue(fake.adb.hookCalls("CUSTOMIZATION_EVAL").isEmpty())
        val instructions = Files.createDirectories(fake.root.resolve("eval").resolve("customizations").resolve("assist").resolve("instructions"))
        Files.writeString(instructions.resolve("kestrel-instructions.md"), "Answer briefly.\n")
        val file = fake.root.resolve("eval").resolve("baseline.json")
        val none = BaselinePart("b".repeat(40), "scripted", mapOf("hotspot" to BaselineTask(2, 3)), datamarking = false)
        Baseline().with("kestrel-api37", none).write(file)
        // Kestrel's own datamarking is on, and no --datamarking changes it.
        fake.agentSettings.choice = true
        var works: (Int) -> Boolean = { false }
        val commands = hotspot { works(it) }
        val command = Command.Suite("emulator-5554", live = true, tasks = listOf("hotspot"), compare = true, recordBaseline = true, customizations = "assist")

        // Every run fails, the re-runs too: the judgement fails, and the baseline stays as it was.
        assertEquals(Cli.EXIT_FAILED, Cli(fake.environment).suite(command) {})
        assertEquals(Baseline().with("kestrel-api37", none), Baseline.read(file))

        // The first runs pass 1 of 3 and fall; the re-runs pass 3 of 3, and the 6 runs pass the judgement. The call still ends
        // with 1, as every series with a failed run does.
        val before = commands()
        works = { it - before == 1 || it - before > 3 }
        assertEquals(Cli.EXIT_FAILED, Cli(fake.environment).suite(command) {})
        assertTrue(fake.output, fake.output.lines().contains("compare=kestrel-api37 result=pass rate=66.7 baseline=66.7 tasks=1"))

        val baseline = Baseline.read(file)
        assertEquals(none, baseline.part("kestrel-api37", multiTurn = false, fixture = "none"))
        val part = baseline.part("kestrel-api37", multiTurn = false, fixture = "assist")!!
        assertEquals(mapOf("hotspot" to BaselineTask(1, 3)), part.tasks)
        assertEquals(listOf<Any?>(FakeEnvironment.COMMIT, "scripted", true, "assist"), listOf(part.commit, part.model, part.datamarking, part.customizations))
        assertTrue(fake.adb.hookCalls("AGENT_SETTINGS").none { it.containsKey("datamarking") })
    }

    /** An `assist` series that records its part, with its none part, its folder and the count of its commands. */
    private class StoppedSeries(val file: Path, val none: BaselinePart, val folder: Path, val resumed: Command.Suite, val commands: () -> Int)

    /** Which of the hotspot's commands turn it on, in [stoppedSeries]. */
    private var turnsOn: (Int) -> Boolean = { it == 1 }

    /**
     * An `assist` series under datamarking on, Kestrel's own choice, that records its part: its 3 runs pass 1 of 3 and fall
     * against the none part's 2 of 3, and compare's first re-run spends the rest of its budget of 2 credits (exit 7). The
     * resume that [StoppedSeries.resumed] names has no runs left and a new budget.
     */
    private fun stoppedSeries(): StoppedSeries {
        val instructions = Files.createDirectories(fake.root.resolve("eval").resolve("customizations").resolve("assist").resolve("instructions"))
        Files.writeString(instructions.resolve("kestrel-instructions.md"), "Answer briefly.\n")
        val file = fake.root.resolve("eval").resolve("baseline.json")
        val none = BaselinePart("b".repeat(40), "scripted", mapOf("hotspot" to BaselineTask(2, 3)), datamarking = false)
        Baseline().with("kestrel-api37", none).write(file)
        fake.agentSettings.choice = true
        val commands = hotspot { turnsOn(it) }
        fake.end = fake.end.replace("credits=0.00", "credits=0.60")
        val first = Command.Suite("emulator-5554", live = true, tasks = listOf("hotspot"), compare = true, recordBaseline = true, customizations = "assist", creditBudget = 2.0)

        assertThrows(BudgetReached::class.java) { Cli(fake.environment).suite(first) {} }

        assertEquals(4, commands())
        assertEquals(Baseline().with("kestrel-api37", none), Baseline.read(file))
        val results = fake.root.resolve("eval-results")
        val folder = results.resolve(Files.list(results).use { folders -> folders.map { it.fileName.toString() }.sorted().toList() }.first())
        assertEquals(true, SuiteCall.read(folder)!!.datamarkingState)
        val resumed = Command.Suite(
            "emulator-5554", live = true, tasks = listOf("hotspot"), compare = true, recordBaseline = true, resume = folder.toString(), creditBudget = 5.0,
        )
        return StoppedSeries(file, none, folder, resumed, commands)
    }

    // Review I1 of plan 8I's Task 5: a fixture's part records the datamarking state that the series' folder holds, so a resume
    // whose runs all ended, after compare's re-runs spent the budget, still records it once its judgement passes; a folder
    // that holds no state is refused before compare's re-runs spend any credit.
    @Test
    fun aResumeWithNoRunsLeftRecordsTheFixturesPartWithTheStateThatItsFolderHolds() {
        val stopped = stoppedSeries()
        val call = SuiteCall.read(stopped.folder)!!

        // A folder whose runs' state is not known cannot give the part, and compare spends nothing on it.
        call.copy(datamarkingState = null).write(stopped.folder)
        assertTrue(assertThrows(Refusal::class.java) { Cli(fake.environment).suite(stopped.resumed) {} }.message!!.contains("datamarking state"))
        assertEquals(4, stopped.commands())

        // The resume runs none of the series' runs; compare's 3 re-runs pass, and the part records the folder's state.
        call.write(stopped.folder)
        turnsOn = { it > 4 }
        assertEquals(Cli.EXIT_FAILED, Cli(fake.environment).suite(stopped.resumed) {})
        assertEquals(7, stopped.commands())
        val part = Baseline.read(stopped.file).part("kestrel-api37", multiTurn = false, fixture = "assist")!!
        assertEquals(mapOf("hotspot" to BaselineTask(1, 3)), part.tasks)
        assertEquals(true, part.datamarking)
    }

    // Recheck I2 of plan 8I's Task 5: compare's re-runs join the series' rates only under the series' datamarking state: after
    // the choice changed, its own live re-runs are refused before any run starts, and so are re-runs of another state that
    // its caller gives it; the baseline stays as it was.
    @Test
    fun reRunsUnderAnotherDatamarkingStateThanTheSeriesAreRefusedBeforeAnyRun() {
        val stopped = stoppedSeries()
        turnsOn = { true }
        fake.agentSettings.choice = false

        val refusal = assertThrows(Refusal::class.java) { Cli(fake.environment).suite(stopped.resumed) {} }

        assertTrue(refusal.message!!, refusal.message!!.contains("runs ran with datamarking on, and Kestrel's rounds now run with it off"))
        assertEquals(4, stopped.commands())
        assertEquals(Baseline().with("kestrel-api37", stopped.none), Baseline.read(stopped.file))
        val given = CompareCommand(fake.environment, Command.Compare(listOf(listOf(stopped.folder.toString())), rerun = true, device = "emulator-5554")) { _, tasks, _ ->
            series(RERUNS, report("kestrel-api37", "scripted", tasks = tasks).copy(customizations = "assist"))
        }
        assertTrue(assertThrows(Refusal::class.java) { given.execute() }.message!!.contains("re-runs ran with datamarking off, and its series with on"))
        assertEquals(Baseline().with("kestrel-api37", stopped.none), Baseline.read(stopped.file))
    }

    // Recheck m5 of plan 8I's Task 5: compare --rerun on a series whose folder names no datamarking state is refused before
    // its re-runs spend any credit, because their rates could join the series' under no known state.
    @Test
    fun compareRerunOnASeriesWithNoDatamarkingStateIsRefusedBeforeAnyRerun() {
        val stopped = stoppedSeries()
        SuiteCall.read(stopped.folder)!!.copy(datamarkingState = null).write(stopped.folder)
        turnsOn = { true }
        val compare = CompareCommand(fake.environment, Command.Compare(listOf(listOf(stopped.folder.toString())), rerun = true, device = "emulator-5554"))

        val refusal = assertThrows(Refusal::class.java) { compare.execute() }

        assertTrue(refusal.message!!, refusal.message!!.contains("names no datamarking state that its re-runs could share"))
        assertEquals(4, stopped.commands())
    }

    // Behaviour 13 of plan 8I, Task 5 (m1): suite --compare's live re-runs spend the same credit budget as the series, so they
    // stop with exit code 7 once the series' credits and theirs reach it.
    @Test
    fun theReRunsOfSuiteCompareSpendTheSeriesCreditBudgetAndStopWithExitCode7() {
        val file = fake.root.resolve("eval").resolve("baseline.json")
        Baseline().with("kestrel-api37", BaselinePart("b".repeat(40), "scripted", mapOf("hotspot" to BaselineTask(3, 3)))).write(file)
        val commands = hotspot { it == 1 }
        fake.end = fake.end.replace("credits=0.00", "credits=0.60")

        assertEquals(Cli.EXIT_BUDGET, fake.cli("suite", "--device", "emulator-5554", "--live", "--compare", "--tasks", "hotspot", "--credit-budget", "2"))

        assertTrue(fake.output, fake.output.lines().contains("compare=kestrel-api37 rerun=hotspot runs=3"))
        assertTrue(fake.output, fake.output.contains("STOPPED: credit budget 2.00 reached (2.40 spent)"))
        assertEquals(4, commands())
        val lines = fake.output.lines().filter { it.startsWith("task=") }
        assertEquals(listOf("ok", "check", "check", "check", "stopped", "stopped"), lines.map { it.substringAfter("reason=") })
        assertTrue(Files.list(fake.root.resolve("eval-results")).use { folders -> folders.noneMatch { Files.exists(it.resolve(CompareRecord.FILE)) } })
    }

    private companion object {
        val BUILD = KestrelBuild(versionCode = 121, versionName = "1.2.1", lastUpdateTime = "2026-11-24 09:18:59", commit = "c".repeat(40), dirty = false)

        /** The folder of the re-runs that the tests' own re-runs write. */
        const val RERUNS = "kestrel-api37-20261124-130000"
    }
}
