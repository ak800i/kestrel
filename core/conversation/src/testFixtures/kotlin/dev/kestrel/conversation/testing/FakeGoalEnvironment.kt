package dev.kestrel.conversation.testing

import dev.kestrel.agent.AgentPorts
import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.Ledger
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.testing.FakeApps
import dev.kestrel.agent.testing.FakeClock
import dev.kestrel.agent.testing.FakeData
import dev.kestrel.agent.testing.FakeEyes
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.FakeLog
import dev.kestrel.agent.testing.FakeRecentContacts
import dev.kestrel.agent.testing.FakeScreen
import dev.kestrel.agent.testing.FakeScreenshotConsent
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.goal.GoalEnvironment
import dev.kestrel.conversation.goal.RoundGuidance
import dev.kestrel.conversation.goal.RoundSetup
import dev.kestrel.conversation.goal.RoundStart
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.SafetySettings
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.serialization.json.JsonObject

/**
 * One phone for every round of a conversation, as the tests script it (design D27 of sub-project 5): the agent's fakes,
 * and one scripted model whose replies serve the conversation's rounds in order. [beforeCall] runs before each model call
 * with that call's number (1, 2, …), and may hold the round there; [afterCall] runs after each model reply with the number
 * of requests so far: a test may steer or touch there. [sentenceOf] is the sentence of every report. Each round's model
 * resolves the round's choice as [resolved] says, or else as a usable pin would: pinned for a pinned model, Auto for Auto
 * (plan 8B); with [images], its lightweight model takes screenshots.
 */
class FakeGoalEnvironment(
    replies: List<JsonObject>,
    first: ScreenSnapshot? = HOME,
    var settings: AgentSettings = AgentSettings(safety = SafetySettings(testMode = false), datamarking = false),
) : GoalEnvironment {
    val screen = FakeScreen(first).apply { installed = FakeApps.DEFAULT.mapTo(mutableSetOf()) { it.packageName } }
    val data = FakeData()
    val eyes = FakeEyes()
    val apps = FakeApps()
    val contacts = FakeRecentContacts()
    val screenshots = FakeScreenshotConsent()
    val log = FakeLog()
    val clock = FakeClock()
    val guidance = FakeGuidance()
    val model = ScriptedModel(replies)
    val touches = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    val starts = mutableListOf<RoundStart>()
    var refusal: RoundSetup.Refused? = null
    var knownNames: Set<String> = emptySet()
    var asksAfterReport = true

    /** Whether each round is readied with test mode lifted, and the command's own limits that it is readied with (plan 9B). */
    var testModeLifted = false
    var limits: GoalLimits? = null
    var released = 0
    var beforeCall: suspend (Int) -> Unit = {}
    var afterCall: (Int) -> Unit = {}

    /** The pin of a command's first round; a later round reads the pin that its start names (plan 8C). */
    var pin = GuidancePin(CustomizationContext.Owner, listOf("r-fake"))

    /** The pins of the commands that ended, in their order. */
    val ended = mutableListOf<GuidancePin>()

    /** Runs as each command's end arrives, before [commandEnded] returns. */
    var onEnded: (GuidancePin) -> Unit = {}
    var resolved: RunChoice? = null
    var images = false

    override suspend fun prepare(start: RoundStart): RoundSetup {
        starts += start
        refusal?.let { return it }
        val choice = resolved ?: if (start.model is ModelChoice.Pinned) RunChoice.PINNED else RunChoice.AUTO
        val watched: ModelPort = Watched(model, choice, images, { beforeCall(it) }) { afterCall(it) }
        val ports = AgentPorts(
            screen,
            eyes,
            data,
            start.owner,
            watched,
            apps,
            contacts,
            screenshots,
            log,
            clock,
            start.goal,
            start.history,
            guidance,
        )
        val (context, roundPin) = when (val guidance = start.guidance) {
            RoundGuidance.PinFirst -> pin.context to pin
            is RoundGuidance.Pinned -> guidance.pin.context to guidance.pin
            is RoundGuidance.Routine -> guidance.context to null
        }
        return RoundSetup.Ready(ports, settings, "task-${starts.size}-0a1b2c3d", knownNames, touches, asksAfterReport, context, roundPin, testModeLifted, limits) { released++ }
    }

    override fun sentence(report: TaskReport): String = sentenceOf(report)

    override fun commandEnded(pin: GuidancePin) {
        ended += pin
        onEnded(pin)
    }

    override fun toString(): String = "FakeGoalEnvironment(starts=${starts.size})"

    private class Watched(
        private val scripted: ScriptedModel,
        private val choice: RunChoice,
        private val images: Boolean,
        private val before: suspend (Int) -> Unit,
        private val after: (Int) -> Unit,
    ) : ModelPort {
        override val model: ModelInfo
            get() = scripted.model.let { it.copy(choice = choice, lightweight = it.lightweight.copy(takesImages = it.lightweight.takesImages || images)) }

        // The hooks number the requests as [ScriptedModel.requests] does: a step's or a draft's; an audit or a parse beside the
        // run's steps calls neither hook, so that a test's numbers stay those of its script (plan 9B, A81).
        override suspend fun call(role: ModelRole, request: ChatRequest, step: Int): PricedResponse {
            if (scripted.aside(request)) return scripted.call(role, request, step)
            before(scripted.requests.size + 1)
            return scripted.call(role, request, step).also { after(scripted.requests.size) }
        }
    }

    companion object {
        /** A fixture app's screen with one text, "Hello". */
        val HOME: ScreenSnapshot = ScreenBuilder.screen("dev.kestrel.testapp", "Kestrel fixtures") { text("Hello", 300) }

        fun sentenceOf(report: TaskReport): String =
            "Ended ${report.end.name.lowercase()}: ${Ledger.sentence(report.ledger) ?: ConversationTexts.NOTHING_CHANGED}"
    }
}
