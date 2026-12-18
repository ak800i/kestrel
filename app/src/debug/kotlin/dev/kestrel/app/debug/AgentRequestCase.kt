package dev.kestrel.app.debug

import dev.kestrel.agent.Agent
import dev.kestrel.agent.AgentPorts
import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.UseRecordings
import dev.kestrel.agent.goal.NoGoal
import dev.kestrel.agent.goal.NoHistory
import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.loop.Conversation
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.testing.FakeApps
import dev.kestrel.agent.testing.FakeClock
import dev.kestrel.agent.testing.FakeData
import dev.kestrel.agent.testing.FakeEyes
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.FakeLog
import dev.kestrel.agent.testing.FakeOwner
import dev.kestrel.agent.testing.FakeRecentContacts
import dev.kestrel.agent.testing.FakeScreen
import dev.kestrel.agent.testing.FakeScreenshotConsent
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.tools.Tools
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.app.agent.AppModelPort
import dev.kestrel.app.agent.CacheState
import dev.kestrel.app.settings.AdvancedSettings
import dev.kestrel.providers.chat.CacheFields
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.ToolChoice
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.screen.model.ScreenSnapshot
import java.util.Locale

/**
 * The agent's case of the debug hook provider-live (plan 9A, Task 2, for C3): the agent's first request of a task as
 * Kestrel builds it ([asBuilt]), over a fixed task text, a fixed launcher screen and a fixed standing instruction compiled
 * into the debug build, so that it holds no owner value and is the same at every run; and its [variants], each with one
 * field changed, so that which of them a model refuses names the cause without the error's words (spec 14.2). The answer
 * ([answer]) holds per variant `ok` or the failure's wire word, and the error's `type`, `param` and `code` only when they
 * are identifiers ([ErrorIdentifiers]).
 */
internal object AgentRequestCase {
    data class Variant(val name: String, val request: ChatRequest)

    /** A variant's outcome: [failure] is the `RequestFailure` wire word, or null when the model answered. */
    data class Outcome(val variant: String, val failure: String?, val identifiers: Map<String, String>, val credits: Double)

    const val TASK_ID = "task-provider-live-agent"
    const val TASK = "Compare my work meetings this week with my alarms in Clock, and set an alarm at each meeting's reminder time."

    private const val LAUNCHER = "com.android.launcher3"

    /** The fixed observation: a launcher with three of its apps. */
    fun screen(): ScreenSnapshot = ScreenBuilder.screen(LAUNCHER) {
        text("Calendar", top = 100)
        text("Clock", top = 300)
        text("Home", top = 500)
    }

    /** One standing instruction, so that the request has a context, as the owner's tasks with customizations have. */
    fun guidance(): FakeGuidance = FakeGuidance(files = listOf(FakeGuidance.file("agent-case", Applies.Always, "Answer in short sentences.\n")))

    /**
     * The first request that the agent sends to [info]'s lightweight model for the fixed task, with the cache fields that
     * [cache] gives, as a task's [AppModelPort] sends it; null when the agent sent none.
     */
    suspend fun asBuilt(info: ModelInfo, cache: CacheState): ChatRequest? {
        val finishing = ScriptedModel.call(Tools.FINISH, null, null, null, "summary" to "Read the screen.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Clock"))))
        val scripted = ScriptedModel(listOf(finishing), info)
        val port = AppModelPort(info, cache) { role, request -> scripted.call(role, request, scripted.requests.size + 1) }
        Agent(ports(port), AgentSettings(datamarking = AdvancedSettings.DATAMARKING_DEFAULT), UseRecordings()).run(TaskRequest(TASK_ID, TASK)) {}
        return scripted.requests.firstOrNull()
    }

    private fun ports(model: ModelPort) = AgentPorts(
        FakeScreen(screen()), FakeEyes(), FakeData(), FakeOwner(), model, FakeApps(), FakeRecentContacts(), FakeScreenshotConsent(), FakeLog(), FakeClock(),
        NoGoal, NoHistory, guidance(),
    )

    /**
     * The request as built and its variants, each with one field changed. The request as built is the lightweight role's,
     * which has no reasoning level and no screenshot, so it is also the variant "without one" of both. [image] follows the
     * first observation as `look_closer`'s screenshot does; [outputLimit], the model's own listed output limit, raises the
     * versatile role's request above any thinking budget that an adapter derives, only when it is above the request's own.
     */
    fun variants(asBuilt: ChatRequest, image: Part.Image, outputLimit: Int?): List<Variant> {
        val versatile = asBuilt.copy(reasoning = Conversation.reasoning(ModelRole.VERSATILE))
        return listOfNotNull(
            Variant("asBuilt", asBuilt),
            Variant("noAnthropicMarks", asBuilt.copy(cacheFields = asBuilt.cacheFields.copy(anthropicMarks = false))),
            Variant("noResponsesExplicit", asBuilt.copy(cacheFields = asBuilt.cacheFields.copy(responsesExplicit = false))),
            Variant("noChatCopilotMarks", asBuilt.copy(cacheFields = asBuilt.cacheFields.copy(chatCopilotMarks = false))),
            Variant("toolChoiceAuto", asBuilt.copy(toolChoice = ToolChoice.AUTO)),
            Variant("reasoningVersatile", versatile),
            Variant("noContext", asBuilt.copy(context = null)),
            Variant("finishOnly", asBuilt.copy(tools = asBuilt.tools.filter { it.name == Tools.FINISH })),
            Variant("withImage", asBuilt.copy(messages = asBuilt.messages + ChatMessage.User(listOf(image)))),
            outputLimit?.takeIf { it > asBuilt.maxOutputTokens }?.let { Variant("outputLimit", versatile.copy(maxOutputTokens = it)) },
        )
    }

    /** Sends each variant in turn with [send]; a refused one keeps the failure's wire word and the identifiers of its reply. */
    suspend fun run(variants: List<Variant>, identifiers: ErrorIdentifiers, send: suspend (ChatRequest) -> PricedResponse): List<Outcome> =
        variants.map { variant ->
            identifiers.take()
            try {
                Outcome(variant.name, null, emptyMap(), send(variant.request).cost.credits)
            } catch (e: ProviderException) {
                Outcome(variant.name, RequestFailure.of(e.error).wire, identifiers.take(), 0.0)
            }
        }

    /** The hook's answer: each variant's outcome and identifiers in order, then the credits of all calls and the time. */
    fun answer(outcomes: List<Outcome>, millis: Long, standIn: Boolean): String {
        val pairs = outcomes.flatMap { outcome ->
            listOf("${outcome.variant}=${outcome.failure ?: "ok"}") + outcome.identifiers.map { (name, value) -> "${outcome.variant}.$name=$value" }
        }
        val credits = String.format(Locale.ROOT, "%.3f", outcomes.sumOf { it.credits })
        return "case=agent outcome=ok ${pairs.joinToString(" ")} credits=$credits millis=$millis${if (standIn) " standin=on" else ""}"
    }
}
