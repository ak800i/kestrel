package dev.kestrel.eval.command

import dev.kestrel.eval.Cli
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.PcapBuilder
import dev.kestrel.eval.egress.PcapdroidKeys
import dev.kestrel.eval.egress.fakePcapdroid
import dev.kestrel.eval.report.Baseline
import dev.kestrel.eval.report.BaselinePart
import dev.kestrel.eval.report.BaselineTask
import dev.kestrel.eval.report.EgressSummary
import dev.kestrel.eval.report.KestrelBuild
import dev.kestrel.eval.report.PlannedRuns
import dev.kestrel.eval.report.Report
import dev.kestrel.eval.report.SuiteCall
import dev.kestrel.eval.run.SeriesNetwork
import dev.kestrel.eval.task.Catalogue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** `suite --resume <results folder>`: an interrupted suite goes on in its own folder. */
class ResumeTest {
    private val fake = FakeEnvironment()
    private val commit = FakeEnvironment.COMMIT
    private val pair = listOf("stand-in-hotspot", "stand-in-firefox")
    private val build = KestrelBuild(versionCode = 100, versionName = "1.0.0", lastUpdateTime = "2026-11-24 09:18:59", commit = commit, dirty = false)

    private fun planOf(tasks: List<String>, runs: Int) = tasks.map { PlannedRuns(it, runs) }

    private fun runLines(): List<String> = fake.output.lines().filter { it.startsWith("task=") }

    private fun line(task: String, run: Int, model: String = "scripted", reason: String = "ok") =
        "2026-11-24 10:00:01\ttask\ttask=$task run=$run result=pass end=FINISHED check=pass steps=3 workMs=9000 credits=0.00 model=$model in=0 out=0 cacheRead=0 cacheWrite=0 reason=$reason"

    private fun folder(name: String, call: SuiteCall?, vararg lines: String): Path {
        val folder = fake.root.resolve("eval-results").resolve(name)
        Files.createDirectories(folder)
        call?.write(folder)
        Files.write(folder.resolve("runs.txt"), lines.toList())
        return folder
    }

    /** An emulator suite of [pair] with 2 runs each, whose stand-in-hotspot ended and stand-in-firefox never began. */
    private fun halfDone(callCommit: String = commit, model: String = "scripted"): Path = folder(
        "kestrel-api37-20261124-100000", SuiteCall("kestrel-api37", live = false, runs = 2, tasks = pair, plan = planOf(pair, 2), commit = callCommit),
        "2026-11-24 10:00:00\tsuite\tstand-in-hotspot on kestrel-api37, 2 runs", line("stand-in-hotspot", 1, model), line("stand-in-hotspot", 2, model),
    )

    // Recheck M of plan 8I's Task 2: the warning of a known gap's cap comes from the plan that the series runs, its folder's on
    // --resume: a folder without the known gap gets none, whatever the device's whole suite holds, and one whose runs left
    // hold it gets it once.
    // Plan 9A: a resumed series names its folder's tasks, so what it needs of an AVD comes from them (Session.needs): a
    // multi-turn series of meetings-alarms without a model goes on on the clean AVD that began it, and one that also holds a
    // task that needs the owner's data goes on there too, with that task's runs skipped with their reason (the controller's
    // decision 2 for Task 11).
    @Test
    fun aResumedSeriesNeedsWhatItsFoldersTasksNeed() {
        fake.useCleanAvd()
        val refused = "Refusing emulator-5554 (kestrel-api37b): this command needs the owner's AVD kestrel-api37"
        val owners = Catalogue.multiTurn(DeviceKind.EMULATOR, live = false).first { it.name != "meetings-alarms" }.name
        fun stopped(name: String, tasks: List<String>) = folder(
            name, SuiteCall("kestrel-api37b", live = false, runs = 2, tasks = tasks, plan = planOf(tasks, 2), commit = commit, multiTurn = true),
            "2026-11-24 10:00:00\tsuite\tmeetings-alarms on kestrel-api37b, 2 runs", line("meetings-alarms", 1),
        )

        fake.cli("suite", "--device", "emulator-5554", "--multi-turn", "--resume", stopped("kestrel-api37b-multi-turn-20261124-100000", listOf("meetings-alarms")).toString())
        assertTrue(fake.output, !fake.output.contains(refused))
        assertEquals(fake.output, listOf("task=meetings-alarms run=2"), runLines().map { it.substringBefore(" result=") })

        val mixed = stopped("kestrel-api37b-multi-turn-20261124-110000", listOf("meetings-alarms", owners))
        fake.cli("suite", "--device", "emulator-5554", "--multi-turn", "--resume", mixed.toString())
        assertTrue(fake.output, !fake.output.contains(refused))
        assertEquals(
            fake.output,
            listOf("task=meetings-alarms run=2", "task=$owners run=1 result=skipped", "task=$owners run=2 result=skipped"),
            runLines().drop(1).map { if (it.startsWith("task=meetings-alarms")) it.substringBefore(" result=") else it.substringBefore(" end=") },
        )
        assertTrue(fake.output, fake.output.contains("Task $owners, run 1: not testable on kestrel-api37b: it needs the owner's data"))
    }

