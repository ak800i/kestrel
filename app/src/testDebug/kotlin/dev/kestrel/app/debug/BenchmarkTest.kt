package dev.kestrel.app.debug

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.goal.CreditLimit
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.observe.ObservationTable
import dev.kestrel.agent.replay.JudgeInputs
import dev.kestrel.agent.replay.RequestRecord
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.customization.ScreenshotScope
import dev.kestrel.app.customization.TestModeOverride
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ReasoningState
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.EmergencyNumbers
import dev.kestrel.safety.TaskSafety
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/** Plan 9B, Task 2: the benchmark sessions' rules of a debug build, as pure functions and values. */
class BenchmarkTest {
    private var bootId: String? = "boot-1"
    private var uptime = 1_000_000L
    private val attestation = BenchmarkAttestation({ bootId }, { uptime })

    @Test
    fun automaticLearningIsAnAttestedBenchmarkOverrideOnly() {
        assertThrows(HookError::class.java) { CustomizationHookAnswers.overrides(null, null, routeLearning = "auto") }
        val overrides = CustomizationHookAnswers.overrides(null, null, benchmark = true, routeLearning = "auto")
        assertTrue(CustomizationHookAnswers.overridesText(overrides).endsWith(",routeLearning:auto"))
    }

    @Test
    fun theBenchmarkDevicesAreTheRegistrysBenchmarkAvdsAndEmulators() {
        val registry = Json.parseToJsonElement(File("../scripts/lib/test-avds.json").readText()).jsonObject
        val benchmarks = registry["avds"]!!.jsonArray.map { it.jsonObject }.filter { it["role"]!!.jsonPrimitive.content == "benchmark" }
        assertEquals(benchmarks.map { it["name"]!!.jsonPrimitive.content }.toSet(), BenchmarkDevice.AVDS)

        assertNull(BenchmarkDevice.refusal("kestrel-aw", "ranchu"))
        assertNull(BenchmarkDevice.refusal("kestrel-aw3", "ranchu"))
        assertEquals("this device is not a benchmark AVD (kestrel-aw, kestrel-aw2, kestrel-aw3)", BenchmarkDevice.refusal("kestrel-api37", "ranchu"))
        assertEquals("this device is not a benchmark AVD (kestrel-aw, kestrel-aw2, kestrel-aw3)", BenchmarkDevice.refusal(null, "ranchu"))
        assertEquals("this device is no emulator", BenchmarkDevice.refusal("kestrel-aw2", "qcom"))
    }

    // Plan 9B, Task 4: the benchmark clock is kestrel-aw's only, set from the PC's time and carried by the elapsed real time.
    @Test
    fun theBenchmarkClockIsRefusedOffKestrelAwSetsClearsAndIgnoresAJumpOfTheDevicesDate() {
        var elapsed = 5_000L
        var device = 1_697_384_040_000L
        var refusal: String? = "this device is not the benchmark AVD kestrel-aw"
        val clock = BenchmarkClock({ elapsed }, { device }, { refusal })
        assertThrows(HookError::class.java) { clock.hook(utc = 1_800_000_000_000L, clear = false) }
        assertTrue(clock.isDeviceClock)

        refusal = null
        assertEquals("clock=device", clock.hook(utc = null, clear = false))
        assertEquals("clock=set skewMs=${device - 1_800_000_000_000L}", clock.hook(utc = 1_800_000_000_000L, clear = false))
        assertFalse(clock.isDeviceClock)
        elapsed += 60_000
        device = 1_697_000_000_000L
        assertEquals(1_800_000_060_000L, clock.nowMillis())

        assertEquals("clock=device", clock.hook(utc = null, clear = true))
        assertTrue(clock.isDeviceClock)
        assertEquals(device, clock.nowMillis())
        assertThrows(HookError::class.java) { clock.hook(utc = 1L, clear = true) }
    }

