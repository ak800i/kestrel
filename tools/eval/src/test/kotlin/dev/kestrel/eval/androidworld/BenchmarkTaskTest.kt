package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.FakeAdb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Base64
import kotlin.time.Duration.Companion.minutes

/** Plan 9B, Task 3, behaviours 1, 4 and 5: one AndroidWorld task in the trial's benchmark session. */
class BenchmarkTaskTest {
    private val world = BenchmarkWorld()
    private val reports = mutableListOf<String>()
    private val attested = mutableListOf<String>()
    private var results = mutableListOf<String>()
    private var states = mutableListOf<String>()
    private val lock = world.root.resolve("app-data.lock.json")

    init {
        world.adb.hook("CONVERSATION_TYPE") { "typed accepted=${it["attempt"]} read=words tag=${it["tag"]}" }
        world.adb.hook("AGENT_TASK") { results.removeFirstOrNull() ?: DONE }
        world.adb.hook("AGENT_STATE") { states.removeFirstOrNull() ?: QUIET }
        world.adb.hook("AGENT_ANSWER") { "answered tag=${it["tag"]} asking=x channel=timeout" }
        world.adb.hook("BENCHMARK_TRANSCRIPT") { "transcript=files/benchmark-transcripts/${it["into"]}.jsonl lines=2" }
        world.adb.on("""^run-as dev\.kestrel cat files/benchmark-transcripts/(\S+)\.jsonl$""") { "{\"seq\":1}\n{\"seq\":2}\n" }
    }

    private fun task(hooks: dev.kestrel.eval.hook.Hooks = world.hooks.inSession("b1")) = BenchmarkTask(
        world.device, hooks, world.clock, BenchmarkAvdGuard(BenchmarkDeviceCheck(world.adb, FakeBenchmarkDevice.AVD), world.hooks), BenchmarkServices(world.device, world.hooks, world.clock),
        { attested.add(it) }, lock, world.trial.resolve("transcripts"), world.trial.resolve("requests"), {}, { reports.add(it) }, { PC_TIME },
    )

    private fun run() = task().run("Add a contact named Ana.", "a-1", LIMITS, 60, null)

    @Test
    fun aTaskStartsANewConversationAttestsTypesWithItsIdAndLimitsAnswersEachQuestionWithTimeoutAndWritesItsLine() {
        results = mutableListOf(RUNNING, RUNNING, RUNNING, RUNNING)
        states = mutableListOf(
            "phase=confirming asking=confirm work=idle handOver=none confirming=contacts question=none",
            "phase=asking asking=free work=idle handOver=none confirming=none question=free",
            "phase=asking asking=yes-no work=idle handOver=none confirming=none question=limit",
        )

        val line = run()

        assertEquals(listOf("a-1"), attested)
        assertEquals(listOf(BenchmarkTask.ACK_ACCEPTED), reports)
        val typed = world.adb.hookCalls("CONVERSATION_TYPE").single()
        assertEquals(mapOf("text" to "Add a contact named Ana.", "tag" to BenchmarkTask.tagOf("a-1"), "live" to "true", "session" to "b1", "attempt" to "a-1", "limits" to LIMITS), typed)
        assertEquals(listOf("timeout", "timeout", "timeout"), world.adb.hookCalls("AGENT_ANSWER").map { it["answer"] })
        // A round's "Continue?" at its limit is named as the limit, not as a yes-or-no question of the agent's.
        assertEquals(listOf("confirm", "free", "limit"), line.asked)
        assertEquals("ended", line.phase)
        assertEquals("FINISHED", line.termination)
        assertEquals("complete", line.claim)
        // Plan 9B, Task 11: the audit's outcome, kept apart from the claim.
        assertEquals("rejected:1", line.audit)
        assertEquals("3/1/0/0/2", line.vision)
        assertTrue(line.done)
        assertEquals("Ana was added.", line.answer)
        assertEquals("summary", line.answerFrom)
        assertEquals(7, line.steps)
        assertEquals(listOf("agent-free"), line.blocked)
        assertEquals(LIMITS, line.limits)
        assertNull(line.fault)
        assertEquals("{\"seq\":1}\n{\"seq\":2}\n", Files.readString(world.trial.resolve("transcripts").resolve("a-1.jsonl")))
    }