    @Test
    fun aResumeWarnsOfTheKnownGapsOfItsFoldersPlanOnly() {
        val warning = "WARNING: Task stand-in-messenger-photos is a known gap of v1, for v1.1: it runs once."
        assertTrue(Catalogue.suite(DeviceKind.EMULATOR, live = false).any { it.name == "stand-in-messenger-photos" })

        fake.cli("suite", "--device", "emulator-5554", "--resume", halfDone().toString())
        assertEquals(fake.output, 0, fake.output.lines().count { it == warning })

        val photos = listOf("stand-in-messenger-photos")
        val gap = folder(
            "kestrel-api37-20261124-110000",
            SuiteCall("kestrel-api37", live = false, runs = 2, tasks = photos, plan = listOf(PlannedRuns(photos.single(), 1)), commit = commit),
        )
        fake.cli("suite", "--device", "emulator-5554", "--resume", gap.toString())
        assertEquals(fake.output, 1, fake.output.lines().count { it == warning })
    }

    @Test
    fun aSuiteThatStoppedGoesOnInItsFolderWithOnlyTheRunsThatHadNoLine() {
        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--runs", "2", "--tasks", pair.joinToString(",")))
        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-20261123-120000")
        assertEquals(SuiteCall("kestrel-api37", live = false, runs = 2, tasks = pair, plan = planOf(pair, 2), commit = commit, kestrel = build, datamarkingState = false), SuiteCall.read(folder))
        // As after Ctrl+C in run 2 of the first task: that run's line says stopped, and the second task never began.
        val runs = Files.readAllLines(folder.resolve("runs.txt"))
        val stopped = runs[2].replace(Regex("result=pass .*"), "result=fail end=none check=skipped steps=0 workMs=0 credits=0.00 model=none in=0 out=0 cacheRead=0 cacheWrite=0 reason=stopped")
        Files.write(folder.resolve("runs.txt"), listOf(runs[0], runs[1], stopped))
        Files.delete(folder.resolve("report.json"))
        val before = runLines().size

        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--resume", folder.toString()))

        assertEquals(listOf("task=stand-in-hotspot run=2", "task=stand-in-firefox run=1", "task=stand-in-firefox run=2"), runLines().drop(before).map { it.substringBefore(" result") })
        val after = Files.readAllLines(folder.resolve("runs.txt")).map { it.split('\t').drop(1).joinToString("\t").substringBefore(" result") }
        assertEquals(
            listOf(
                "suite\tstand-in-hotspot on kestrel-api37, 2 runs", "task\ttask=stand-in-hotspot run=1", "task\ttask=stand-in-hotspot run=2",
                "suite\tstand-in-firefox on kestrel-api37, 2 runs", "task\ttask=stand-in-firefox run=1", "task\ttask=stand-in-firefox run=2",
            ),
            after,
        )
        val report = Report.read(folder.resolve("report.json"))
        assertEquals(pair, report.tasks.map { it.task })
        assertEquals(listOf(2, 2), report.tasks.map { it.passes })
        assertEquals(commit, report.commit)
        assertTrue(Files.list(folder).use { files -> files.anyMatch { it.fileName.toString().startsWith("runs-before-resume-") } })
        // details.txt keeps exactly one detail line for each run line of runs.txt, in the same order.
        val details = Files.readAllLines(folder.resolve("details.txt")).map { it.substringAfter("\tdetail\tdetail ").substringBefore(" asked=") }
        assertEquals(after.filter { it.startsWith("task\t") }.map { it.removePrefix("task\t") }, details)
        assertTrue(Files.list(folder).use { files -> files.anyMatch { it.fileName.toString().startsWith("details-before-resume-") } })

        // A folder whose tasks all ended runs nothing more.
        val ended = runLines().size
        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--resume", folder.toString()))
        assertEquals(ended, runLines().size)
    }

