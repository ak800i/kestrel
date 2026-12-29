package dev.kestrel.agent.port

import dev.kestrel.agent.transcript.CostUnit
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.providers.search.WebSearchReply
import java.time.ZonedDateTime

/**
 * The default profile's two models (design D1, D7 of sub-project 5). `:app`'s `AppModelPort` (plan 5B) implements it
 * with `ProvidersRepository.defaultClient()`; the tests use the fixtures' `ScriptedModel`. [step] is the task's step,
 * from 1, which the port uses for its cache check (design D5).
 */
interface ModelPort {
    val model: ModelInfo

    suspend fun call(role: ModelRole, request: ChatRequest, step: Int): PricedResponse

    /** The web search of the profile's provider (D55), or null when it has none that can be used now. */
    suspend fun webSearch(): ProviderSearch? = null
}

/** Runs one web search for a task. A model of the provider searches, so each search costs what its tokens cost. */
fun interface ProviderSearch {
    suspend fun search(query: String, taskId: String): WebSearchReply
}

/**
 * What the agent knows of the profile: no key, no token. [choice] is how the conversation's model choice resolved for this
 * round (plan 8B): Auto, a pinned model, whose two roles hold the same model, or Auto because the pinned model can no
 * longer be used. [subscription] is a sign-in whose subscription pays for the requests, which counts tokens and no credits
 * (spec 10.6). [historyBudget] is the owner's history budget of the profile in tokens, or null for Automatic (D54, plan 9A).
 */
data class ModelInfo(
    val providerName: String,
    val providerId: String,
    val countsCredits: Boolean,
    val localOllama: Boolean,
    val lightweight: RoleModel,
    val versatile: RoleModel,
    val choice: RunChoice = RunChoice.AUTO,
    val subscription: Boolean = false,
    val historyBudget: Int? = null,
) {
    /** The unit in which the transcript shows the profile's cost (spec 10.6 and 22.2.1). */
    val cost: CostUnit
        get() = when {
            countsCredits -> CostUnit.CREDITS
            subscription -> CostUnit.TOKENS
            else -> CostUnit.DOLLARS
        }

    /**
     * The one rule of how much of a local Ollama model's window one part of Kestrel's own context may take, so that it never
     * crowds out the task: an eighth of the smaller known window. Null when the model is not local, or when neither window
     * is known; then each part keeps its own budget. The records block's budget and the guidance's budgets both take it.
     */
    val localShare: Int?
        get() = if (!localOllama) null else listOfNotNull(lightweight.contextWindow, versatile.contextWindow).minOrNull()?.let { it / 8 }
}

/**
 * One role's model: [promptLimit] the most tokens that a request may hold by the provider's list, apart from the
 * [contextWindow], or null when it reports none; [signedThinking] for the Claude models that keep their signed thinking
 * (design D32 item 9), and [unusable] the sentence of design D32 items 36 and 37 when the profile check
 * refuses the role. [reasonsUnasked] says that the model reasons when a request asks for no level
 * (`DefaultReasoning.reasonsUnasked`), so that asking it for the least reasoning lowers its reasoning (plan 9B, A77).
 */
data class RoleModel(
    val name: String,
    val id: String,
    val style: RequestStyle,
    val contextWindow: Int?,
    val promptLimit: Int? = null,
    val takesImages: Boolean,
    val signedThinking: Boolean,
    val unusable: String? = null,
    val reasonsUnasked: Boolean = false,
)

/** The launcher apps of the owner's profile (design D11). */
interface AppsPort {
    suspend fun launcherApps(): List<LauncherApp>

    suspend fun label(packageName: String): String?
}

data class LauncherApp(val label: String, val packageName: String, val versionName: String?, val signer: String? = null) {
    override fun toString(): String = "LauncherApp(label=${label.length} chars, package=${packageName.length} chars)"
}

/** The task's entries in the activity log (design D25): `:app`'s `LogTaskLog` writes them, already redacted. */
interface TaskLog {
    suspend fun write(kind: Kind, text: String)

    enum class Kind { START, PROMPT, REPLY, SAFETY, ACTION, END, ERROR }
}

/**
 * Kestrel's working time (design D7), the local time of the task message (design D3), and the [form] in which the phone shows
 * a time, which what Kestrel says follows.
 */
interface AgentClock {
    fun elapsedMillis(): Long

    fun now(): ZonedDateTime

    val form: ClockForm get() = ClockForm.TWENTY_FOUR
}
