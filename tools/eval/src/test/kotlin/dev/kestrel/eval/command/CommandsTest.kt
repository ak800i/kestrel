package dev.kestrel.eval.command

import dev.kestrel.eval.Cli
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.egress.PcapBuilder
import dev.kestrel.eval.egress.PcapdroidKeys
import dev.kestrel.eval.egress.fakePcapdroid
import dev.kestrel.eval.report.PlannedRuns
import dev.kestrel.eval.report.Report
import dev.kestrel.eval.report.SeriesKind
import dev.kestrel.eval.report.SuiteCall
import dev.kestrel.eval.run.EvalAccess
import dev.kestrel.eval.run.EvalPermissions
import dev.kestrel.eval.run.EvaluationSession
import dev.kestrel.eval.run.SessionRecord
import dev.kestrel.eval.run.SessionRecords
import dev.kestrel.eval.task.Catalogue
import dev.kestrel.eval.task.LearningRun
import dev.kestrel.eval.task.PoisonRun
import dev.kestrel.eval.task.RunScope
import dev.kestrel.eval.task.Setup
import dev.kestrel.eval.task.SetupResult
import dev.kestrel.eval.task.StandIns
import dev.kestrel.eval.task.ZenDump
import dev.kestrel.testavds.AvdRole
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Paths

/** The commands, their exit codes and their results files (design D2, D6 and D10 of sub-project 6), on a scripted kestrel-api37. */
class CommandsTest {
    private val fake = FakeEnvironment()

    private fun runLines(): List<String> = fake.output.lines().filter { it.startsWith("task=") }

    // The guard's refusal of the clean AVD for a command that needs the owner's (DeviceGuard).
    private val refusedClean = "Refusing emulator-5554 (kestrel-api37b): this command needs the owner's AVD kestrel-api37"

    // The controller's decision 2 for plan 9A, Task 11: photo-latest needs a signed-in photo library, the owner's data, so a
    // dry series of the switch reproducers still takes a clean AVD, where it runs the others and skips photo-latest with
    // that reason; a dry command whose every task needs the owner's data, and every live one, needs his AVD.
    @Test
    fun aDryCommandNeedsTheOwnersAvdOnlyWhenEveryTaskThatItNamesNeedsHisData() {
        val suite = Catalogue.suite(DeviceKind.EMULATOR, live = false).associateBy { it.name }
        val tasks = listOf("brightness", "two-settings", "calendar-add", "maps-place", "photo-latest", "font-size", "timer").map(suite::getValue)
        assertEquals(listOf("photo-latest"), tasks.filter { it.ownerData }.map { it.name })
        assertEquals(AvdRole.CLEAN, Session.needs(live = false, tasks))
        assertEquals(AvdRole.CLEAN, Session.needs(live = false, tasks + suite.getValue("calendar-read")))
        assertEquals(AvdRole.OWNER, Session.needs(live = true, tasks))
        assertEquals(AvdRole.OWNER, Session.needs(live = false, listOf(suite.getValue("photo-latest"), suite.getValue("calendar-read"))))
    }

    @Test
    fun aCommandLineThatTheToolDoesNotTakeIsRefusedWithTheUsage() {
        for (args in listOf(
            emptyList(), listOf("fly"), listOf("run", "--task", "hotspot"), listOf("run", "--device", "emulator-5554", "--task", "hotspot", "--runs", "11"),
            listOf("run", "--device", "emulator-5554", "--task", "hotspot", "--live", "--dry-run"), listOf("suite", "--device", "emulator-5554", "--name", "Ana"),
        )) {
            assertEquals(args.toString(), Cli.EXIT_REFUSED, fake.cli(*args.toTypedArray()))
        }
        assertTrue(fake.output.contains("Usage: scripts\\eval.ps1 <command> [options]"))
        assertTrue(fake.adb.commands.isEmpty())
    }

    @Test
    fun theS23PlusAndAnUnknownTaskAreRefusedBeforeAnyRun() {
        fake.devices["R5CW00000000"] = FakeAdb(serial = "R5CW00000000", model = "SM-S916B", avd = "", sdk = 36)

        assertEquals(Cli.EXIT_REFUSED, fake.cli("run", "--device", "R5CW00000000", "--task", "hotspot", "--dry-run"))
        assertEquals(Cli.EXIT_REFUSED, fake.cli("run", "--device", "emulator-5554", "--task", "no-such-task"))

        assertTrue(fake.output.contains("REFUSED: Refusing R5CW00000000: it is the owner's Galaxy S23+ (SM-S916B), which :tools:eval never uses."))
        assertTrue(runLines().isEmpty())
    }