    // Recheck m4 of plan 8I's Task 5: a resumed folder whose kept runs name no datamarking state cannot give a fixture's part,
    // so a call that records one is refused before it runs the runs left, and the folder stays as it was.
    @Test
    fun aResumeThatRecordsAFixturesPartIsRefusedWhenItsKeptRunsNameNoState() {
        val folder = folder(
            "kestrel-api37-20261124-100000",
            SuiteCall("kestrel-api37", live = true, runs = 3, tasks = listOf("hotspot"), plan = planOf(listOf("hotspot"), 3), commit = commit, kestrel = build, customizations = "assist"),
            "2026-11-24 10:00:00\tsuite\thotspot on kestrel-api37, 3 runs", line("hotspot", 1, "m1"),
        )
        val resumed = Command.Suite("emulator-5554", live = true, tasks = listOf("hotspot"), compare = true, recordBaseline = true, resume = folder.toString())

        val refusal = assertThrows(Refusal::class.java) { Cli(fake.environment).suite(resumed) {} }

        assertTrue(refusal.message!!, refusal.message!!.contains("kept runs name no datamarking state"))
        assertTrue(fake.adb.hookCalls("VOICE").isEmpty())
        assertEquals(2, Files.readAllLines(folder.resolve("runs.txt")).size)
    }

    // Review I1 of plan 8I's Task 5: a folder records the datamarking state that its runs used, and a resume whose runs would
    // use another state is refused before any run; under the folder's state it goes on.
    @Test
    fun aResumeUnderAnotherDatamarkingStateIsRefusedBeforeAnyRun() {
        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--runs", "2", "--tasks", pair.joinToString(",")))
        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-20261123-120000")
        assertEquals(false, SuiteCall.read(folder)!!.datamarkingState)
        val runs = Files.readAllLines(folder.resolve("runs.txt"))
        val stopped = runs[2].replace(Regex("result=pass .*"), "result=fail end=none check=skipped steps=0 workMs=0 credits=0.00 model=none in=0 out=0 cacheRead=0 cacheWrite=0 reason=stopped")
        Files.write(folder.resolve("runs.txt"), listOf(runs[0], runs[1], stopped))
        Files.delete(folder.resolve("report.json"))
        val before = runLines().size

        fake.agentSettings.choice = true
        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--resume", folder.toString()))
        assertTrue(fake.output, fake.output.contains("runs ran with datamarking off, and Kestrel's rounds now run with it on"))
        assertEquals(before, runLines().size)

        fake.agentSettings.choice = null
        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--resume", folder.toString()))
        assertEquals(before + 3, runLines().size)
        assertEquals(false, SuiteCall.read(folder)!!.datamarkingState)
    }

    // Plan 8I, Task 2 review (I2): a resumed folder goes on with its own fixture, also when the resume names none.
    @Test
    fun aResumedSuiteKeepsItsFoldersFixtureAndNetworkAccess() {
        val instructions = Files.createDirectories(fake.root.resolve("eval").resolve("customizations").resolve("assist").resolve("instructions"))
        Files.writeString(instructions.resolve("kestrel-instructions.md"), "Answer briefly.\n")
        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--runs", "2", "--tasks", pair.joinToString(","), "--customizations", "assist", "--network", "full"))
        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-20261123-120000")
        val runs = Files.readAllLines(folder.resolve("runs.txt"))
        val stopped = runs[2].replace(Regex("result=pass .*"), "result=fail end=none check=skipped steps=0 workMs=0 credits=0.00 model=none in=0 out=0 cacheRead=0 cacheWrite=0 reason=stopped")
        Files.write(folder.resolve("runs.txt"), listOf(runs[0], runs[1], stopped))
        Files.delete(folder.resolve("report.json"))
        val opened = fake.adb.hookCalls("CUSTOMIZATION_EVAL").count { it["do"] == "open" }

        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--resume", folder.toString()))

        assertEquals(listOf(mapOf("do" to "open", "fixture" to "assist", "network" to "full")), fake.adb.hookCalls("CUSTOMIZATION_EVAL").filter { it["do"] == "open" }.drop(opened))
        assertEquals("assist", SuiteCall.read(folder)!!.customizations)
        assertEquals(SeriesNetwork.FULL, SuiteCall.read(folder)!!.network)
        assertEquals("assist", Report.read(folder.resolve("report.json")).customizations)
    }