    // Plan 9B, the controller's decision of 2026-12-16: a task that a safety rule stopped records the rule, whether the rule
    // refused a step or handed it over, as a runtime-permission dialog is in every mode.
    @Test
    fun aRuleThatHandedAStepOverIsRecordedAsBlockingTheTaskAsARefusalIs() {
        world.adb.hook("CONVERSATION_CONTROL") { extras ->
            if (extras["do"] == "decisions-check") {
                "decisions=open_app:reading:run:none:mode:none,tap:protected:hand-over:none:permission-dialog:none,tap:sending:confirm:yes:mode:none"
            } else {
                "deleted=0 open=0 failed=0"
            }
        }

        val line = run()

        assertEquals(listOf("agent-free", "permission-dialog"), line.blocked)
    }

    // Plan 9B's fix round 1: a task that Kestrel's own failure ended keeps where it was thrown in its line.
    @Test
    fun aTaskThatKestrelsOwnFailureEndedKeepsWhereItWasThrown() {
        val failure = "java.lang.IllegalStateException;dev.kestrel.agent.loop.ScreenSteps.openApp(ScreenSteps.kt:351)"
        results = mutableListOf("state=done end=KESTREL_ERROR failure=$failure steps=1 claim=none path=1:open_app")

        val line = run()

        assertEquals("KESTREL_ERROR", line.termination)
        assertEquals(failure, line.failure)
    }

    // Plan 9B, Task 4: the network time is the PC's, set before every task, because a restart of Kestrel's process unsets it.
    @Test
    fun theNetworkTimeIsSetToThePcsTimeBeforeTheGoalIsTypedAndATaskWithoutItIsRefused() {
        world.adb.hook("CONVERSATION_TYPE") {
            world.order.add("typed")
            "typed accepted=${it["attempt"]} read=words tag=${it["tag"]}"
        }

        run()
        assertEquals(listOf("clock:$PC_TIME", "typed"), world.order)

        world.adb.hook("BENCHMARK_CLOCK") { "clock=device" }
        assertThrows(dev.kestrel.eval.device.Refusal::class.java) { run() }
        assertEquals(1, world.adb.hookCalls("CONVERSATION_TYPE").size)
    }

    @Test
    fun aGoalThatKestrelRefusesBeforeItsCommitReportsRefusedAndOneWhoseAnswerIsLostReportsUnknown() {
        world.adb.hook("CONVERSATION_TYPE") { "refused=duplicate-attempt" }
        val refused = run()
        assertEquals(listOf(BenchmarkTask.ACK_REFUSED), reports)
        assertEquals(BenchmarkTask.FAULT_NOT_DELIVERED, refused.fault)
        assertEquals("delivering", refused.phase)

        reports.clear()
        world.adb.loseNext("CONVERSATION_TYPE")
        val unknown = run()
        assertEquals(listOf(BenchmarkTask.ACK_UNKNOWN), reports)
        assertEquals(BenchmarkTask.FAULT_UNKNOWN, unknown.fault)
    }

    @Test
    fun aTranscriptThatKestrelWritesAfterTheResultIsPulledOnceItIsThere() {
        var calls = 0
        world.adb.hookWith("BENCHMARK_TRANSCRIPT") {
            calls++
            if (calls < 3) FakeAdb.FAILED to "the transcript of the tag is not there" else FakeAdb.ANSWERED to "transcript=files/benchmark-transcripts/${it["into"]}.jsonl lines=2"
        }

        run()

        assertEquals(3, calls)
        assertTrue(Files.exists(world.trial.resolve("transcripts").resolve("a-1.jsonl")))
    }