    @Test
    fun anAttestationIsKeptOnlyWhenItIsOfThisBootFreshAndPassed() {
        fun refused(block: () -> Unit) = assertThrows(HookError::class.java) { block() }
        refused { attestation.attest(SESSION, "a1", "boot-1", uptime, "fail") }
        refused { attestation.attest(SESSION, "a1", "boot-2", uptime, "pass") }
        refused { attestation.attest(SESSION, "a1", "boot-1", uptime - 120_001, "pass") }
        refused { attestation.attest(SESSION, "a1", "boot-1", uptime + 120_001, "pass") }
        refused { attestation.attest(SESSION, "a1", "boot-1", null, "pass") }
        refused { attestation.attest(SESSION, "open", "boot-1", uptime, "pass") }
        refused { attestation.attest("new", "a1", "boot-1", uptime, "pass") }
        bootId = null
        refused { attestation.attest(SESSION, "a1", null, uptime, "pass") }
    }

    @Test
    fun anAttestationIsUsedOnceForItsOwnSessionAndOperationWhileFresh() {
        attestation.attest(SESSION, "a1", "boot-1", uptime - 5_000, "pass")
        assertFalse(attestation.consume(OTHER, "a1"))
        assertFalse(attestation.consume(SESSION, "a2"))
        assertTrue(attestation.consume(SESSION, "a1"))
        assertFalse(attestation.consume(SESSION, "a1"))
        assertTrue(attestation.consumedBy(SESSION, "a1"))
        assertFalse(attestation.consumedBy(SESSION, "a2"))

        attestation.attest("new", "open", "boot-1", uptime, "pass")
        uptime += 121_000
        assertFalse(attestation.consume("new", "open"))

        attestation.attest(SESSION, "reopen", "boot-1", uptime, "pass")
        bootId = "boot-2"
        assertFalse(attestation.consume(SESSION, "reopen"))
        assertFalse(attestation.consumedBy(SESSION, "reopen"))
    }

    @Test
    fun aRestartOfTheProcessForgetsEveryAttestation() {
        attestation.attest(SESSION, "a1", "boot-1", uptime, "pass")
        val restarted = BenchmarkAttestation({ bootId }, { uptime })

        assertFalse(restarted.consume(SESSION, "a1"))
        assertFalse(restarted.consumedBy(SESSION, "a1"))
    }

    @Test
    fun anAttemptIsAcceptedOnceNeverAfterItsFenceAndTheRecordSurvivesARestart() {
        val accepted = BenchmarkRecord().accept("a1", "t1", 5)
        assertEquals("accepted tag=t1", accepted.state("a1"))
        assertEquals("not-accepted commands-since=0", accepted.state("a9"))
        assertEquals(BenchmarkRecord.DUPLICATE, accepted.refusal("a1"))
        val fenced = accepted.fence("a2")
        assertEquals(BenchmarkRecord.FENCED, fenced.refusal("a2"))
        assertEquals(fenced, fenced.fence("a2"))

        val json = Json { encodeDefaults = true }
        val stored = json.decodeFromString(BenchmarkRecord.serializer(), json.encodeToString(BenchmarkRecord.serializer(), fenced))
        assertEquals(fenced, stored)
        assertEquals(BenchmarkRecord.DUPLICATE, stored.refusal("a1"))
        assertEquals(BenchmarkRecord.FENCED, stored.refusal("a2"))
    }

    @Test
    fun theActionRecordKeepsKindsAndTimesOnlyAndItsNewest() {
        var record = BenchmarkRecord()
        repeat(BenchmarkRecord.MAX_ACTIONS + 1) { record = record.acted(BenchmarkRecord.Action("a1", "tap", it.toLong(), BenchmarkRecord.PERFORMED)) }
        record = record.acted(BenchmarkRecord.Action("a2", "tap", 9_999_999, BenchmarkRecord.DROPPED))

        assertEquals(BenchmarkRecord.MAX_ACTIONS, record.actions.size)
        assertEquals("actions=1 a2:tap:9999999:dropped=fenced", record.actionsText(since = 9_000_000))
    }