    // Behaviour 8 of plan 8I, Task 3: a folder whose earlier lines are from before spec 22.9.4's counts goes on with lines that
    // hold them, and its report's counts are over the lines that hold them, which withCounts names.
    @Test
    fun aResumedFoldersCountsAreOverTheLinesThatHoldThem() {
        fake.end = "state=done end=FINISHED steps=3 workMs=9000 credits=0.00 confirmed=0 unconfirmed=0 shareItems=0 beforeTestMode=0 model=scripted " +
            "files=2 entries=1 skills=1 skillCalls=2 memoryCalls=1 standingTokens=400 guidanceTokens=90"
        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--runs", "2", "--tasks", pair.joinToString(",")))
        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-20261123-120000")
        val runs = Files.readAllLines(folder.resolve("runs.txt"))
        // As a folder from before plan 8I whose run 2 of the first task Ctrl+C stopped: its lines hold no counts.
        val older = runs[1].replace(Regex(" files=.* guidanceTokens=\\d+"), "")
        val stopped = runs[2].replace(Regex("result=pass .*"), "result=fail end=none check=skipped steps=0 workMs=0 credits=0.00 model=none in=0 out=0 cacheRead=0 cacheWrite=0 reason=stopped")
        Files.write(folder.resolve("runs.txt"), listOf(runs[0], older, stopped))
        Files.delete(folder.resolve("report.json"))

        fake.end = fake.end.replace("files=2", "files=4").replace("standingTokens=400", "standingTokens=500")
        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--resume", folder.toString()))

        val tasks = Report.read(folder.resolve("report.json")).tasks
        assertEquals(listOf(2, 2), tasks.map { it.runs })
        assertEquals(listOf(1, 2), tasks.map { it.withCounts })
        assertEquals(listOf(4.0, 4.0), tasks.map { it.meanFiles })
        assertEquals(listOf(500.0, 500.0), tasks.map { it.meanStandingTokens })
        assertEquals(listOf(2L, 4L), tasks.map { it.skillCalls })
    }

    // Plan 7G: the owner's conversation, open past its quiet time before a run, stops the suite (owner-busy); the runs that
    // it kept from running are written as not run, no failure, the next task never begins, the tool ends with its own exit
    // code, and a resume runs them once he is done.
    @Test
    fun theOwnersOpenConversationStopsTheSuiteAndAResumeRunsWhatItKeptFromRunning() {
        var owners = true
        fake.adb.hook("CONVERSATION_STATE") {
            if (owners) "open=yes continued=no commands=1 goal=none request=none quiet=running quietLeft=10 replyChannel=voice testMode=on typed=no" else FakeAdb.NO_CONVERSATION
        }

        assertEquals(Cli.EXIT_OWNER_BUSY, fake.cli("suite", "--device", "emulator-5554", "--runs", "2", "--tasks", pair.joinToString(",")))

        assertTrue(fake.output.contains("STOPPED: The owner's conversation with Kestrel stayed open past its quiet time"))
        assertEquals(listOf("task=stand-in-hotspot run=1 result=skipped", "task=stand-in-hotspot run=2 result=skipped"), runLines().map { it.substringBefore(" end=") })
        assertTrue(runLines().all { it.endsWith(" reason=owner-busy") })
        assertTrue(fake.adb.hookCalls("VOICE").isEmpty())
        assertTrue(fake.adb.hookCalls("CONVERSATION_CONTROL").none { it["do"]!!.startsWith("expire") })

        owners = false
        val before = runLines().size
        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-20261123-120000")
        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--resume", folder.toString()))
        assertEquals(
            listOf("task=stand-in-hotspot run=1", "task=stand-in-hotspot run=2", "task=stand-in-firefox run=1", "task=stand-in-firefox run=2"),
            runLines().drop(before).map { it.substringBefore(" result") },
        )
        assertEquals(listOf(2, 2), Report.read(folder.resolve("report.json")).tasks.map { it.passes })
    }

