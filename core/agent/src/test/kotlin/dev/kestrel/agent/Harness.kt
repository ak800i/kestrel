package dev.kestrel.agent

import dev.kestrel.agent.loop.Conversation
import dev.kestrel.agent.loop.RequestTokens
import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.port.FormattingTrace
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.RequestRecorder
import dev.kestrel.agent.port.TimerNotice
import dev.kestrel.agent.replay.RequestRecord
import dev.kestrel.agent.testing.FakeApps
import dev.kestrel.agent.testing.FakeClock
import dev.kestrel.agent.testing.FakeData
import dev.kestrel.agent.testing.FakeEyes
import dev.kestrel.agent.testing.FakeGoal
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.FakeHistory
import dev.kestrel.agent.testing.FakeLearning
import dev.kestrel.agent.testing.FakeLog
import dev.kestrel.agent.testing.FakeOwner
import dev.kestrel.agent.testing.FakeRecentContacts
import dev.kestrel.agent.testing.FakeScreen
import dev.kestrel.agent.testing.FakeScreenshotConsent
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.Part
import dev.kestrel.safety.SafetySettings
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonObject

/**
 * One agent with fakes for every port, for the JVM tests (design D27). Test mode is off unless a test turns it on, so that
 * the tests judge Standard mode's decisions; the tests of test mode set it.
 */
class Harness(
    first: ScreenSnapshot?,
    replies: List<JsonObject>,
    var settings: AgentSettings = AgentSettings(safety = SafetySettings(testMode = false), datamarking = false),
    model: ModelInfo = ScriptedModel.INFO,
    launcher: List<LauncherApp> = FakeApps.DEFAULT,
    learning: FakeLearning = FakeLearning(),
) {
    var clockPolicy: dev.kestrel.agent.port.EvaluationClockPolicy? = null
    val screen = FakeScreen(first).apply { installed = launcher.mapTo(mutableSetOf()) { it.packageName } }
    val owner = FakeOwner()
    val data = FakeData()
    val apps = FakeApps(launcher)
    val contacts = FakeRecentContacts()
    val screenshots = FakeScreenshotConsent()
    val log = FakeLog()
    val clock = FakeClock()
    val eyes = FakeEyes()
    val goal = FakeGoal()
    val history = FakeHistory()
    val guidance = FakeGuidance(learning = learning)
    val model = ScriptedModel(replies, model)
    val reports = mutableListOf<TaskReport>()

    fun runningTimer(seconds: Int) {
        val now = clock.time.toInstant().toEpochMilli()
        data.timerNotices = { if (screen.sent.isEmpty()) emptyList() else listOf(TimerNotice("timer", now, now + seconds * 1000L)) }
    }

    /** The formatting traces that a debug build's record would keep. */
    val traces = mutableListOf<FormattingTrace>()

    // The run's use is recorded in the test's own thread, so that the test's time decides alone when the run ends.
    val agent: Agent get() = Agent(ports, settings, UseRecordings(Dispatchers.Unconfined))

    /** The ports of this harness's fakes. */
    val ports: AgentPorts get() = AgentPorts(
        screen,
        eyes,
        data,
        owner,
        model,
        apps,
        contacts,
        screenshots,
        log,
        clock,
        goal,
        history,
        guidance,
        object : RequestRecorder {
            override suspend fun recorded(record: RequestRecord, response: ChatResponse?) = Unit

            override suspend fun traced(trace: FormattingTrace) {
                traces += trace
            }
        },
        clockPolicy,
    )

    /** Runs [text] as a task to its end and returns its one report. */
    suspend fun run(text: String, knownNames: Set<String> = emptySet()): TaskReport = run(TaskRequest(ID, text, knownNames))

    /** Runs [request] to its end and returns its one report. */
    suspend fun run(request: TaskRequest): TaskReport {
        agent.run(request) { reports += it }
        return reports.single()
    }

    /** Every text that went to the model in the newest request: the context and the messages' texts. */
    fun lastRequestText(): String = requestText(model.requests.lastIndex)

    /** Every text that went to the model in request number [index] (0 for the first). */
    fun requestText(index: Int): String = text(model.requests[index])

    /** Every text of [request]: the context and the messages' texts. */
    fun text(request: ChatRequest): String = (
        listOf(request.context.orEmpty()) + request.messages.mapNotNull { message ->
            when (message) {
                is ChatMessage.ToolResult -> message.text
                is ChatMessage.User -> message.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
                is ChatMessage.Assistant -> null
            }
        }
        ).joinToString("\n")

    override fun toString(): String = "Harness"

    companion object {
        const val ID = "task-1-0a1b2c3d"
    }
}

/**
 * A model whose window just holds the task whose first request is [first] (the fixed part and its first observation):
 * the window is the floor (the fixed part, two full observations and the reply) and the reply, so that Automatic's budget,
 * the window less the reply, is the floor's (D54).
 */
fun floorModel(first: ChatRequest): ModelInfo {
    val fixed = RequestTokens.of(first) - RequestTokens.of(first.messages[1])
    val window = fixed + 2 * ObservationBuilder.TOKEN_CAP + 2 * Conversation.MAX_OUTPUT_TOKENS
    return ScriptedModel.INFO.copy(
        lightweight = ScriptedModel.INFO.lightweight.copy(contextWindow = window),
        versatile = ScriptedModel.INFO.versatile.copy(contextWindow = window),
    )
}