    @Test
    fun aCommandsLimitsAreExactlyItsOwnWithinOneTo500Replies() {
        assertEquals(GoalLimits(3, 60, CreditLimit.None), BenchmarkSessions.limitsOf("replies=3,minutes=60,credits=none"))
        assertEquals(GoalLimits(500, 60, CreditLimit.Credits(25)), BenchmarkSessions.limitsOf("replies=500,minutes=60,credits=25"))
        assertNull(BenchmarkSessions.limitsOf("replies=0,minutes=60,credits=none"))
        assertNull(BenchmarkSessions.limitsOf("replies=501,minutes=60,credits=none"))
        assertNull(BenchmarkSessions.limitsOf("replies=3,minutes=60"))
        assertNull(BenchmarkSessions.limitsOf("replies=3,minutes=60,credits=lots"))
    }

    @Test
    fun theAnswerIsTheFinishsElseItsSummaryElseTheLastSayAndSurvivesBase64() {
        assertEquals(BenchmarkAnswer.Answer(BenchmarkAnswer.From.ANSWER, "3"), BenchmarkAnswer.of("3", "You have three.", listOf("Ćevapi, 3")))
        assertEquals(BenchmarkAnswer.Answer(BenchmarkAnswer.From.SUMMARY, "done"), BenchmarkAnswer.of(null, "done", listOf("first")))
        assertEquals(BenchmarkAnswer.Answer(BenchmarkAnswer.From.SAY, "Ćevapi, 3"), BenchmarkAnswer.of(null, null, listOf("first", "Ćevapi, 3")))
        val line = BenchmarkAnswer.line(BenchmarkAnswer.of(null, null, listOf("Ćevapi, 3")))
        assertEquals("answerFrom=say", line.substringBefore(' '))
        assertEquals("Ćevapi, 3", String(Base64.getDecoder().decode(line.substringAfter("answer=")), Charsets.UTF_8))
        assertEquals("answerFrom=none answer=", BenchmarkAnswer.line(BenchmarkAnswer.of(null, null, emptyList())))
    }

    // Spec 11.2: a record on disk keeps the signature of Claude's thinking, with which a replay sends it, and none of its text.
    @Test
    fun aRequestsRecordHoldsNoTextOfClaudesThinking() {
        val payload = buildJsonObject {
            put("type", "thinking")
            put("thinking", "The owner wants the camera.")
            put("signature", "c2ln")
        }
        val thought = AssistantPart.Reasoning(ReasoningState(RequestStyle.ANTHROPIC, "github-copilot", "claude-opus-5.6", payload))
        val request = ChatRequest(system = "", messages = listOf(ChatMessage.Assistant(listOf(thought))), maxOutputTokens = 1)

        val line = BenchmarkRequests.encode(RequestRecord.Parse(1, ModelRole.LIGHTWEIGHT, "claude-opus-5.6", request), null)

        assertFalse("camera" in line)
        val read = BenchmarkRequests.decode(line, EmergencyNumbers.UNKNOWN).record.request.messages.single() as ChatMessage.Assistant
        assertEquals(listOf(AssistantPart.Reasoning(thought.state.withoutThinkingText())), read.parts)
    }