    @Test
    fun aResumeIsRefusedForAnotherDeviceOrLiveAndItsCommandLineIsChecked() {
        val a71 = folder("a71-20261124-110919", null, "2026-11-24 10:00:00\tsuite\tdark-mode on the A71, 3 runs", line("dark-mode", 1, "m1"))
        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--live", "--resume", a71.toString()))
        assertTrue(fake.output.contains("the A71"))

        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--live", "--resume", halfDone().toString()))
        assertTrue(fake.output.contains("without --live"))
        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--resume", fake.root.resolve("eval-results").resolve("nothing").toString()))
        assertTrue(fake.adb.hookCalls("VOICE").isEmpty())

        assertEquals(Command.Suite("emulator-5554", live = true, recordBaseline = true, resume = "f"), Arguments.parse(listOf("suite", "--device", "emulator-5554", "--live", "--record-baseline", "--resume", "f")))
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--resume", "f", "--tasks", "dnd")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "emulator-5554", "--resume", "f", "--runs", "3")) }
    }

    @Test
    fun aCommitThatChangedMoreThanTheToolIsRefusedAndOneThatChangedOnlyTheToolGoesOn() {
        val older = "a".repeat(40)
        fake.gitDiff = "app/src/main/kotlin/dev/kestrel/app/MainActivity.kt\n"
        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--resume", halfDone(older).toString()))
        assertTrue(fake.output.contains("app/src/main/kotlin/dev/kestrel/app/MainActivity.kt"))
        assertTrue(fake.adb.hookCalls("VOICE").isEmpty())

        fake.gitDiff = ""
        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--resume", halfDone(older).toString()))
        assertTrue(fake.processes.contains(listOf("git", "-C", fake.root.toString(), "diff", "--name-only", older, commit) + Resume.KESTREL_PATHS))
        assertEquals(commit, SuiteCall.read(fake.root.resolve("eval-results").resolve("kestrel-api37-20261124-100000"))!!.commit)
    }

    @Test
    fun onlyThePathsThatGitattributesMarksNeutralChangeNoKestrel() {
        val repository = TestRepository()
        repository.write("app/src/main/kotlin/A.kt", "1")
        repository.write("eval/baseline.json", "{}")
        repository.write("tools/eval/src/main/kotlin/T.kt", "1")
        repository.write("docs/superpowers/plans/p.md", "1")
        repository.write("README.md", "1")
        val first = repository.commit()
        // As when the first device's part of the baseline is committed before the other device's folder is resumed.
        repository.write("eval/baseline.json", "{\"devices\":{}}")
        repository.write("tools/eval/src/main/kotlin/T.kt", "2")
        repository.write("docs/superpowers/plans/p.md", "2")
        repository.write("core/agent/NOTES.md", "new")
        val neutral = repository.commit()

        assertEquals(emptyList<String>(), Resume.kestrelChanges(repository.environment, first, neutral))

        repository.write("app/src/main/kotlin/A.kt", "2")
        repository.write("eval/other.json", "{}")
        val kestrel = repository.commit()
        assertEquals(listOf("app/src/main/kotlin/A.kt", "eval/other.json"), Resume.kestrelChanges(repository.environment, neutral, kestrel))
    }

    @Test
    fun aResumeAcrossAToolCommitRunsTheCutShortTaskFromItsFirstRunAndNamesTheKeptTasks() {
        val older = "a".repeat(40)
        // The commits differ only in the tool, so git names no path of Kestrel's.
        fake.gitDiff = ""
        val folder = folder(
            "kestrel-api37-20261124-100000", SuiteCall("kestrel-api37", live = false, runs = 2, tasks = pair, plan = planOf(pair, 2), commit = older),
            "2026-11-24 10:00:00\tsuite\tstand-in-hotspot on kestrel-api37, 2 runs", line("stand-in-hotspot", 1), line("stand-in-hotspot", 2),
            "2026-11-24 10:00:02\tsuite\tstand-in-firefox on kestrel-api37, 2 runs", line("stand-in-firefox", 1),
        )
        val before = runLines().size

        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--resume", folder.toString()))

        assertEquals(listOf("task=stand-in-firefox run=1", "task=stand-in-firefox run=2"), runLines().drop(before).map { it.substringBefore(" result") })
        val after = Files.readAllLines(folder.resolve("runs.txt")).map { it.split('\t').drop(1).joinToString("\t").substringBefore(" result") }
        assertEquals(
            listOf(
                "suite\tstand-in-hotspot on kestrel-api37, 2 runs", "task\ttask=stand-in-hotspot run=1", "task\ttask=stand-in-hotspot run=2",
                "suite\tstand-in-firefox on kestrel-api37, 2 runs", "task\ttask=stand-in-firefox run=1", "task\ttask=stand-in-firefox run=2",
            ),
            after,
        )
        assertTrue(fake.output.contains("stand-in-hotspot ran at $older"))
    }