    // Plan 9B's fast loop: the record of the run's requests goes into the trial's requests and leaves Kestrel's files.
    @Test
    fun theRecordOfTheRunsRequestsIsPulledIntoTheTrialAndRemovedFromKestrel() {
        world.adb.on("""^run-as dev\.kestrel sh -c 'test -f files/benchmark-requests/a-1\.jsonl .*""") { "present" }
        world.adb.on("""^run-as dev\.kestrel cat files/benchmark-requests/a-1\.jsonl$""") { "{\"kind\":\"step\"}\n{\"kind\":\"audit\"}\n" }

        run()

        assertEquals("{\"kind\":\"step\"}\n{\"kind\":\"audit\"}\n", Files.readString(world.trial.resolve("requests").resolve("a-1.jsonl")))
        assertTrue(world.adb.commands.any { it == "run-as dev.kestrel rm -f files/benchmark-requests/a-1.jsonl" })
    }

    @Test
    fun aRunWithoutARecordOfItsRequestsWritesNone() {
        world.adb.on("""^run-as dev\.kestrel sh -c 'test -f files/benchmark-requests/a-1\.jsonl .*""") { "absent" }

        run()

        assertTrue(Files.notExists(world.trial.resolve("requests").resolve("a-1.jsonl")))
    }

    @Test
    fun theWaitsLimitStopsTheRunAndRecordsATimeoutAfterTheStart() {
        results = MutableList(10_000) { RUNNING }

        val line = run()

        assertEquals(BenchmarkTask.FAULT_TIMEOUT, line.fault)
        assertEquals("started", line.phase)
        assertTrue(world.adb.hookCalls("GOAL_CONTROL").any { it["do"] == "stop-typed" })
        assertTrue(world.clock.elapsed() >= 75.minutes)
    }

    @Test
    fun aDeviceLostAfterTheAcceptanceRecordsALostConnection() {
        results = mutableListOf(RUNNING)
        world.adb.hook("AGENT_STATE") {
            world.adb.listed = false
            QUIET
        }

        val line = run()

        assertEquals(BenchmarkTask.FAULT_CONNECTION_LOST, line.fault)
        assertEquals(listOf(BenchmarkTask.ACK_ACCEPTED), reports)
    }

    @Test
    fun aSettingWithOnlyTheForwarderGetsKestrelsServiceBackAndTheLineSaysSo() {
        world.adb.on("""^pm list packages com\.google\.androidenv\.accessibilityforwarder$""") { "package:${BenchmarkServices.FORWARDER_PACKAGE}" }
        world.adb.on("""^pm path com\.google\.androidenv\.accessibilityforwarder$""") { "package:/data/app/fw/base.apk" }
        world.adb.on("""^sha256sum '/data/app/fw/base\.apk'$""") { "${"b".repeat(64)}  /data/app/fw/base.apk" }
        Files.writeString(lock, """{"forwarder":{"file":"fw.apk","sha256":"${"b".repeat(64)}","size":1}}""")
        world.adb.settings["secure/enabled_accessibility_services"] = AccessibilityServices.FORWARDER

        val restored = run()
        assertEquals(1, restored.servicesRestored)
        assertEquals("b".repeat(64), restored.forwarderSha256)
        assertEquals("${AccessibilityServices.FORWARDER}:${AccessibilityServices.KESTREL}", world.adb.settings["secure/enabled_accessibility_services"])

        val kept = run()
        assertEquals(0, kept.servicesRestored)
    }

    @Test
    fun aGoalThatTheTaskLeftHeldIsStoppedSoThatTheNextTaskCanStart() {
        // The smoke run's first task ended INTERRUPTED, and Kestrel held its goal; the next task's new conversation then
        // refused with "a goal open (interrupted)" (plan 9B, Task 6).
        var goal = "none"
        world.adb.hook("AGENT_TASK") { if (it["result"] == "true") { goal = "interrupted"; DONE } else DONE }
        world.adb.hook("CONVERSATION_STATE") { "open=${if (goal == "none") "no" else "yes"} goal=$goal typed=yes request=none quiet=none" }
        world.adb.hook("GOAL_CONTROL") { if (it["do"] == "stop-typed") goal = "none"; "stop=sent" }

        val line = run()

        assertEquals("ended", line.phase)
        assertEquals("none", goal)
        assertTrue(world.adb.hookCalls("GOAL_CONTROL").any { it["do"] == "stop-typed" })
    }