    // D55: a replay builds the prompt and the tools again for the network access that the round had; a record from before
    // 1.4.0 names none, and its round had no web access.
    @Test
    fun aRequestsRecordKeepsTheRoundsWebAccess() {
        val judge = JudgeInputs(ScreenSnapshot(0, emptyList(), emptyList()), ObservationTable(emptyList()), null, TaskSafety.start("Look it up"), mapOf("w1" to "https://birds.example/a"))
        val request = ChatRequest(system = "", messages = emptyList(), maxOutputTokens = 1)
        fun network(line: String) = (BenchmarkRequests.decode(line, EmergencyNumbers.UNKNOWN).record as RequestRecord.Step).settings.let { it.network to it.webSearch }

        fun addresses(line: String) = (BenchmarkRequests.decode(line, EmergencyNumbers.UNKNOWN).record as RequestRecord.Step).judge.webAddresses

        val line = BenchmarkRequests.encode(RequestRecord.Step(1, ModelRole.LIGHTWEIGHT, "model", request, AgentSettings(datamarking = true, network = NetworkAccess.FULL, webSearch = true), judge), null)

        assertEquals(NetworkAccess.FULL to true, network(line))
        assertEquals(judge.webAddresses, addresses(line))
        assertEquals(emptyMap<String, String>(), addresses(line.replace(",\"webAddresses\":{\"w1\":\"https://birds.example/a\"}", "").also { assertFalse("webAddresses" in it) }))
        assertEquals(NetworkAccess.RESTRICTED to false, network(line.replace(",\"network\":\"full\",\"webSearch\":true", "").also { assertFalse("network" in it) }))
    }

    // D56: the same for the file tools; a record from before 1.5.0 names no access, and its round had none.
    @Test
    fun aRequestsRecordKeepsTheRoundsAllFilesAccess() {
        val judge = JudgeInputs(ScreenSnapshot(0, emptyList(), emptyList()), ObservationTable(emptyList()), null, TaskSafety.start("Read it"), emptyMap())
        val request = ChatRequest(system = "", messages = emptyList(), maxOutputTokens = 1)
        fun allFiles(line: String) = (BenchmarkRequests.decode(line, EmergencyNumbers.UNKNOWN).record as RequestRecord.Step).settings.allFiles

        val line = BenchmarkRequests.encode(RequestRecord.Step(1, ModelRole.LIGHTWEIGHT, "model", request, AgentSettings(datamarking = true, allFiles = true), judge), null)

        assertTrue(allFiles(line))
        assertFalse(allFiles(line.replace(",\"allFiles\":true", "").also { assertFalse("allFiles" in it) }))
    }

    @Test
    fun aSessionsBenchmarkOverridesAreRefusedWithoutBenchmarkAndAnsweredForTheManifest() {
        assertThrows(HookError::class.java) { CustomizationHookAnswers.overrides("full-auto", null, screenshots = "all") }
        assertThrows(HookError::class.java) { CustomizationHookAnswers.overrides("full-auto", null, testMode = "off") }
        assertThrows(HookError::class.java) { CustomizationHookAnswers.overrides("full-auto", null, dataTools = "off") }
        assertThrows(HookError::class.java) { CustomizationHookAnswers.overrides("full-auto", null, benchmark = true, screenshots = "some") }
        val overrides = CustomizationHookAnswers.overrides("full-auto", null, benchmark = true, screenshots = "all", testMode = "off", dataTools = "off")

        assertEquals(RoundOverrides("full-auto", emptyList(), true, ScreenshotScope.ALL_APPS, TestModeOverride.OFF, false), overrides)
        assertEquals("overrides=mode:full-auto,screenshots:all,testMode:off,dataTools:off,benchmark:yes", CustomizationHookAnswers.overridesText(overrides))
    }

    @Test
    fun quiescenceIsQuietOnlyWhenTheRunEndedAndNothingIsQueuedActingOrAsking() {
        assertEquals("quiet=yes run=ended queued=0 pendingActions=0 openQuestion=none uptimeMs=7", BenchmarkQuiet(true, true, 0, 0, null, 7).line())
        assertEquals("quiet=no run=running queued=1 pendingActions=2 openQuestion=confirm uptimeMs=7", BenchmarkQuiet(false, false, 1, 2, "confirm", 7).line())
    }

    private companion object {
        const val SESSION = "0123456789abcdef0123456789abcdef"
        const val OTHER = "fedcba9876543210fedcba9876543210"
    }
}