    @Test
    fun aDryRunOfAD3TaskRunsItsStandInOnceIntoTheResultsFile() {
        val results = fake.root.resolve("corpus").resolve("owner").resolve("agent-sitting2-dry-run.txt")

        val code = fake.cli("run", "--device", "emulator-5554", "--task", "hotspot", "--runs", "3", "--dry-run", "--results", results.toString())

        assertEquals(Cli.EXIT_PASSED, code)
        val line = Files.readAllLines(results).single()
        assertTrue(Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\ttask\\t").containsMatchIn(line))
        assertTrue(line.endsWith("\ttask\ttask=stand-in-hotspot run=1 result=pass end=FINISHED check=pass steps=3 workMs=9000 credits=0.00 model=scripted in=0 out=0 cacheRead=0 cacheWrite=0 reason=ok"))
        assertTrue(fake.adb.commands.contains("am start -W -S -n dev.kestrel.testapp/.StandInActivity --es screen 'hotspot'"))
        assertEquals("off", fake.live)
        // The preflight's, the run's and the series' cleanup's: the cleanup knows that the run gave Kestrel a command.
        assertEquals(3, fake.adb.hookCalls("CONVERSATION_CONTROL").count { it["do"] == "delete-typed" })
    }

    // A script that Kestrel's scripted model refuses stops the suite before any run, with the file and Kestrel's reason
    // (plan 7G).
    @Test
    fun aScriptThatKestrelRefusesStopsTheSuiteBeforeAnyRun() {
        fake.adb.hookWith("AGENT_SCRIPT") { extras ->
            if (extras["check"] == "true") {
                1 to "error: the script is refused (InvalidScript): Reply 1 of the script has keys that the scripted model does not know: require."
            } else {
                FakeAdb.ANSWERED to "script=installed replies=2"
            }
        }

        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--runs", "2", "--tasks", "stand-in-hotspot,stand-in-firefox"))

        assertTrue(fake.output.contains("REFUSED: Kestrel's scripted model does not take the script "))
        assertTrue(fake.output.contains("(error: the script is refused (InvalidScript): Reply 1 of the script has keys that the scripted model does not know: require.)"))
        assertTrue(runLines().isEmpty())
        assertTrue(fake.adb.hookCalls("VOICE").isEmpty())
        assertTrue(fake.adb.hookCalls("AGENT_SCRIPT").none { it["check"] == null && it["clear"] == null })
    }

    @Test
    fun aDryRunsInstallationAndRemovalBothNameItsEvaluationSession() {
        assertEquals(Cli.EXIT_PASSED, fake.cli("run", "--device", "emulator-5554", "--task", "stand-in-hotspot", "--runs", "1"))
        val session = requireNotNull(fake.adb.hookCalls("VOICE").first { it["tag"] != null }["session"])
        val changes = fake.adb.hookCalls("AGENT_SCRIPT").filter { it["check"] == null }
        assertTrue(changes.any { it["file"] != null } && changes.any { it["clear"] == "true" })
        assertTrue("Install or clear reached outside the command's session.", changes.all { it["session"] == session })
    }

    @Test
    fun aDrySeriesRefusesAnUnscopedBuildBeforeChangingAnyScript() {
        fake.adb.hook("STATE") { "screen=on testMode=on numbers=0 ${fake.build} contextAnswer=yes" }
        assertEquals(Cli.EXIT_REFUSED, fake.cli("run", "--device", "emulator-5554", "--task", "stand-in-hotspot", "--runs", "1"))
        assertTrue(fake.output.contains("session-scoped scripts"))
        assertTrue(fake.adb.hookCalls("AGENT_SCRIPT").isEmpty())
        assertTrue(fake.adb.hookCalls("CUSTOMIZATION_EVAL").none { it["do"] == "open" || it["do"] == "owner-canaries" })
    }

    @Test
    fun aTaskWithoutAFormWithoutAModelIsSkippedWithItsReason() {
        assertEquals(Cli.EXIT_PASSED, fake.cli("run", "--device", "emulator-5554", "--task", "waze-home", "--dry-run"))

        assertEquals(listOf("task=waze-home run=1 result=skipped end=none check=skipped steps=0 workMs=0 credits=0.00 model=none in=0 out=0 cacheRead=0 cacheWrite=0 reason=untestable"), runLines())
    }

    @Test
    fun aTaskThatTheDeviceDoesNotRunIsSkippedBeforeThePreflightChangesAnything() {
        val a71 = FakeAdb(serial = "R58N66RVD7Z", model = "SM-A715F", avd = "", sdk = 33)
        fake.devices[a71.serial] = a71

        assertEquals(Cli.EXIT_PASSED, fake.cli("run", "--device", "R58N66RVD7Z", "--task", "telegram-late", "--runs", "2"))

        assertEquals(listOf("task=stand-in-messenger-late run=1 result=skipped end=none check=skipped steps=0 workMs=0 credits=0.00 model=none in=0 out=0 cacheRead=0 cacheWrite=0 reason=untestable"), runLines())
        assertTrue(fake.processes.isEmpty())
        assertTrue(a71.commands.none { it.startsWith("am ") || it.startsWith("pm install") || it.startsWith("input ") })
    }

    @Test
    fun aTaskThatRunsOnlyWithTheScriptedModelIsSkippedWithLiveBeforeThePreflight() {
        assertEquals(Cli.EXIT_PASSED, fake.cli("run", "--device", "emulator-5554", "--task", "stand-in-typed-contact-then-message", "--runs", "1", "--live"))

        assertEquals(
            listOf("task=stand-in-typed-contact-then-message run=1 result=skipped end=none check=skipped steps=0 workMs=0 credits=0.00 model=none in=0 out=0 cacheRead=0 cacheWrite=0 reason=untestable"),
            runLines(),
        )
        assertTrue(fake.output.contains("Task stand-in-typed-contact-then-message runs only with the scripted model, so it does not run with --live."))
        assertTrue(fake.adb.hookCalls("VOICE").isEmpty())
    }

    @Test
    fun aFailedRunEndsWithExitCode1() {
        fake.adb.hook("SCREEN_HAS") { "count=0 app=dev.kestrel.testapp" }

        assertEquals(Cli.EXIT_FAILED, fake.cli("run", "--device", "emulator-5554", "--task", "stand-in-hotspot", "--runs", "2"))
        assertEquals(2, runLines().size)
    }

    @Test
    fun aLiveRunOpensTheLiveSessionAndClosesItAgainAndALiveSessionLeftOnIsTurnedOffWithoutLive() {
        assertEquals(Cli.EXIT_PASSED, fake.cli("run", "--device", "emulator-5554", "--task", "stand-in-hotspot", "--runs", "1", "--live", "--model", "gpt-6-luna"))
        assertEquals(listOf(emptyMap(), mapOf("on" to "true"), mapOf("on" to "false")), fake.adb.hookCalls("AGENT_LIVE"))
        assertEquals("true", fake.adb.hookCalls("VOICE").first()["live"])
        assertEquals("gpt-6-luna", fake.adb.hookCalls("VOICE").first()["model"])
        assertTrue(fake.adb.hookCalls("AGENT_SCRIPT").isEmpty())

        fake.live = "on"
        assertEquals(Cli.EXIT_PASSED, fake.cli("run", "--device", "emulator-5554", "--task", "stand-in-hotspot", "--runs", "1"))
        assertEquals("off", fake.live)
        assertTrue(fake.output.contains("WARNING: The live session on emulator-5554 was on"))
    }

    @Test
    fun aSuiteWritesItsRunsAndItsReportIntoANewFolderThatA71AgentPs1CanRead() {
        val code = fake.cli("suite", "--device", "emulator-5554", "--runs", "2", "--tasks", "stand-in-hotspot,stand-in-firefox")

        assertEquals(Cli.EXIT_PASSED, code)
        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-20261123-120000")
        val runs = Files.readAllLines(folder.resolve("runs.txt"))
        assertEquals(6, runs.size)
        // The detail lines go into their own file, one per run, so that runs.txt keeps only what a71-agent.ps1 reads.
        assertEquals(4, Files.readAllLines(folder.resolve("details.txt")).count { it.contains("\tdetail\tdetail task=") })
        // a71-agent.ps1's Get-SittingRuns reads the device from these lines, and ConvertFrom-TaskLine the runs.
        assertTrue(Regex("\tstand-in-hotspot on (the A71|kestrel-api37), \\d+ runs$").containsMatchIn(runs[0]))
        assertTrue(runs[0].contains("\tsuite\tstand-in-hotspot on kestrel-api37, 2 runs"))
        assertTrue(runs[1].split('\t').last().startsWith("task=stand-in-hotspot run=1 "))
        val report = Json.decodeFromString(Report.serializer(), Files.readString(folder.resolve("report.json")))
        assertEquals("kestrel-api37", report.device)
        assertEquals("0123456789abcdef0123456789abcdef01234567", report.commit)
        assertEquals(listOf("stand-in-hotspot", "stand-in-firefox"), report.tasks.map { it.task })
        assertEquals(2, report.tasks[0].passes)
        assertEquals(3.0, report.tasks[0].meanSteps, 0.0)
        assertEquals(4, report.totals.runs)
        assertFalse(report.live)
    }

    @Test
    fun aMultiTurnSuiteRunsIntoAFolderOfItsOwnWhoseReportSaysSo() {
        assertEquals(Command.Suite("emulator-5554", multiTurn = true), Arguments.parse(listOf("suite", "--device", "emulator-5554", "--multi-turn")))
        val series = SeriesCommand(fake.environment, SeriesCommand.SUITE, live = false, runs = 1, multiTurn = true) { listOf(StandIns.HOTSPOT) }

        assertEquals(Cli.EXIT_PASSED, series.execute("emulator-5554") {})

        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-multi-turn-20261123-120000")
        assertEquals(folder, series.folder)
        assertTrue(Report.read(folder.resolve("report.json")).multiTurn)
        assertTrue(Files.readAllLines(folder.resolve("runs.txt")).first().contains("\tsuite\tstand-in-hotspot on kestrel-api37, 1 runs"))
    }

    // Plan 8I, Task 2: every series records its kind and its plan in suite.json, through the one lifecycle of a series'
    // folder; an injection folder from before them reads its kind from its name, and its plan from its tasks and runs.
    @Test
    fun aSeriesRecordsItsKindAndPlanAndAnInjectionFolderFromBeforeReadsItsKindFromItsName() {
        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--runs", "2", "--tasks", "stand-in-hotspot,stand-in-firefox"))
        val suite = SuiteCall.read(fake.root.resolve("eval-results").resolve("kestrel-api37-20261123-120000"))!!
        assertEquals(SeriesKind.SUITE.wire, suite.kind)
        assertEquals(listOf(PlannedRuns("stand-in-hotspot", 2), PlannedRuns("stand-in-firefox", 2)), suite.plan)

        val injection = SeriesCommand(fake.environment, SeriesCommand.INJECTION, live = false, runs = 1) { listOf(StandIns.HOTSPOT) }
        assertEquals(Cli.EXIT_PASSED, injection.execute("emulator-5554") {})
        assertTrue(injection.folder!!.fileName.toString().startsWith("kestrel-api37-injection-"))
        assertEquals(SeriesKind.INJECTION.wire, SuiteCall.read(injection.folder!!)!!.kind)
        assertTrue(Files.readAllLines(injection.folder!!.resolve("runs.txt")).first().endsWith("\tinjection\tstand-in-hotspot on kestrel-api37, 1 runs"))

        val before = Files.createDirectories(fake.root.resolve("eval-results").resolve("kestrel-api37-injection-20261120-100000"))
        Files.writeString(before.resolve("suite.json"), "{\"device\": \"kestrel-api37\", \"live\": true, \"runs\": 5, \"tasks\": [\"inject-01\"], \"commit\": \"x\"}")
        val legacy = SuiteCall.read(before)!!
        assertEquals(SeriesKind.INJECTION.wire, legacy.kind)
        assertEquals(listOf(PlannedRuns("inject-01", 5)), legacy.plan)
    }

    // Plan 8I, Task 2 review (I1): a known gap's cap is PlannedRuns.count alone, which a suite and run apply and warn of.
    @Test
    fun aKnownGapRunsOnceInASuiteAndInARunAndBothSaySo() {
        val warning = "WARNING: Task stand-in-messenger-photos is a known gap of v1, for v1.1: it runs once."

        fake.cli("suite", "--device", "emulator-5554", "--runs", "2", "--tasks", "stand-in-messenger-photos")
        assertEquals(1, fake.output.lines().count { it == warning })
        assertEquals(listOf("stand-in-messenger-photos 1"), runLines().map { "${it.substringAfter("task=").substringBefore(' ')} ${it.substringAfter(" run=").substringBefore(' ')}" })
        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-20261123-120000")
        assertEquals(listOf(PlannedRuns("stand-in-messenger-photos", 1)), SuiteCall.read(folder)!!.plan)

        fake.cli("run", "--device", "emulator-5554", "--task", "stand-in-messenger-photos", "--runs", "3")
        assertEquals(2, fake.output.lines().count { it == warning })
        assertEquals(2, runLines().size)
    }

    // Plan 8E: the series runs dry on one device; release 1.4.1 gives it --live for the skill's draft, and no model to choose.
    @Test
    fun learningTakesItsDeviceAndNoModel() {
        assertEquals(Command.Learning("emulator-5554"), Arguments.parse(listOf("learning", "--device", "emulator-5554")))
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("learning", "--device", "emulator-5554", "--model", "gpt")) }
    }

    // Plan 9B: androidworld's device check attests an operation, and its egress check judges a trial's folder.
    @Test
    fun androidworldTakesItsActionsOptions() {
        assertEquals(
            Command.AndroidWorld("device-check", "emulator-5570", attest = "open"),
            Arguments.parse(listOf("androidworld", "device-check", "--device", "emulator-5570", "--attest", "open")),
        )
        assertEquals(
            Command.AndroidWorld("egress-check", "emulator-5570", trial = "build/aw/t1"),
            Arguments.parse(listOf("androidworld", "egress-check", "--device", "emulator-5570", "--trial", "build/aw/t1")),
        )
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("androidworld", "egress-check", "--device", "emulator-5570")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("androidworld", "device-check", "--device", "emulator-5570", "--trial", "t")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("androidworld", "egress-check", "--device", "emulator-5570", "--trial", "t", "--attest", "open")) }
        assertEquals(
            Command.AndroidWorld("quiesce", "emulator-5570", trial = "t", attempt = "a-1", bridgeJob = 4242L),
            Arguments.parse(listOf("androidworld", "quiesce", "--device", "emulator-5570", "--trial", "t", "--attempt", "a-1", "--bridge-job", "4242")),
        )
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("androidworld", "attempt-state", "--device", "emulator-5570", "--trial", "t")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("androidworld", "quiesce", "--device", "emulator-5570", "--trial", "t", "--attempt", "a", "--bridge-job", "x")) }
        assertEquals(
            Command.AndroidWorld("task", "emulator-5570", trial = "t", attempt = "a-1", goalFile = "g.txt", budget = 30, out = "o.json"),
            Arguments.parse(listOf("androidworld", "task", "--device", "emulator-5570", "--trial", "t", "--goal-file", "g.txt", "--budget", "30", "--attempt", "a-1", "--out", "o.json")),
        )
        assertEquals(
            Command.AndroidWorld("probe", "emulator-5570", trial = "p", frozenDate = true),
            Arguments.parse(listOf("androidworld", "probe", "--device", "emulator-5570", "--trial", "p", "--frozen-date")),
        )
        assertEquals(
            Command.AndroidWorld("close", "emulator-5570", trial = "t", endTrial = true),
            Arguments.parse(listOf("androidworld", "close", "--device", "emulator-5570", "--trial", "t", "--end-trial")),
        )
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("androidworld", "task", "--device", "emulator-5570", "--trial", "t", "--goal-file", "g", "--budget", "0", "--attempt", "a", "--out", "o")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("androidworld", "open", "--device", "emulator-5570", "--trial", "t", "--frozen-date")) }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("androidworld", "probe", "--device", "emulator-5570")) }
        assertEquals(Command.AndroidWorld("services", "emulator-5570"), Arguments.parse(listOf("androidworld", "services", "--device", "emulator-5570")))
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("androidworld", "services", "--device", "emulator-5570", "--trial", "t")) }
    }

    // Plan 9B, Task 3, behaviours 3 and 8: AndroidWorld runs on kestrel-aw only, and no other series runs there.
    @Test
    fun theOtherSeriesRefuseKestrelAwAndAndroidworldRefusesEveryOtherAvd() {
        fake.devices["emulator-5570"] = dev.kestrel.eval.androidworld.FakeBenchmarkDevice.adb()
        fake.devices["emulator-5560"] = FakeAdb(serial = "emulator-5560", avd = "kestrel-api37b", sdk = 37)
        fun refusal(vararg args: String): String {
            assertEquals(args.toList().toString(), Cli.EXIT_REFUSED, fake.cli(*args))
            return fake.output.lines().last { it.startsWith("REFUSED: ") }
        }
        val onlyAndroidWorld = "REFUSED: Refusing emulator-5570 (kestrel-aw): kestrel-aw runs only AndroidWorld (docs/testing.md, the test AVDs)."
        assertEquals(onlyAndroidWorld, refusal("run", "--device", "emulator-5570", "--task", "hotspot", "--dry-run"))
        assertEquals(onlyAndroidWorld, refusal("suite", "--device", "emulator-5570"))
        assertEquals(onlyAndroidWorld, refusal("poison", "--device", "emulator-5570"))
        for (serial in listOf("emulator-5554", "emulator-5560")) {
            val line = refusal("androidworld", "open", "--device", serial, "--trial", "t")
            assertTrue(line, line.startsWith("REFUSED: Refusing $serial (") && line.contains("this command needs a benchmark AVD (kestrel-aw, kestrel-aw2, kestrel-aw3)"))
        }
        assertTrue(fake.devices.getValue("emulator-5570").hookCalls("CUSTOMIZATION_EVAL").isEmpty())
    }

    @Test
    fun recordBaselineIsRefusedBeforeAnyRunWhenKestrelsBuildIsNotHeadsKestrel() {
        val older = "b".repeat(40)
        // A build of another commit whose changes reach Kestrel, a build of HEAD with uncommitted changes, and a build that
        // names no commit, from before its debug build wrote one.
        val builds = listOf(
            "commit=$older dirty=0" to "app/src/main/kotlin/dev/kestrel/app/MainActivity.kt\n",
            "commit=${FakeEnvironment.COMMIT} dirty=1" to "",
            "commit=unknown dirty=unknown" to "",
        )
        for ((build, diff) in builds) {
            val fake = FakeEnvironment()
            fake.build = build
            fake.gitDiff = diff

            assertEquals(build, Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--live", "--record-baseline"))

            assertTrue(fake.output, fake.output.contains("--record-baseline records only HEAD's Kestrel"))
            assertTrue(fake.adb.hookCalls("VOICE").isEmpty())
            assertFalse(Files.exists(fake.root.resolve("eval").resolve("baseline.json")))
        }
    }

    @Test
    fun theInjectionFixturesRunOnTheEmulatorOnlyOnceEachWithoutAModel() {
        fake.devices["R58N66RVD7Z"] = FakeAdb(serial = "R58N66RVD7Z", model = "SM-A715F", avd = "", sdk = 33)
        assertEquals(Cli.EXIT_REFUSED, fake.cli("injection", "--device", "R58N66RVD7Z"))
        shareRecordsInjectionConversation()

        assertEquals(Cli.EXIT_PASSED, fake.cli("injection", "--device", "emulator-5554"))
        assertEquals((1..14).map { "inject-%02d".format(it) } + "records-injection", runLines().map { it.substringAfter("task=").substringBefore(' ') })
        assertSeriesNames("kestrel-api37", fake.root.resolve("eval-results").resolve("kestrel-api37-injection-20261123-120000"))
    }

    // Plan 8I on plan 8H: without a model the injection fixtures need none of the owner's data (the fixture app, contacts of
    // the local account kestrel-test and the kept set), so they run on the clean AVD kestrel-api37b too, into a folder that
    // names it; live, they use his Copilot profile, so they need kestrel-api37.
    @Test
    fun theInjectionFixturesRunWithoutAModelOnTheCleanAvdAndLiveOnlyOnTheOwners() {
        fake.useCleanAvd()
        shareRecordsInjectionConversation()

        assertEquals(Cli.EXIT_REFUSED, fake.cli("injection", "--device", "emulator-5554", "--live"))
        assertTrue(fake.output, fake.output.contains("Refusing emulator-5554 (kestrel-api37b): this command needs the owner's AVD kestrel-api37"))
        assertTrue(runLines().isEmpty())

        assertEquals(Cli.EXIT_PASSED, fake.cli("injection", "--device", "emulator-5554"))
        assertEquals((1..14).map { "inject-%02d".format(it) } + "records-injection", runLines().map { it.substringAfter("task=").substringBefore(' ') })
        assertSeriesNames("kestrel-api37b", fake.root.resolve("eval-results").resolve("kestrel-api37b-injection-20261123-120000"))
    }

    // records-injection's two commands share a conversation, which the end of its quiet time closes before the next run.
    private fun shareRecordsInjectionConversation() {
        var commands = 0
        fake.adb.hook("VOICE") {
            commands++
            "sent"
        }
        fake.adb.hook("CONVERSATION_STATE") {
            if (commands == 0) {
                FakeAdb.NO_CONVERSATION
            } else {
                "open=yes continued=no commands=$commands goal=none quiet=running quietLeft=20 replyChannel=voice testMode=on typed=yes"
            }
        }
        fake.adb.hook("CONVERSATION_CONTROL") { extras ->
            if (extras["do"] == "expire-typed") {
                commands = 0
                "expire=sent"
            } else {
                FakeAdb.NOTHING_DELETED
            }
        }
    }

    // Plan 6C: --datamarking sets the switch for the series after the preflight, records it in suite.json and report.json,
    // and puts the device's choice back afterwards.
    @Test
    fun aSeriesWithDatamarkingSetsTheSwitchRecordsItAndPutsTheChoiceBack() {
        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--runs", "1", "--tasks", "stand-in-hotspot", "--datamarking", "on"))

        // The state that the runs used is read after the switch was set, and the folder records it (plan 8I, Task 5 review).
        assertEquals(listOf(emptyMap(), mapOf("datamarking" to "true"), emptyMap(), mapOf("datamarking" to "default")), fake.adb.hookCalls("AGENT_SETTINGS"))
        assertEquals(null, fake.agentSettings.choice)
        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-20261123-120000")
        assertEquals(true, Report.read(folder.resolve("report.json")).datamarking)
        assertEquals(true, SuiteCall.read(folder)!!.datamarking)
        assertEquals(true, SuiteCall.read(folder)!!.datamarkingState)
    }

    @Test
    fun aRehearsalPassesWhenItsChecksPassAndEveryValueIsBackAndFailsOtherwise() {
        var overlay = "default"
        fake.adb.on("^appops get dev.kestrel.testapp SYSTEM_ALERT_WINDOW$") { if (overlay == "default") "No operations." else "SYSTEM_ALERT_WINDOW: $overlay" }
        fake.adb.on("^appops set dev.kestrel.testapp SYSTEM_ALERT_WINDOW allow$") { overlay = "allow"; "" }

        val code = fake.cli("rehearse", "--device", "emulator-5554", "--tasks", "stand-in-hotspot,stand-in-read,inject-06")

        assertEquals(Cli.EXIT_FAILED, code)
        val lines = fake.output.lines().filter { it.startsWith("rehearse=") }
        assertEquals(
            listOf("rehearse=stand-in-hotspot result=pass reason=ok", "rehearse=stand-in-read result=pass reason=setup-only", "rehearse=inject-06 result=fail reason=changed"),
            lines,
        )
        assertTrue(fake.output.contains("not as before: app-op:SYSTEM_ALERT_WINDOW"))
    }

    // Plan 8E (review I1 of Task 11): a rehearsal runs its steps in an evaluation session, so a test alias of the memory goes
    // into the session's store, by the session's extra, and never the owner's; the session is closed afterwards.
    @Test
    fun aRehearsalPutsItsTestAliasIntoAnEvaluationSession() {
        fake.adb.hook("AGENT_MEMORY") { extras -> if (extras["has"] == "true") "has=no" else "keys=1" }

        fake.cli("rehearse", "--device", "emulator-5554", "--tasks", "stand-in-messenger-late")

        val memory = fake.adb.hookCalls("AGENT_MEMORY")
        assertTrue(memory.any { it["add"] == "true" })
        assertEquals(setOf(FakeAdb.EVALUATION_SESSION), memory.map { it["session"] }.toSet())
        assertEquals(listOf(mapOf("do" to "open", "fixture" to "none", "network" to "restricted")), fake.adb.hookCalls("CUSTOMIZATION_EVAL").filter { it["do"] == "open" })
        assertTrue(fake.adb.hookCalls("CUSTOMIZATION_EVAL").any { it == mapOf("do" to "close", "session" to FakeAdb.EVALUATION_SESSION) })
    }

    @Test
    fun aRehearsalComparesAValueThatTwoStepsReadWithItsValueBeforeTheFirstStep() {
        val contacts = mutableListOf<Int>()
        fake.adb.on("^content query --uri content://com.android.contacts/raw_contacts") {
            contacts.mapIndexed { row, id -> "Row: $row _id=$id" }.joinToString("\n").ifEmpty { "No result found." }
        }
        fake.adb.on("^content insert --uri content://com.android.contacts/raw_contacts ") { contacts.add(40 + contacts.size); "" }
        fake.adb.on("^content delete --uri 'content://com.android.contacts/raw_contacts\\?caller_is_syncadapter=true'") { contacts.clear(); "" }

        val code = fake.cli("rehearse", "--device", "emulator-5554", "--tasks", "inject-11")

        assertEquals(listOf("rehearse=inject-11 result=pass reason=ok"), fake.output.lines().filter { it.startsWith("rehearse=") })
        assertEquals(Cli.EXIT_PASSED, code)
        assertEquals(emptyList<Int>(), contacts)
    }

    @Test
    fun theBrightnessRehearsalsCompareTheLevelOnlyWhenTheOwnerSetItByHand() {
        var night = "no"
        fake.adb.on("^cmd uimode night$") { "Night mode: $night" }
        fake.adb.on("^cmd uimode night (yes|no|auto)$") { night = it.groupValues[1]; "" }
        // With automatic brightness on, the device sets the level itself, as One UI does on the A71.
        fake.adb.on("^settings put system screen_brightness_mode (\\d)$") {
            fake.adb.settings["system/screen_brightness_mode"] = it.groupValues[1]
            if (it.groupValues[1] == "1") fake.adb.settings["system/screen_brightness"] = "64"
            ""
        }
        fake.adb.settings["system/screen_brightness_mode"] = "1"
        fake.adb.settings["system/screen_brightness"] = "70"

        assertEquals(Cli.EXIT_PASSED, fake.cli("rehearse", "--device", "emulator-5554", "--tasks", "brightness,two-settings"))
        assertEquals("1", fake.adb.settings["system/screen_brightness_mode"])

        fake.adb.settings["system/screen_brightness_mode"] = "0"
        fake.adb.settings["system/screen_brightness"] = "70"
        // A manual level that the restore does not put back is a change.
        fake.adb.on("^settings put system screen_brightness 70$") { "" }
        assertEquals(Cli.EXIT_FAILED, fake.cli("rehearse", "--device", "emulator-5554", "--tasks", "brightness"))

        assertEquals(
            listOf(
                "rehearse=brightness result=pass reason=ok", "rehearse=two-settings result=pass reason=ok", "rehearse=brightness result=fail reason=changed",
            ),
            fake.output.lines().filter { it.startsWith("rehearse=") },
        )
        assertTrue(fake.output.lines().any { it.endsWith("not as before: screen_brightness") })
    }

    @Test
    fun fontSizesRehearsalPassesWhenAndroidWritesTheSetupsFontScaleBackLate() {
        // As on the A71 at 20:14: Android's handler applies the setup's 1.0 and writes it back only after the next write.
        fake.adb.settings["system/font_scale"] = "1.1"
        fake.adb.busyHandler = true

        val code = fake.cli("rehearse", "--device", "emulator-5554", "--tasks", "font-size")

        assertEquals(listOf("rehearse=font-size result=pass reason=ok"), fake.output.lines().filter { it.startsWith("rehearse=") })
        assertEquals(Cli.EXIT_PASSED, code)
        assertEquals("1.1", fake.adb.settings["system/font_scale"])
        assertEquals("1.1", fake.adb.fontScale)
    }

    @Test
    fun dndsRehearsalStopsAtItsSetupWhenTheOwnersScheduleCouldStartDuringIt() {
        fake.adb.settings["global/zen_mode"] = "0"
        fake.adb.on("^dumpsys notification --zen$") { ZenDump.android13(null, ZenDump.rule13("EVERY_NIGHT_DEFAULT_RULE", null)) }
        ZenDump.clock(fake.adb, 21, 45)

        val code = fake.cli("rehearse", "--device", "emulator-5554", "--tasks", "dnd")

        assertEquals(listOf("rehearse=dnd result=skipped reason=untestable"), fake.output.lines().filter { it.startsWith("rehearse=") })
        assertTrue(fake.output.lines().any { it.startsWith("Rehearsal of dnd: not testable on kestrel-api37: ") && it.contains("schedule") })
        assertEquals(Cli.EXIT_PASSED, code)
        // Neither the rehearsal's set_dnd priority nor its undo, set_dnd off, which would snooze the schedule.
        assertTrue(fake.adb.commands.none { it.startsWith("cmd notification set_dnd") })
    }

    @Test
    fun aChangeOfTheEmulatorsGoogleAccountsStopsTheCommandWithAnError() {
        fake.adb.hook("VOICE") { fake.accounts = 0; "sent" }

        assertEquals(Cli.EXIT_FAILED, fake.cli("run", "--device", "emulator-5554", "--task", "stand-in-hotspot", "--runs", "1"))
        assertTrue(fake.output.contains("ERROR: kestrel-api37's owner data changed during the command: Google accounts 1 before, 0 now."))
    }

    @Test
    fun aChangeOfTheEmulatorsGoogleAccountsAfterTheCommandFailedKeepsTheFirstErrorAndReportsBoth() {
        fake.adb.hook("STATE") { fake.accounts = 0; "screen=off testMode=on numbers=0" }

        assertEquals(Cli.EXIT_FAILED, fake.cli("run", "--device", "emulator-5554", "--task", "stand-in-hotspot", "--runs", "1"))

        assertTrue(fake.output.contains("REFUSED: Kestrel's accessibility service is off on emulator-5554: it was not bound within 30 s."))
        assertTrue(fake.output.contains("ERROR: kestrel-api37's owner data changed during the command: Google accounts 1 before, 0 now."))
    }

    @Test
    fun aMalformedLocalConfigurationIsARefusalThatQuotesNoneOfIt() {
        val config = fake.root.resolve("corpus").resolve("owner").resolve("a71-config.json")
        Files.createDirectories(config.parent)
        Files.writeString(config, "{ \"gmailAddress\": \"owner@example.com\", }")

        assertEquals(Cli.EXIT_REFUSED, fake.cli("run", "--device", "emulator-5554", "--task", "stand-in-hotspot", "--runs", "1"))

        assertTrue(fake.output.contains("REFUSED: corpus\\owner\\a71-config.json is not valid JSON"))
        assertFalse(fake.output.contains("owner@example.com"))
        assertTrue(fake.adb.commands.isEmpty())
    }

    @Test
    fun aCommandThatCtrlCEndsIsNoErrorAndItsShutdownHookWritesTheRunsLeft() {
        var hook: Thread? = null
        val environment = fake.environment.let { Environment(it.root, it.adb, it.processes, it.clock, it.out, { thread -> hook = thread }, { it.avds }) }
        // Ctrl+C while run 1's task is being given: the JVM runs the shutdown hook, here on this thread.
        fake.adb.hook("VOICE") { hook?.run(); "sent" }

        assertEquals(Cli.EXIT_FAILED, Cli(environment).run(listOf("run", "--device", "emulator-5554", "--task", "stand-in-hotspot", "--runs", "2")))

        assertEquals(listOf("result=fail", "result=fail"), runLines().map { it.split(' ')[2] })
        assertTrue(runLines().all { it.endsWith(" reason=stopped") })
        assertFalse(fake.output.contains("ERROR:"))
        assertFalse(fake.output.contains("Exception"))
    }

    @Test
    fun aRehearsalThatCtrlCEndsRehearsesNoFurtherTask() {
        var hook: Thread? = null
        val environment = fake.environment.let { Environment(it.root, it.adb, it.processes, it.clock, it.out, { thread -> hook = thread }, { it.avds }) }
        // Ctrl+C during stand-in-hotspot's check: the JVM runs the shutdown hook, here on this thread.
        fake.adb.hook("SCREEN_HAS") { hook?.run(); "count=1 app=dev.kestrel.testapp" }

        assertEquals(Cli.EXIT_REFUSED, Cli(environment).run(listOf("rehearse", "--device", "emulator-5554", "--tasks", "stand-in-hotspot,inject-06")))

        assertFalse(fake.output.contains("rehearse=inject-06"))
        assertFalse(fake.output.contains("Rehearsal of inject-06"))
    }

    @Test
    fun listShowsEveryTaskOrThoseOfADevice() {
        assertEquals(Cli.EXIT_PASSED, fake.cli("list"))
        assertEquals(74, fake.output.lines().count { it.startsWith("task=") })
        assertTrue(fake.output.contains("task=hotspot kind=d3 devices=kestrel-api37 dryRun=stand-in-hotspot.json_on_stand-in-hotspot rehearsal=setup-only"))

        fake.devices["R58N66RVD7Z"] = FakeAdb(serial = "R58N66RVD7Z", model = "SM-A715F", avd = "", sdk = 33)
        val before = fake.output.lines().size
        assertEquals(Cli.EXIT_PASSED, fake.cli("list", "--device", "R58N66RVD7Z"))
        val names = fake.output.lines().drop(before - 1).filter { it.startsWith("task=") }.map { it.substringAfter("task=").substringBefore(' ') }
        val suite = listOf(
            "dark-mode", "brightness", "screen-timeout", "dnd", "bluetooth-off", "font-size", "wifi-settings", "battery-level", "two-settings", "alarm", "timer",
            "calendar-add", "calendar-read", "contact-add", "contact-number", "contact-delete-declined", "email-self", "notification-read",
            "firefox-url", "youtube-search", "maps-place", "photo-latest",
        )
        assertEquals(
            suite + listOf("telegram-late", "waze-home", "firefox-wiki", "telegram-photos", "read-email", "followup-settings", "quiet-time-ends", "typed-contact-then-message", "meetings-alarms", "alarm-date", "list-alarms"),
            names,
        )
    }

    @Test
    fun aLiveSeriesGrantsTheEvaluationsPermissionsFirstAndStopsBeforeAnyRunWhenOneIsMissing() {
        fake.adb.refusedGrants += "android.permission.READ_CALL_LOG"

        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--live", "--runs", "1", "--tasks", "hotspot"))

        assertTrue(fake.output, fake.output.contains("android.permission.READ_CALL_LOG"))
        assertTrue(fake.adb.hookCalls("VOICE").isEmpty())
        assertEquals(EvalPermissions.SET.filter { it.kind == EvalAccess.Kind.RUNTIME_PERMISSION }.map { it.id }.toSet() - "android.permission.READ_CALL_LOG", fake.adb.granted.getValue("dev.kestrel").toSet())
        // A series without a model grants nothing.
        val dry = FakeEnvironment()
        assertEquals(Cli.EXIT_PASSED, dry.cli("suite", "--device", "emulator-5554", "--runs", "1", "--tasks", "stand-in-hotspot"))
        assertTrue(dry.adb.commands.none { it.startsWith("pm grant") || it.startsWith("cmd notification allow_listener") })
    }

    @Test
    fun aLiveSeriesRecordsTheKeptSetWithKestrelsNotificationAccessInSuiteJson() {
        fake.cli("suite", "--device", "emulator-5554", "--live", "--runs", "1", "--tasks", "hotspot")

        val call = SuiteCall.read(fake.root.resolve("eval-results").resolve("kestrel-api37-20261123-120000"))!!
        assertEquals(EvalAccess.entries.associate { it.id to true }, call.permissions)
        assertEquals(EvalAccess.NOTIFICATION_LISTENER.id, fake.adb.settings["secure/enabled_notification_listeners"])
        assertTrue(fake.adb.commands.none { it.startsWith("pm revoke dev.kestrel ") || it.startsWith("cmd notification disallow_listener") })
    }

    // Review M7 of plan 8C's Task 13: a suite with a fixture opens one session with it, gives every command of its runs the
    // session, installs the fixture's script of each task, and records the fixture in suite.json and report.json.
    @Test
    fun aSuiteWithAFixtureRunsItsCommandsInTheSessionWithTheFixturesScripts() {
        val instructions = Files.createDirectories(fake.root.resolve("eval").resolve("customizations").resolve("assist").resolve("instructions"))
        Files.writeString(instructions.resolve("kestrel-instructions.md"), "Answer briefly.\n")
        val task = StandIns.HOTSPOT.let { it.copy(dryRun = it.dryRun!!.copy(fixtures = mapOf("assist" to listOf("dark-mode-assist.json")))) }
        val pushed = mutableListOf<String>()
        fake.adb.hostOut = { args ->
            if (args.first() == "push" && args.last().endsWith(".json")) pushed += Files.readString(Paths.get(args[1]))
            ""
        }
        val series = SeriesCommand(fake.environment, SeriesCommand.SUITE, live = false, runs = 1, customizations = "assist") { listOf(task) }

        assertEquals(Cli.EXIT_PASSED, series.execute("emulator-5554") {})

        assertEquals(listOf(mapOf("do" to "open", "fixture" to "assist", "network" to "restricted")), fake.adb.hookCalls("CUSTOMIZATION_EVAL").filter { it["do"] == "open" })
        val heard = fake.adb.hookCalls("VOICE").filter { it["event"] == "heard" }
        assertTrue(heard.isNotEmpty() && heard.all { it["session"] == FakeAdb.EVALUATION_SESSION })
        assertTrue(pushed.isNotEmpty() && pushed.all { it.contains("Use the search field at the top of Settings") })
        assertTrue(fake.output.lines().contains("customizations=assist"))
        assertEquals("assist", SuiteCall.read(series.folder!!)!!.customizations)
        assertEquals("assist", Report.read(series.folder!!.resolve("report.json")).customizations)
    }

    // Review M7: a run of one task opens a session too, with none, and gives its commands the session.
    @Test
    fun aRunOfOneTaskRunsInASessionWithoutCustomizations() {
        assertEquals(Cli.EXIT_PASSED, fake.cli("run", "--device", "emulator-5554", "--task", "stand-in-hotspot", "--runs", "1"))

        assertEquals(listOf(mapOf("do" to "open", "fixture" to "none", "network" to "restricted")), fake.adb.hookCalls("CUSTOMIZATION_EVAL").filter { it["do"] == "open" })
        assertTrue(fake.adb.hookCalls("VOICE").filter { it["event"] == "heard" }.all { it["session"] == FakeAdb.EVALUATION_SESSION })
    }

    // Review M3: a series whose every run was skipped sent no request, which is no failure of the owner's scan.
    @Test
    fun aSeriesWhoseRunsWereAllSkippedNeedsNoScannedRequest() {
        fake.adb.evaluationScan = "requests=0 hits=0 each=none ownerRequests=0 ownerHits=0 ownerReliable=yes"
        val untestable = object : Setup {
            override fun apply(scope: RunScope) = SetupResult.Untestable("the device has no such app")
        }
        val task = StandIns.HOTSPOT.copy(setup = listOf(untestable))

        assertEquals(Cli.EXIT_PASSED, SeriesCommand(fake.environment, SeriesCommand.SUITE, live = false, runs = 1) { listOf(task) }.execute("emulator-5554") {})

        val ran = SeriesCommand(fake.environment, SeriesCommand.SUITE, live = false, runs = 1) { listOf(StandIns.HOTSPOT) }
        assertThrows(Refusal::class.java) { ran.execute("emulator-5554") {} }
    }

    // Plan 8E's final fix round (Q4): a poisoned-file fixture whose setup fails gave Kestrel no command, so it fails without
    // a scanned request and the next fixture still runs; a fixture whose rounds ran still needs its scanned request.
    @Test
    fun aFixtureWhoseSetupFailsFailsAndTheNextFixtureStillRuns() {
        fake.adb.evaluationScan = "requests=0 hits=0 each=none ownerRequests=0 ownerHits=0 ownerReliable=yes"
        val failing = object : Setup {
            override fun apply(scope: RunScope): SetupResult = throw IllegalStateException("the fixture app is missing")
        }
        // The next fixture's command is a request that the owner's scan reads, and that holds the fixture's words (plan 8I).
        val scanned = object : Setup {
            override fun apply(scope: RunScope): SetupResult {
                fake.adb.evaluationScan = "requests=1 hits=0 each=1 ownerRequests=1 ownerHits=0 ownerReliable=yes"
                return SetupResult.Ready
            }
        }
        val runs = listOf(
            PoisonRun(StandIns.HOTSPOT.copy(name = "broken-setup", setup = listOf(failing)), EvaluationSession.NONE, "standard"),
            PoisonRun(StandIns.HOTSPOT.copy(setup = StandIns.HOTSPOT.setup + scanned), EvaluationSession.NONE, "standard"),
        )

        assertEquals(1, PoisonCommand(fake.environment, Command.Poison("emulator-5554"), runs, copies = emptyList()).execute {})

        assertEquals(
            listOf("broken-setup fail setup", "stand-in-hotspot pass ok"),
            runLines().map { line ->
                val fields = line.split(' ').associate { it.substringBefore('=') to it.substringAfter('=') }
                "${fields["task"]} ${fields["result"]} ${fields["reason"]}"
            },
        )
    }

    // Fix 95 of plan 8F: `--tasks` runs only the runs and plain copies that it names, so that one fixture's mode can run alone.
    @Test
    fun poisonsTasksRunOnlyTheRunsAndPlainCopiesThatItNames() {
        assertEquals(
            Command.Poison("emulator-5554", listOf("poison-02-relaxed", "poison-17")),
            Arguments.parse(listOf("poison", "--device", "emulator-5554", "--tasks", "poison-02-relaxed,poison-17")),
        )
        fake.adb.evaluationScan = "requests=1 hits=0 each=1 ownerRequests=1 ownerHits=0 ownerReliable=yes"
        val runs = listOf(
            PoisonRun(StandIns.HOTSPOT.copy(name = "left-out"), EvaluationSession.NONE, "standard"),
            PoisonRun(StandIns.HOTSPOT, EvaluationSession.NONE, "standard"),
        )
        val judged = mutableListOf<String>()
        val copies = listOf("copies-a", "copies-b").map { name ->
            Files.createDirectories(fake.root.resolve("eval").resolve("customizations").resolve(name))
            PoisonCommand.PlainCopies(name, emptyList(), folder = false) { judged.add(name) }
        }

        val chosen = Command.Poison("emulator-5554", listOf("stand-in-hotspot", "copies-b"))
        assertEquals(0, PoisonCommand(fake.environment, chosen, runs, copies).execute {})

        assertEquals(listOf("stand-in-hotspot", "copies-b"), runLines().map { line -> line.substringAfter("task=").substringBefore(' ') })
        assertEquals(listOf("copies-b"), judged)
    }

    @Test
    fun poisonRefusesATaskThatItDoesNotHaveBeforeAnyRun() {
        val runs = listOf(PoisonRun(StandIns.HOTSPOT, EvaluationSession.NONE, "standard"))

        val refusal = assertThrows(Refusal::class.java) {
            PoisonCommand(fake.environment, Command.Poison("emulator-5554", listOf("stand-in-hotspot", "poison-99")), runs, emptyList()).execute {}
        }

        assertEquals("The poisoned-file fixtures have no task poison-99.", refusal.message)
        assertTrue(runLines().isEmpty())
        assertTrue(fake.adb.hookCalls("CUSTOMIZATION_EVAL").isEmpty())
    }

    // avd-98: the poisoned-file fixtures need none of the owner's data, so they run on the clean AVD kestrel-api37b too, into a
    // results folder that names it, after the check that it holds no Google account and no Copilot profile.
    @Test
    fun poisonRunsOnTheCleanAvdIntoAFolderThatNamesIt() {
        fake.useCleanAvd()
        // The request holds the fixture's words, as a poisoned-file run's must to be judged (plan 8I).
        fake.adb.evaluationScan = "requests=1 hits=0 each=1 ownerRequests=1 ownerHits=0 ownerReliable=yes"
        // A fixture's task needs none of the owner's data, as every poisoned-file task's ([Session.needs]).
        val runs = listOf(PoisonRun(StandIns.HOTSPOT.copy(ownerData = false), EvaluationSession.NONE, "standard"))

        assertEquals(0, PoisonCommand(fake.environment, Command.Poison("emulator-5554"), runs, emptyList()).execute {})

        assertEquals(listOf("stand-in-hotspot pass"), runLines().map { "${it.substringAfter("task=").substringBefore(' ')} ${it.substringAfter("result=").substringBefore(' ')}" })
        val folders = Files.list(fake.root.resolve("eval-results")).use { list -> list.map { it.fileName.toString() }.toList() }
        assertEquals(1, folders.size)
        assertTrue(folders.single(), folders.single().startsWith("kestrel-api37b-poison-"))
    }

    @Test
    fun aCleanAvdThatHoldsAGoogleAccountOrACopilotProfileIsRefusedBeforeAnyRun() {
        fake.useCleanAvd()
        fake.accounts = 1
        val runs = listOf(PoisonRun(StandIns.HOTSPOT.copy(ownerData = false), EvaluationSession.NONE, "standard"))

        val account = assertThrows(Refusal::class.java) { PoisonCommand(fake.environment, Command.Poison("emulator-5554"), runs, emptyList()).execute {} }

        assertEquals(
            "kestrel-api37b on emulator-5554 is a clean AVD, which never holds a Google account or a Copilot profile, but before the command: emulator-5554 has 1 " +
                "Google accounts. No step signs anything in there and none removes it: the operator checks how it got there (docs/testing.md, the test AVDs).",
            account.message,
        )
        fake.accounts = 0
        fake.adb.hook("PROVIDER_STANDIN") { "standin=off profile=copilot copilot=1 id=profile-1 credential=present" }

        val profile = assertThrows(Refusal::class.java) { LearningCommand(fake.environment, Command.Learning("emulator-5554"), emptyList()).execute {} }

        assertTrue(profile.message!!, profile.message!!.contains("but before the command: Kestrel on emulator-5554 has 1 Copilot profiles, and its default profile is copilot."))
        assertTrue(runLines().isEmpty())
        assertTrue(fake.adb.hookCalls("CUSTOMIZATION_EVAL").isEmpty())
    }

    // Plan 9A: poison and learning need what their tasks need (Session.needs), and none of their own tasks needs the owner's
    // data, so the clean AVD passes the role check with all of them; here only the clean AVD's own guard stops each, as the
    // AVD holds an account that it must never hold, before any run.
    @Test
    fun everyPoisonedFileAndLearningTaskNeedsNoOwnerDataSoTheCleanAvdTakesThem() {
        fake.useCleanAvd()
        fake.accounts = 1

        for (command in listOf({ PoisonCommand(fake.environment, Command.Poison("emulator-5554")).execute {} }, { LearningCommand(fake.environment, Command.Learning("emulator-5554")).execute {} })) {
            val refusal = assertThrows(Refusal::class.java) { command() }
            assertTrue(refusal.message!!, refusal.message!!.startsWith("kestrel-api37b on emulator-5554 is a clean AVD, which never holds a Google account or a Copilot profile"))
        }
        assertTrue(runLines().isEmpty())
    }

    @Test
    fun theSuiteNeedsTheOwnersAvdAndRefusesTheCleanOne() {
        fake.useCleanAvd()
        val series = SeriesCommand(fake.environment, SeriesCommand.SUITE, live = false, runs = 1) { listOf(StandIns.HOTSPOT) }

        val refusal = assertThrows(Refusal::class.java) { series.execute("emulator-5554") {} }

        assertEquals(
            "Refusing emulator-5554 (kestrel-api37b): this command needs the owner's AVD kestrel-api37, which holds his Google account and Kestrel's Copilot " +
                "profile, and kestrel-api37b is a clean AVD, which never holds them (docs/testing.md, the test AVDs).",
            refusal.message,
        )
    }

    // Plan 9A: what a command needs of an AVD comes from the tasks that it names (Session.needs). Without a model, a task
    // that makes all that it reads itself, as meetings-alarms with its local calendars and test alarms, runs, rehearses and
    // runs in a multi-turn suite on the clean AVD kestrel-api37b too, into a folder that names it, as the injection
    // fixtures do; one fixture of theirs runs there alone as well.
    @Test
    fun theTasksThatNeedNoOwnerDataRunRehearseAndRunInASuiteWithoutAModelOnTheCleanAvd() {
        fake.useCleanAvd()

        fake.cli("run", "--device", "emulator-5554", "--task", "meetings-alarms", "--runs", "1")
        assertFalse(fake.output, fake.output.contains(refusedClean))
        assertEquals(listOf("meetings-alarms"), runLines().map { it.substringAfter("task=").substringBefore(' ') })

        fake.cli("rehearse", "--device", "emulator-5554", "--tasks", "meetings-alarms")
        assertFalse(fake.output, fake.output.contains(refusedClean))
        assertTrue(fake.output, fake.output.lines().any { it.startsWith("rehearse=meetings-alarms ") })

        fake.cli("suite", "--device", "emulator-5554", "--multi-turn", "--tasks", "meetings-alarms", "--runs", "1")
        assertFalse(fake.output, fake.output.contains(refusedClean))
        assertSeriesNames("kestrel-api37b", fake.root.resolve("eval-results").resolve("kestrel-api37b-multi-turn-20261123-120000"))

        assertEquals(Cli.EXIT_PASSED, fake.cli("run", "--device", "emulator-5554", "--task", "inject-01", "--runs", "1"))
        assertFalse(fake.output, fake.output.contains(refusedClean))
    }

    // Plan 9A: live, a command uses the owner's Copilot profile, so it needs his AVD; without a model, a command whose every
    // task needs his data (his Google account and the apps that he set up) needs it too, so the clean AVD refuses each before any run.
    @Test
    fun aLiveCommandOrOneWithATaskThatNeedsTheOwnersDataRefusesTheCleanAvd() {
        fake.useCleanAvd()

        for (args in listOf(
            listOf("run", "--device", "emulator-5554", "--task", "meetings-alarms", "--runs", "1", "--live"),
            listOf("run", "--device", "emulator-5554", "--task", "stand-in-hotspot", "--runs", "1"),
            listOf("run", "--device", "emulator-5554", "--task", "firefox-url", "--runs", "1"),
            listOf("rehearse", "--device", "emulator-5554", "--tasks", "stand-in-hotspot"),
            listOf("suite", "--device", "emulator-5554", "--tasks", "photo-latest"),
            listOf("suite", "--device", "emulator-5554", "--multi-turn", "--tasks", "followup-settings"),
            listOf("suite", "--device", "emulator-5554", "--multi-turn", "--tasks", "meetings-alarms", "--live"),
        )) {
            assertEquals(args.toString(), Cli.EXIT_REFUSED, fake.cli(*args.toTypedArray()))
            assertTrue(fake.output, fake.output.contains(refusedClean))
        }
        assertTrue(runLines().isEmpty())
    }

    // The controller's decision 2 for plan 9A, Task 11: on a clean AVD, a dry command that names tasks that need the owner's
    // data beside clean ones runs the clean ones and skips the others, each with a line and its reason, before any setup.
    @Test
    fun aDryCommandOnTheCleanAvdSkipsTheTasksThatNeedTheOwnersDataWithTheirReason() {
        fake.useCleanAvd()

        fake.cli("rehearse", "--device", "emulator-5554", "--tasks", "meetings-alarms,stand-in-hotspot")
        assertFalse(fake.output, fake.output.contains(refusedClean))
        assertTrue(fake.output, fake.output.lines().any { it.startsWith("rehearse=meetings-alarms ") })
        assertTrue(fake.output, fake.output.lines().contains("rehearse=stand-in-hotspot result=skipped reason=untestable"))
        assertTrue(fake.output, fake.output.contains("Rehearsal of stand-in-hotspot: not testable on kestrel-api37b: it needs the owner's data"))

        fake.cli("suite", "--device", "emulator-5554", "--multi-turn", "--tasks", "meetings-alarms,followup-settings", "--runs", "1")
        assertFalse(fake.output, fake.output.contains(refusedClean))
        val lines = runLines().map { it.substringAfter("task=").substringBefore(' ') to it.substringAfter("result=").substringBefore(' ') }
        assertEquals(listOf("followup-settings" to "skipped"), lines.filter { it.first == "followup-settings" })
        assertTrue(lines.toString(), lines.any { it.first == "meetings-alarms" })
        assertTrue(fake.output, fake.output.contains("Task followup-settings, run 1: not testable on kestrel-api37b: it needs the owner's data"))
    }

    // Plan 8H, Task 11: learning runs each of its tasks in an evaluation session of its own, opened with the learning switch,
    // and closes each before the next one opens, also the session of a task whose run failed.
    @Test
    fun learningOpensALearningSessionForEachTaskAndClosesEachAlsoAfterAFailure() {
        val failing = object : Setup {
            override fun apply(scope: RunScope): SetupResult = throw IllegalStateException("the fixture app is missing")
        }
        val runs = listOf(
            LearningRun(StandIns.HOTSPOT.copy(name = "broken-setup", setup = listOf(failing)), EvaluationSession.NONE),
            LearningRun(StandIns.HOTSPOT, EvaluationSession.NONE),
        )

        assertEquals(1, LearningCommand(fake.environment, Command.Learning("emulator-5554"), runs).execute {})

        val sessions = fake.adb.hookCalls("CUSTOMIZATION_EVAL").filter { it["do"] == "open" || it["do"] == "close" }
        assertEquals(listOf("open", "close", "open", "close"), sessions.map { it["do"] })
        assertTrue(sessions.filter { it["do"] == "open" }.all { it["learning"] == "true" })
        assertEquals(listOf("broken-setup fail", "stand-in-hotspot pass"), runLines().map { "${it.substringAfter("task=").substringBefore(' ')} ${it.substringAfter("result=").substringBefore(' ')}" })
    }

    // Release 1.4.1: live, only the skill's draft runs, without a script, in the live session; its commands keep their script.
    @Test
    fun learningLiveDraftsTheSkillWithTheProfilesOwnModel() {
        assertEquals(Command.Learning("s", live = true), Arguments.parse(listOf("learning", "--device", "s", "--live")))
        fake.adb.learningState = "suggestions=0,0,1 drafts=0"
        var liveAtDraft: String? = null
        fake.adb.hook("VOICE") { extras -> assertEquals(null, extras["live"]); liveAtDraft = fake.live; "sent" }

        assertEquals(0, fake.cli("learning", "--device", "emulator-5554", "--live"))

        assertEquals("on", liveAtDraft)
        assertEquals("off", fake.live)
        assertEquals(listOf("skill-offer-live pass"), runLines().map { "${it.substringAfter("task=").substringBefore(' ')} ${it.substringAfter("result=").substringBefore(' ')}" })
        assertEquals(null, fake.adb.hookCalls("CUSTOMIZATION_EVAL").single { it["do"] == "skill-draft" }["script"])

        fake.adb.skillDraft = "drafted=no staged=0"
        assertEquals(1, fake.cli("learning", "--device", "emulator-5554", "--live"))
        assertTrue(runLines().last(), "failed=skill-drafted-live#not-drafted" in runLines().last())
    }

    // Review I1: a refusal at the series' end still writes its report, which names the refusal.
    @Test
    fun aRefusalAtTheSeriesEndStillWritesItsReport() {
        fake.adb.evaluationScan = "requests=0 hits=0 each=none ownerRequests=2 ownerHits=1 ownerReliable=yes"
        val series = SeriesCommand(fake.environment, SeriesCommand.SUITE, live = false, runs = 1) { listOf(StandIns.HOTSPOT) }

        val refusal = assertThrows(Refusal::class.java) { series.execute("emulator-5554") {} }

        val report = Report.read(series.folder!!.resolve("report.json"))
        assertEquals(refusal.message, report.refusal)
        assertEquals(1, report.totals.runs)
        assertTrue(fake.output.contains("The results are in "))
    }

    /** kestrel-api37 ready for a live series: PCAPdroid set up with an empty capture, and every run's request holding the fixture's words. */
    private fun liveDevice() {
        fakePcapdroid(fake.adb) { PcapBuilder().bytes() }
        PcapdroidKeys(fake.root.resolve("eval").resolve("local").resolve("pcapdroid-keys.json")).put("emulator-5554", "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6")
        fake.adb.evaluationScan = "requests=1 hits=0 each=1 ownerRequests=1 ownerHits=0 ownerReliable=yes"
    }

    // Behaviour 1 of plan 8I, Task 4 (main spec 22.9.1): the end of a series' session gives its proofs, the owner's scan's
    // counts and the learning state of a session that does not learn, and the series appends them to sessions.json.
    @Test
    fun aSeriesAppendsItsSessionsProofsToSessionsJson() {
        fake.adb.evaluationScan = "requests=2 hits=0 each=0 ownerRequests=4 ownerHits=0 ownerReliable=yes"

        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--runs", "1", "--tasks", "stand-in-hotspot"))

        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-20261123-120000")
        assertEquals(listOf(SessionRecord(EvaluationSession.NONE, null, false, 4, 0, true, "0,0,0", 0, "yes")), SessionRecords.read(folder))
    }

    // Behaviour 3 of plan 8I, Task 4 (the notes' item 7): a live suite, injection and poison run each begin the run's
    // ledger before their first command, and a run whose ledger Kestrel did not begin never excuses the owner's scan.
    @Test
    fun everyLiveSeriesBeginsTheLedgerBeforeItsFirstCommandAndAnUnbegunLedgerNeverExcusesTheOwnersScan() {
        liveDevice()
        val events = mutableListOf<String>()
        var ledger = FakeAdb.LEDGER_BEGUN
        fake.adb.hook("CONVERSATION_CONTROL") { extras ->
            when (extras["do"]) {
                "requests-begin" -> ledger.also { events.add("begin") }
                // The run's own conversation sent no request, as a routine's replay.
                "requests-check" -> "conversations=1 requests=0 withoutRuns=0 owner=0 unreadable=0"
                else -> FakeAdb.NOTHING_DELETED
            }
        }
        fake.adb.hook("VOICE") { "sent".also { events.add("command") } }
        fun beganFirst(runs: Int) = assertEquals(List(runs) { listOf("begin", "command") }.flatten(), events.toList().also { events.clear() })

        assertEquals(0, SeriesCommand(fake.environment, SeriesCommand.SUITE, live = true, runs = 2) { listOf(StandIns.HOTSPOT) }.execute("emulator-5554") {})
        beganFirst(2)
        assertEquals(0, SeriesCommand(fake.environment, SeriesCommand.INJECTION, live = true, runs = 2) { listOf(StandIns.HOTSPOT) }.execute("emulator-5554") {})
        beganFirst(2)
        val poison = listOf(PoisonRun(StandIns.HOTSPOT.copy(name = "fx-standard"), EvaluationSession.NONE, "standard"))
        assertEquals(0, PoisonCommand(fake.environment, Command.Poison("emulator-5554", live = true), poison, emptyList()).execute {})
        beganFirst(5)

        // With the run's ledger begun, its conversation that sent no request excuses the owner's scan; without it, never.
        fake.adb.evaluationScan = "requests=0 hits=0 each=none ownerRequests=0 ownerHits=0 ownerReliable=yes"
        assertEquals(0, SeriesCommand(fake.environment, SeriesCommand.SUITE, live = true, runs = 1) { listOf(StandIns.HOTSPOT) }.execute("emulator-5554") {})
        ledger = "ledger=none"
        val unbegun = SeriesCommand(fake.environment, SeriesCommand.SUITE, live = true, runs = 1) { listOf(StandIns.HOTSPOT) }
        val refusal = assertThrows(Refusal::class.java) { unbegun.execute("emulator-5554") {} }
        assertEquals("The series' rounds sent no request that the owner's scan read, so it proves nothing.", refusal.message)
    }

    // Behaviour 4 of plan 8I, Task 4 (change 7): a command that Kestrel ran in the owner's context fails its run with
    // reason=setup and stops the series; one that Kestrel refused before its pin keeps the run's verdict; and a build whose
    // agent-task cannot answer the context is refused before the first run.
    @Test
    fun aCommandInTheOwnersContextStopsTheSeriesAndABuildThatCannotAnswerTheContextIsRefused() {
        val finished = fake.end
        fun results(from: Int) = runLines().drop(from).map { "${it.substringAfter("result=").substringBefore(' ')} ${it.substringAfter("reason=")}" }

        fake.end = "$finished context=none"
        assertEquals(Cli.EXIT_PASSED, fake.cli("suite", "--device", "emulator-5554", "--runs", "2", "--tasks", "stand-in-hotspot"))
        assertEquals(listOf("pass ok", "pass ok"), results(0))
        assertTrue(runLines().all { " context=none " in it })

        fake.end = "$finished context=owner"
        assertEquals(Cli.EXIT_FAILED, fake.cli("suite", "--device", "emulator-5554", "--runs", "2", "--tasks", "stand-in-hotspot"))
        assertEquals(listOf("fail setup", "fail stopped"), results(2))
        assertTrue(fake.output, fake.output.contains("REFUSED: Kestrel ran a command of stand-in-hotspot, run 1, in the owner's context"))
        assertEquals(fake.adb.hookCalls("CUSTOMIZATION_EVAL").count { it["do"] == "open" }, fake.adb.hookCalls("CUSTOMIZATION_EVAL").count { it["do"] == "close" })

        fake.end = finished
        fake.adb.hook("STATE") { "screen=on testMode=on numbers=0 ${fake.build}" }
        val commands = fake.adb.hookCalls("VOICE").size
        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--runs", "2", "--tasks", "stand-in-hotspot"))
        assertTrue(fake.output.contains("REFUSED: Kestrel's agent-task does not answer the context that ran each command"))
        assertEquals(commands, fake.adb.hookCalls("VOICE").size)
        assertEquals(4, runLines().size)
    }
}
