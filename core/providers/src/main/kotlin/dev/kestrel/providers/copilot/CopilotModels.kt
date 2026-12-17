package dev.kestrel.providers.copilot

import dev.kestrel.providers.catalog.InputKind
import dev.kestrel.providers.credentials.Credential
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.discovery.ModelDiscovery
import dev.kestrel.providers.http.HttpRequest
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.http.ProviderHttp
import dev.kestrel.providers.http.RequestAuth
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl

/**
 * A catalogue row before picker filtering. Keeps no policy terms, URLs or unrecognised paths; of `capabilities.limits` it
 * keeps the [limits] that are numbers, by their field's name in the list's order.
 */
class CopilotCatalogueRow internal constructor(
    val id: String,
    val name: String,
    val picker: Boolean?,
    val policy: String,
    val routes: List<CopilotRoute>,
    val offered: DiscoveredModel?,
    val limits: List<Pair<String, Long>>,
)

/**
 * Copilot's model list (design D12; research r27): `GET <base>/models` with the runtime headers and the bearer. A model is
 * shown once, with its first available row, when `model_picker_enabled` is true, its policy is absent or enabled, its `object` is
 * `model` and its `capabilities.type` `chat` (or absent), it streams (Kestrel streams every Copilot request) and its ID
 * does not start with `accounts/`. Its tool support, image input, reasoning efforts and limits come from its
 * capabilities. Without a recognised path in `supported_endpoints` it cannot be called. Of its limits, the window, the
 * reply's maximum and the prompt limit (`max_prompt_tokens`, the most that a request may hold) are kept.
 */
class CopilotModels(
    private val http: ProviderHttp,
    private val base: HttpUrl,
    private val auth: RequestAuth,
    private val runtimeHeaders: Map<String, String>,
) : ModelDiscovery {
    private val json = Json { isLenient = true }

    override suspend fun list(): List<DiscoveredModel> = catalogue().mapNotNull { it.offered }.distinctBy { it.id }

    suspend fun catalogue(): List<CopilotCatalogueRow> {
        val url = base.newBuilder().addPathSegment("models").build()
        val reply = http.send(HttpRequest("GET", url, runtimeHeaders + ("Accept" to "application/json")), auth)
        val body = try {
            json.parseToJsonElement(reply.text()) as? JsonObject
        } catch (e: IllegalArgumentException) {
            null
        }
        val data = body?.get("data") as? JsonArray ?: throw ProviderException(ProviderError.Malformed)
        return data.mapNotNull { (it as? JsonObject)?.let(::row) }
    }

    companion object {
        private val modelRefusals = setOf("model_not_supported", "model_not_found")

        /** A bare 404 can mean a missing route; a bare 403 can mean exhausted credits. Neither identifies a model refusal. */
        internal fun refusedModel(error: ProviderError): Boolean = when (error) {
            is ProviderError.BadRequest -> (error.status == 400 || error.status == 404) && error.code in modelRefusals
            is ProviderError.QuotaOrPolicy -> error.status == 403 && error.code in modelRefusals
            else -> false
        }

        /** The same trusted stored base and bearer for ordinary discovery and the read-only catalogue check. */
        fun forAccount(http: ProviderHttp, base: HttpUrl, token: Credential.GitHubToken, headers: Map<String, String>): CopilotModels {
            val trusted = CopilotDomain.accept(base.toString(), token.domain) ?: throw ProviderException(ProviderError.NotAllowed)
            return CopilotModels(http, trusted, GitHubAuth(token.token), headers)
        }

        private fun row(entry: JsonObject): CopilotCatalogueRow? {
            val id = entry.text("id")?.takeIf { it.isNotBlank() && !it.startsWith("accounts/") } ?: return null
            val name = entry.text("name")?.takeIf { it.isNotBlank() } ?: id
            val picker = entry.flag("model_picker_enabled")
            val policyField = entry["policy"]
            val policy = when (val state = (policyField as? JsonObject)?.text("state")?.lowercase()) {
                null -> if (policyField == null || policyField == JsonNull) "absent" else "unknown"
                "enabled", "disabled", "unconfigured" -> state
                else -> "unknown"
            }
            val routes = (entry["supported_endpoints"] as? JsonArray).orEmpty().mapNotNull {
                CopilotRoute.at((it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content)
            }.distinctBy { it.path }
            val route = CopilotRoute.choose(id, entry.text("vendor"), routes)
            val capabilities = entry["capabilities"] as? JsonObject
            val supports = capabilities?.get("supports") as? JsonObject
            val limits = capabilities?.get("limits") as? JsonObject
            val efforts = (supports?.get("reasoning_effort") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            val visible = picker == true && (policy == "absent" || policy == "enabled") && supports?.flag("streaming") != false &&
                entry.text("object")?.let { it != "model" } != true && capabilities?.text("type")?.let { it != "chat" } != true
            val offered = route?.takeIf { visible }?.let {
                DiscoveredModel(
                    id = id,
                    name = name,
                    input = if (supports?.flag("vision") == true) setOf(InputKind.TEXT, InputKind.IMAGE) else setOf(InputKind.TEXT),
                    reasoning = !efforts.isNullOrEmpty(),
                    reasoningEfforts = efforts?.takeIf { it.isNotEmpty() },
                    contextWindow = limits?.number("max_context_window_tokens"),
                    maxTokens = limits?.number("max_output_tokens"),
                    promptLimit = limits?.number("max_prompt_tokens"),
                    tools = supports?.flag("tool_calls") == true,
                    streaming = supports?.flag("streaming"),
                    style = it.style,
                    copilotPath = it.path,
                )
            }
            val numbers = limits.orEmpty().mapNotNull { (key, value) -> (value as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.let { key to it } }
            return CopilotCatalogueRow(id, name, picker, policy, routes, offered, numbers)
        }

        fun model(entry: JsonObject): DiscoveredModel? = row(entry)?.offered

        /**
         * Whether [stored], a Copilot list that Kestrel saved, lacks a field that this list keeps today: a row's route
         * (lists saved before C3) or every row's prompt limit (lists saved by release 1.2.1 and earlier).
         */
        fun outdated(stored: List<DiscoveredModel>): Boolean =
            stored.any { it.copilotPath == null } || (stored.isNotEmpty() && stored.none { it.promptLimit != null })

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

        private fun JsonObject.number(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
    }
}