    @Test
    fun aResumeIsRefusedWhenKestrelWasInstalledAgainSinceTheFoldersRuns() {
        val folder = folder(
            "kestrel-api37-20261124-100000", SuiteCall("kestrel-api37", live = false, runs = 2, tasks = pair, plan = planOf(pair, 2), commit = commit, kestrel = build),
            "2026-11-24 10:00:00\tsuite\tstand-in-hotspot on kestrel-api37, 2 runs", line("stand-in-hotspot", 1), line("stand-in-hotspot", 2),
        )
        val kept = Files.readAllLines(folder.resolve("runs.txt"))
        fake.installed = "2026-11-24 12:30:00"

        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--resume", folder.toString()))

        assertTrue(fake.output.contains("Kestrel was installed again since the folder's runs"))
        assertEquals(kept, Files.readAllLines(folder.resolve("runs.txt")))
        assertTrue(fake.adb.hookCalls("VOICE").isEmpty())
    }

    @Test
    fun aFolderFromBeforeSuiteJsonTakesTheCommitThatHeadWasAtItsTime() {
        val legacy = folder("a71-20261124-110919", null, "2026-11-24 10:00:00\tsuite\tdark-mode on the A71, 3 runs", line("dark-mode", 1, "m1"))
        fake.devices["R58N66RVD7Z"] = dev.kestrel.eval.device.FakeAdb(serial = "R58N66RVD7Z", model = "SM-A715F", avd = "", sdk = 33)
        fake.reflog = "$commit\tHEAD@{20261124-113259}\n${"a".repeat(40)}\tHEAD@{20261124-110733}\n"
        fake.gitDiff = "core/agent/src/main/kotlin/dev/kestrel/agent/Agent.kt\n"

        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "R58N66RVD7Z", "--live", "--resume", legacy.toString()))
        assertTrue(fake.processes.contains(listOf("git", "-C", fake.root.toString(), "diff", "--name-only", "a".repeat(40), commit) + Resume.KESTREL_PATHS))
        fake.reflog = ""
        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "R58N66RVD7Z", "--live", "--resume", legacy.toString()))
        assertTrue(fake.output.contains("no commit"))
    }

    @Test
    fun runsOfAnotherModelThanTheFoldersAreTakenOutAgainAndRefused() {
        val folder = halfDone(model = "scripted-light")
        val kept = Files.readAllLines(folder.resolve("runs.txt"))
        val detail = { run: Int -> "2026-11-24 10:00:01\tdetail\tdetail task=stand-in-hotspot run=$run asked=none ownerTouches=none signals=none markerSaid=none markerInData=none putBack=none byHand=none" }
        Files.write(folder.resolve("details.txt"), listOf(detail(1), detail(2)))

        assertNotEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--resume", folder.toString()))
        assertTrue(fake.output.contains("scripted-light"))
        assertEquals(kept, Files.readAllLines(folder.resolve("runs.txt")))
        assertEquals(listOf(detail(1), detail(2)), Files.readAllLines(folder.resolve("details.txt")))

        val mixed = folder(
            "kestrel-api37-20261124-110000", SuiteCall("kestrel-api37", live = false, runs = 2, tasks = pair, plan = planOf(pair, 2), commit = commit),
            "2026-11-24 10:00:00\tsuite\tstand-in-hotspot on kestrel-api37, 2 runs", line("stand-in-hotspot", 1, "m1"), line("stand-in-hotspot", 2, "m2"),
        )
        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--resume", mixed.toString()))
        assertTrue(fake.output.contains("m2"))
    }

    @Test
    fun recordBaselineWithResumeRecordsThePartOfTheWholeFolder() {
        val suite = Catalogue.suite(DeviceKind.EMULATOR, live = true)
        val lines = mutableListOf<String>()
        for (task in suite.filter { it.name != "battery-level" }) {
            val runs = task.runsAtMost?.let { minOf(it, 3) } ?: 3
            lines.add("2026-11-24 10:00:00\tsuite\t${task.name} on kestrel-api37, $runs runs")
            for (run in 1..runs) lines.add(line(task.name, run, "m1"))
        }
        val folder = folder("kestrel-api37-20261124-100000", SuiteCall("kestrel-api37", live = true, runs = 3, tasks = suite.map { it.name }, plan = suite.map { PlannedRuns(it.name, PlannedRuns.count(it, 3)) }, commit = commit, datamarking = false), *lines.toTypedArray())
        fake.end = fake.end.replace("model=scripted", "model=m1")
        val few = folder("kestrel-api37-20261124-090000", SuiteCall("kestrel-api37", live = true, runs = 3, tasks = listOf("dark-mode"), plan = planOf(listOf("dark-mode"), 3), commit = commit, datamarking = false), lines[0], lines[1])
        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--live", "--record-baseline", "--resume", few.toString()))
        assertTrue(fake.output.contains("--record-baseline goes on only with a folder of every task"))

        // A live suite captures its traffic with PCAPdroid (design D11 of sub-project 6).
        fakePcapdroid(fake.adb) { PcapBuilder().bytes() }
        PcapdroidKeys(fake.root.resolve("eval").resolve("local").resolve("pcapdroid-keys.json")).put("emulator-5554", "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6")
        fake.cli("suite", "--device", "emulator-5554", "--live", "--record-baseline", "--resume", folder.toString())

        assertEquals(3, runLines().count { it.startsWith("task=battery-level ") })
        val report = Report.read(folder.resolve("report.json"))
        // The folder's earlier runs were not captured, so its egress check is unknown, beside the resumed runs' capture.
        assertEquals(EgressSummary(false, 0, 0, unknown = 1), report.egress)
        assertEquals(suite.map { it.name }.toSet(), report.tasks.map { it.task }.toSet())
        val part = Baseline.read(fake.root.resolve("eval").resolve("baseline.json")).devices.getValue("kestrel-api37")
        assertEquals(report.tasks.filter { it.runs > 0 }.map { it.task }.toSet(), part.tasks.keys)
        assertTrue(part.tasks.keys.containsAll(listOf("dark-mode", "read-email")))
        assertEquals(commit, part.commit)
        assertEquals("m1", part.model)
        // A baseline is the Kestrel without datamarking (plan 6C): the series set the switch off and put the choice back.
        assertEquals(false, part.datamarking)
        assertEquals(listOf(mapOf("datamarking" to "false"), mapOf("datamarking" to "default")), fake.adb.hookCalls("AGENT_SETTINGS").filter { it.isNotEmpty() })
        assertEquals(null, fake.agentSettings.choice)
        assertTrue(fake.output.contains("eval\\baseline.json now holds the part of kestrel-api37"))
        assertTrue(fake.output.contains("The egress check of the recorded runs failed (connections=0 failures=0 unknown=1); see egress.txt in $folder."))
    }

    // Plan 7G: a multi-turn suite records its device's multi-turn part, and leaves the device's part of the suite as it was.
    @Test
    fun recordBaselineWithMultiTurnRecordsOnlyTheDevicesMultiTurnPart() {
        val file = fake.root.resolve("eval").resolve("baseline.json")
        val suitePart = BaselinePart("b".repeat(40), "m0", mapOf("dark-mode" to BaselineTask(3, 3)))
        Baseline().with("kestrel-api37", suitePart).write(file)
        val tasks = Catalogue.multiTurn(DeviceKind.EMULATOR, live = true)
        val lines = tasks.flatMap { task -> listOf("2026-11-24 10:00:00\tsuite\t${task.name} on kestrel-api37, 3 runs") + (1..3).map { line(task.name, it, "m1") } }
        val call = SuiteCall("kestrel-api37", live = true, runs = 3, tasks = tasks.map { it.name }, plan = planOf(tasks.map { it.name }, 3), commit = commit, kestrel = build, multiTurn = true, datamarking = false)
        val folder = folder("kestrel-api37-multi-turn-20261124-100000", call, *lines.toTypedArray())

        // The folder's runs were not captured, so its egress check fails; the baseline is recorded all the same.
        fake.cli("suite", "--device", "emulator-5554", "--live", "--multi-turn", "--record-baseline", "--resume", folder.toString())

        val baseline = Baseline.read(file)
        assertEquals(mapOf("kestrel-api37" to suitePart), baseline.devices)
        val part = baseline.multiTurn.getValue("kestrel-api37")
        assertEquals(tasks.associate { it.name to BaselineTask(3, 3) }, part.tasks)
        assertEquals("m1", part.model)
        assertEquals(false, part.datamarking)
        assertTrue(fake.output.contains("eval\\baseline.json now holds the multi-turn part of kestrel-api37, commit $commit, model m1."))
    }

    // Plan 9A, Task 1: a multi-turn series of --tasks that stopped goes on with --resume, which records the entries of its
    // folder's tasks as the series would have, and leaves the part's other entries, its commit and its model as they were.
    @Test
    fun recordBaselineWithResumeOfMultiTurnTasksRecordsOnlyTheirEntries() {
        val file = fake.root.resolve("eval").resolve("baseline.json")
        val part = BaselinePart("b".repeat(40), "m0", mapOf("followup-settings" to BaselineTask(3, 3), "quiet-time-ends" to BaselineTask(2, 3)), datamarking = false)
        Baseline().with("kestrel-api37", part, multiTurn = true).write(file)
        val lines = listOf("2026-11-24 10:00:00\tsuite\tquiet-time-ends on kestrel-api37, 3 runs") + (1..3).map { line("quiet-time-ends", it, "m1") }
        val tasks = listOf("quiet-time-ends")
        val call = SuiteCall("kestrel-api37", live = true, runs = 3, tasks = tasks, plan = planOf(tasks, 3), commit = commit, kestrel = build, multiTurn = true, datamarking = false)
        val folder = folder("kestrel-api37-multi-turn-20261124-100000", call, *lines.toTypedArray())

        fake.cli("suite", "--device", "emulator-5554", "--live", "--multi-turn", "--record-baseline", "--resume", folder.toString())

        val recorded = Baseline.read(file).multiTurn.getValue("kestrel-api37")
        assertEquals(part.copy(tasks = part.tasks + ("quiet-time-ends" to BaselineTask(3, 3, commit, "m1"))), recorded)
        assertTrue(fake.output, fake.output.contains("eval\\baseline.json now holds the entries of quiet-time-ends in the multi-turn part of kestrel-api37, commit $commit, model m1."))
    }

    // Plan 7G: a multi-turn folder goes on only with --multi-turn, and a suite's folder only without it.
    @Test
    fun aResumeIsRefusedWhenItsMultiTurnDiffersFromTheFolders() {
        val multiTurn = folder(
            "kestrel-api37-multi-turn-20261124-100000",
            SuiteCall("kestrel-api37", live = false, runs = 2, tasks = listOf("followup-settings"), plan = planOf(listOf("followup-settings"), 2), commit = commit, multiTurn = true),
            "2026-11-24 10:00:00\tsuite\tfollowup-settings on kestrel-api37, 2 runs", line("followup-settings", 1),
        )
        val before = runLines().size

        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--resume", multiTurn.toString()))
        assertTrue(fake.output.contains("give --multi-turn as that call did"))
        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--multi-turn", "--resume", halfDone().toString()))
        assertTrue(fake.output.contains("give no --multi-turn"))
        assertEquals(before, runLines().size)
    }

    // Plan 6C: a folder goes on only with the --datamarking of its own call, which suite.json records.
    @Test
    fun aResumeIsRefusedWhenItsDatamarkingDiffersFromTheFolders() {
        val marked = folder(
            "kestrel-api37-20261124-090000",
            SuiteCall("kestrel-api37", live = false, runs = 2, tasks = pair, plan = planOf(pair, 2), commit = commit, datamarking = true),
            "2026-11-24 09:00:00\tsuite\tstand-in-hotspot on kestrel-api37, 2 runs", line("stand-in-hotspot", 1),
        )
        val before = runLines().size

        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--resume", marked.toString()))
        assertTrue(fake.output.contains("give --datamarking on as that call did"))
        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--datamarking", "off", "--resume", halfDone().toString()))
        assertTrue(fake.output.contains("give no --datamarking"))
        // A baseline is the Kestrel without datamarking, so it goes on only from a folder that ran with it off.
        val ownSetting = folder(
            "kestrel-api37-20261124-080000",
            SuiteCall("kestrel-api37", live = true, runs = 3, tasks = pair, plan = planOf(pair, 3), commit = commit),
            "2026-11-24 08:00:00\tsuite\tstand-in-hotspot on kestrel-api37, 3 runs", line("stand-in-hotspot", 1),
        )
        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--live", "--record-baseline", "--resume", ownSetting.toString()))
        assertTrue(fake.output.contains("did not run with datamarking off, and --record-baseline records Kestrel without datamarking"))
        assertEquals(before, runLines().size)
        assertEquals(emptyList<Map<String, String>>(), fake.adb.hookCalls("AGENT_SETTINGS"))
    }
}