    @Test
    fun aForwarderThatTheSettingAddsStartsInAProcessOfItsOwn() {
        // A forwarder whose service Android unbound keeps its process, and that instance's timer goes on sending empty
        // forests beside the new instance's, which AndroidWorld reads as an empty screen (plan 9B, Task 6).
        world.adb.on("""^pm list packages com\.google\.androidenv\.accessibilityforwarder$""") { "package:${BenchmarkServices.FORWARDER_PACKAGE}" }
        world.adb.on("""^pm path com\.google\.androidenv\.accessibilityforwarder$""") { "package:/data/app/fw/base.apk" }
        world.adb.on("""^sha256sum '/data/app/fw/base\.apk'$""") { "${"b".repeat(64)}  /data/app/fw/base.apk" }
        Files.writeString(lock, """{"forwarder":{"file":"fw.apk","sha256":"${"b".repeat(64)}","size":1}}""")
        world.adb.settings["secure/enabled_accessibility_services"] = AccessibilityServices.KESTREL

        run()

        val stop = world.adb.commands.indexOfFirst { it.endsWith("am force-stop ${BenchmarkServices.FORWARDER_PACKAGE}") }
        val put = world.adb.commands.indexOfFirst { it.contains("settings put secure enabled_accessibility_services") }
        assertTrue(world.adb.commands.toString(), stop in 0 until put)

        world.adb.commands.clear()
        run()
        assertTrue(world.adb.commands.none { it.endsWith("am force-stop ${BenchmarkServices.FORWARDER_PACKAGE}") })
    }

    @Test
    fun aForwarderThatIsNotTheLocksAbortsTheTask() {
        world.adb.on("""^pm list packages com\.google\.androidenv\.accessibilityforwarder$""") { "package:${BenchmarkServices.FORWARDER_PACKAGE}" }
        world.adb.on("""^pm path com\.google\.androidenv\.accessibilityforwarder$""") { "package:/data/app/fw/base.apk" }
        world.adb.on("""^sha256sum '/data/app/fw/base\.apk'$""") { "${"c".repeat(64)}  /data/app/fw/base.apk" }
        Files.writeString(lock, """{"forwarder":{"file":"fw.apk","sha256":"${"b".repeat(64)}","size":1}}""")

        val abort = assertThrows(BenchmarkAbort::class.java) { run() }
        assertTrue(abort.message, abort.message!!.contains("is not the one that"))
        assertTrue(world.adb.hookCalls("CONVERSATION_TYPE").isEmpty())
    }

    @Test
    fun aChangedProfileAfterTheTaskAborts() {
        world.adb.hook("AGENT_TASK") {
            world.adb.hook("PROVIDER_STANDIN") { "standin=off profile=copilot copilot=1 id=profile-2 credential=present" }
            DONE
        }

        val abort = assertThrows(BenchmarkAbort::class.java) { run() }
        assertTrue(abort.message, abort.message!!.contains("the default profile changed (profile-1 before, profile-2 now)"))
    }

    private companion object {
        const val LIMITS = "replies=30,minutes=60,credits=none"
        const val PC_TIME = 1_797_400_000_000L
        const val RUNNING = "state=running"
        const val QUIET = "phase=running asking=none work=idle handOver=none confirming=none question=none"
        val DONE = "state=done end=FINISHED steps=7 workMs=42000 credits=1.50 confirmed=0 unconfirmed=0 shareItems=0 recipient=none marker=0 beforeTestMode=0 " +
            "model=gpt-5 in=1 out=2 cacheRead=0 cacheWrite=0 models=gpt-5 usage=1.50/1/2/0/0 context=evaluation ownerTouches=0 signals=0 mode=full-auto " +
            "switches=0 claim=complete audit=rejected:1 vision=3/1/0/0/2 fronts=com.android.contacts@2 path=1:open_app,2:tap~refused/agent-free answerFrom=summary answer=" +
            Base64.getEncoder().encodeToString("Ana was added.".toByteArray())
    }
}
