package dev.kestrel.app.debug

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.SystemClock
import androidx.core.graphics.createBitmap
import dev.kestrel.app.AppGraph
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.agent.ModelInfos
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.providers.catalog.CatalogLoader
import dev.kestrel.providers.catalog.ToolMode
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatAdapter
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ImageType
import dev.kestrel.providers.chat.ModelTarget
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.ReasoningLevel
import dev.kestrel.providers.chat.RequestHeaders
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.ToolChoice
import dev.kestrel.providers.chat.ToolSpec
import dev.kestrel.providers.client.ModelEntries
import dev.kestrel.providers.client.PlanLimits
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.client.ProfileClient
import dev.kestrel.providers.copilot.CopilotAllowance
import dev.kestrel.providers.copilot.CopilotHeaders
import dev.kestrel.providers.copilot.CopilotModels
import dev.kestrel.providers.copilot.CopilotSearch
import dev.kestrel.providers.copilot.CopilotTargets
import dev.kestrel.providers.credentials.Credential
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.http.ApiKeyAuth
import dev.kestrel.providers.http.KeyHeader
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.profiles.ProvidersSetting
import dev.kestrel.providers.search.WebSearchOutcome
import dev.kestrel.providers.search.WebSearchReply
import dev.kestrel.providers.styles.Adapters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * The live tests of sub-project 4 (design D20), in debug builds only. `provider-live` starts one case for one Copilot
 * model, taken by name, of the default profile, which must be a Copilot profile: Copilot is the only provider of the live
 * tests (spec D9). It answers at once, because a hook ends after 20 s, and `provider-live -Result` answers `running` until
 * the case has ended. `provider-standin` starts or ends a Copilot stand-in on the device; while it runs, `provider-live`
 * sends its cases there, with targets that it builds itself, and makes no request off the device. `provider-delete`
 * deletes every Copilot profile, as the owner's session did at its end on the A71; scripts\hook.ps1 refuses it on
 * kestrel-api37. The case `agent` (plan 9A, Task 2) sends the agent's first request of a fixed task and its variants
 * ([AgentRequestCase]), and answers per variant ok or the failure's kind with the error's identifiers ([ErrorIdentifiers]).
 * The case `search` runs one web search for the next of [SEARCHES] and answers only counts.
 * The answers hold only outcomes, the style, token counts, credits, whether the price was known, an error's identifiers,
 * counts of profiles, the default profile's random ID, whether its credential is stored, and times measured on the device;
 * never a prompt, a reply, an error's message, a token or a key.
 */
internal class ProviderHooks(private val graph: AppGraph) {
    suspend fun run(command: String, extras: Bundle): String = when (command) {
        "PROVIDER_LIVE" -> if (extras.getBoolean(EXTRA_RESULT, false)) result() else live(extras)
        "PROVIDER_STANDIN" -> standIn(extras)
        "PROVIDER_DELETE" -> deleteCopilot()
        else -> throw HookError("unknown command '$command'")
    }

    /**
     * Starts or ends the stand-in with `--ez on`, and answers whether it runs, what the default profile is, how many
     * Copilot profiles there are, the default profile's ID, and whether its credential is stored ([standInAnswer]).
     */
    private suspend fun standIn(extras: Bundle): String {
        if (extras.containsKey(EXTRA_ON)) switchStandIn(extras.getBoolean(EXTRA_ON, false))
        val setting = stored()
        val credentialId = setting.defaultProfile?.credentialId
        val credentialStored = credentialId?.let { graph.credentialVault.contains(it) }
        val on = synchronized(lock) { standIn != null }
        return standInAnswer(on, setting, credentialStored)
    }

    /**
     * Deletes every Copilot profile as the profile page's "Delete profile" does, with its credential and its model list,
     * so that the owner's session leaves no Copilot sign-in on the shared emulator (design D20), and answers how many it
     * deleted, how many deletions failed (logged by their classes only) and how many Copilot profiles are left.
     */
    private suspend fun deleteCopilot(): String {
        val copilot = graph.settings.get(SettingKeys.PROVIDERS).profiles.filter { it.providerId == CatalogLoader.COPILOT }
        var failed = 0
        for (profile in copilot) {
            try {
                graph.providers.delete(profile.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                graph.report("Deleting a Copilot profile for the session", e)
                failed++
            }
        }
        val left = graph.settings.get(SettingKeys.PROVIDERS).profiles.count { it.providerId == CatalogLoader.COPILOT }
        return "deleted=${copilot.size - failed} failed=$failed copilot=$left"
    }

    private fun switchStandIn(on: Boolean) {
        synchronized(lock) {
            standIn?.close()
            standInLease?.close()
            standIn = null
            standInLease = null
            if (on) {
                val server = ProviderStandIn().also { it.start() }
                // MockWebServer names its host as `localhost`, and NetworkPolicy compares host names as strings.
                standInLease = graph.networkPolicy.openTemporaryLocalServers(setOf(server.host))
                standIn = server
            }
        }
    }

    private fun live(extras: Bundle): String {
        val case = extras.getString(EXTRA_CASE) ?: throw HookError("add --es case with one of ${CASES.joinToString()}")
        if (case !in CASES) throw HookError("add --es case with one of ${CASES.joinToString()}")
        val model = extras.getString(EXTRA_MODEL)
        if (model == null && case !in WITHOUT_MODEL) throw HookError("add --es model <model name>")
        if (case == "catalogue" && listOf(EXTRA_MODEL, EXTRA_HEADERS, EXTRA_MESSAGES_PATH).any(extras::containsKey)) {
            throw HookError("the catalogue case takes no overrides")
        }
        val headers = extras.getString(EXTRA_HEADERS)?.let(::headers).orEmpty()
        val messagesPath = extras.getString(EXTRA_MESSAGES_PATH)
        synchronized(lock) {
            if (running) throw HookError("a case runs; ask for its answer with --ez result true")
            running = true
            outcome = null
        }
        graph.scope.launch {
            // A cancel of the scope ends the case too, and the next case may start then.
            var answer = "case=$case outcome=failed error=cancelled"
            try {
                answer = try {
                    runCase(case, model, headers, messagesPath)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ProviderException) {
                    "case=$case outcome=failed error=${e.error.toString().replace(" ", "")}"
                } catch (e: HookError) {
                    "case=$case outcome=failed error=${e.message.replace(' ', '-')}"
                } catch (e: Exception) {
                    // Only the class, never a message (spec 13.5).
                    "case=$case outcome=failed error=${e.javaClass.simpleName}"
                }
            } finally {
                synchronized(lock) {
                    outcome = answer
                    running = false
                }
            }
        }
        return "started"
    }

    private fun result(): String = synchronized(lock) {
        when {
            running -> "running"
            outcome != null -> outcome!!.also { outcome = null }
            else -> throw HookError("no case; start one with --es case and --es model")
        }
    }

    private suspend fun runCase(case: String, name: String?, headers: Map<String, String>, messagesPath: String?): String {
        val server = synchronized(lock) { standIn }
        val catalog = graph.catalog
        if (case == "catalogue") {
            if (server != null) {
                val source = CopilotModels(graph.providerHttp, server.base.toHttpUrl(), ApiKeyAuth("test-standin", KeyHeader.BEARER), emptyMap())
                return "${CopilotCatalogueCase.run(source, standInModels())} standin=on"
            }
            val profile = copilotProfile()
            return CopilotCatalogueCase.run(graph.providers.copilotModels(profile), graph.providers.storedModels(profile.id).models)
        }
        if (case == "allowance") {
            if (server != null) return "case=allowance outcome=skipped standin=on"
            val profile = copilotProfile()
            val token = profile.credentialId?.let { graph.providers.credentials.read(it) } as? Credential.GitHubToken
                ?: throw HookError("the Copilot profile has no sign-in")
            val start = SystemClock.elapsedRealtime()
            val quotas = CopilotAllowance(graph.providerHttp, catalog.overrides.copilot.ideHeaders).check(token)
            val numbers = quotas.joinToString(" ") { "${it.label}=${String.format(Locale.ROOT, "%.0f", it.percentRemaining)}" }
            return "case=allowance outcome=ok quotas=${quotas.size} $numbers millis=${SystemClock.elapsedRealtime() - start}".trim()
        }
        if (case == "search") {
            val client = if (server != null) standInSearch(server) else graph.providers.repository.client(copilotProfile().id)!!
            val start = SystemClock.elapsedRealtime()
            val reply = client.search(SEARCHES[searches.getAndIncrement() % SEARCHES.size])
            return searchLine(reply, SystemClock.elapsedRealtime() - start, server != null)
        }
        val profile = if (server != null) standInProfile() else copilotProfile()
        val rows = if (server != null) standInModels() else graph.providers.models(profile.id).models
        val listed = CopilotCatalogueCase.selected(rows, name!!)
            ?: throw HookError("the subscription does not offer this model")
        val chosen = profile.copy(lightweight = ProfileModel(listed.id, jsonActions = case == "json"))
        var target = if (server != null) standInTarget(server, chosen, listed) else graph.providers.resolver.resolve(chosen, ModelRole.LIGHTWEIGHT)
        if (headers.isNotEmpty()) {
            val inner = target.headers
            target = target.copy(headers = RequestHeaders { inner.headers(it) + headers })
        }
        if (messagesPath != null && target.style == RequestStyle.ANTHROPIC) target = target.copy(requestPath = messagesPath)
        if (case == "json") target = target.copy(model = target.model.copy(toolMode = ToolMode.JSON))
        val fixed = target
        // The stand-in's cases cost nothing; the owner's real cases count in the profile's spending.
        val spend: suspend (String, String, Double, Long) -> Unit = if (server != null) { _, _, _, _ -> } else graph.providers::addSpending
        // The agent's case reads its error replies' identifiers on the way, over the providers' own HTTP rule.
        val identifiers = if (case == AGENT) ErrorIdentifiers(graph.network.callFactory) else null
        val adapters: (RequestStyle) -> ChatAdapter = identifiers?.let(::adaptersOver) ?: graph.providers::adapter
        val client = ProfileClient(
            chosen, catalog, MutableStateFlow(ProvidersSetting(listOf(chosen))), { _, _ -> fixed }, adapters,
            graph.providers.localNetwork, spend, NoLimits,
        )
        val start = SystemClock.elapsedRealtime()
        if (identifiers != null) {
            val info = ModelInfos.of(chosen, catalog.provider(CatalogLoader.COPILOT), rows)
            val built = AgentRequestCase.asBuilt(info, graph.agentCache) ?: throw HookError("the agent sent no request")
            val variants = AgentRequestCase.variants(built, Part.Image(ImageType.PNG, picture()), listed.maxTokens)
            val outcomes = AgentRequestCase.run(variants, identifiers) { client.complete(ModelRole.LIGHTWEIGHT, it) }
            return AgentRequestCase.answer(outcomes, SystemClock.elapsedRealtime() - start, server != null)
        }
        val (calls, matched) = when (case) {
            "text" -> ask(client, listOf(user("Reply with the word OK and nothing else."))).let { listOf(it) to text(it).contains("OK", ignoreCase = true) }
            "image" -> ask(client, listOf(ChatMessage.User(listOf(Part.Text("Which word is written in the picture? Reply with the word only."), Part.Image(ImageType.PNG, picture())))))
                .let { listOf(it) to text(it).contains(PICTURE_WORD, ignoreCase = true) }
            else -> toolCase(client, case == "json")
        }
        return line(case, matched, calls, SystemClock.elapsedRealtime() - start, server != null)
    }

    /** The adapters of [dev.kestrel.app.providers.ProviderGraph.adapter]'s one rule, over the providers' HTTP rule with the calls of [calls]. */
    private fun adaptersOver(calls: Call.Factory): (RequestStyle) -> ChatAdapter {
        val http = graph.providerHttpOver(calls)
        return { style -> Adapters.forStyle(style, http) }
    }

    /** A call of the test tool `get_number`, its result sent back, and a final answer that must hold the number. */
    private suspend fun toolCase(client: ProfileClient, json: Boolean): Pair<List<PricedResponse>, Boolean> {
        val ask = user("Call the tool get_number, then tell me the number that it returns.")
        val first = ask(client, listOf(ask), listOf(GET_NUMBER), ToolChoice.REQUIRED)
        val call = first.response.message.toolCalls.firstOrNull() ?: return listOf(first) to false
        if (call.name != GET_NUMBER.name) return listOf(first) to false
        // A JSON action is the case's whole check (design D7): its tool and arguments came back as a tool call.
        if (json) return listOf(first) to true
        val history = listOf(ask, first.response.message, ChatMessage.ToolResult(call.id, call.name, ProviderStandIn.NUMBER.toString()))
        val last = ask(client, history, listOf(GET_NUMBER), ToolChoice.AUTO)
        return listOf(first, last) to text(last).contains(ProviderStandIn.NUMBER.toString())
    }

    private suspend fun ask(client: ProfileClient, messages: List<ChatMessage>, tools: List<ToolSpec> = emptyList(), choice: ToolChoice = ToolChoice.AUTO) =
        client.complete(
            ModelRole.LIGHTWEIGHT,
            // Reasoning tokens count toward the limit on Responses, so a reasoning model needs room to answer (design D20).
            ChatRequest("You are a test of Kestrel's connection.", messages, tools, choice, ReasoningLevel.LOW, maxOutputTokens = 1_024),
        )

    private fun user(text: String) = ChatMessage.User(listOf(Part.Text(text)))

    private fun text(priced: PricedResponse): String =
        priced.response.message.parts.filterIsInstance<AssistantPart.Text>().joinToString(" ") { it.text }

    /**
     * The stored provider setting. A new process, as after `am crash`, reads it from the store first, so the hook waits for
     * it, up to 5 s.
     */
    private suspend fun stored(): ProvidersSetting =
        withTimeoutOrNull(SETTING_WAIT_MILLIS) { graph.providers.stored.filterNotNull().first() }
            ?: throw HookError("the provider setting did not load")

    /** The default profile, which must be a Copilot profile (spec D9). */
    private suspend fun copilotProfile(): Profile {
        val profile = stored().defaultProfile ?: throw HookError("there is no default profile")
        if (profile.providerId != CatalogLoader.COPILOT) throw HookError("the default profile is not a Copilot profile")
        return profile
    }

    private fun standInProfile() = Profile(
        "test-standin", "Stand-in", CatalogLoader.COPILOT, "github-copilot", dev.kestrel.providers.catalog.AuthMethod.DEVICE_CODE, null,
        lightweight = ProfileModel("gpt-6-luna"), versatile = ProfileModel("gpt-6-luna"),
    )

    private fun standInModels(): List<DiscoveredModel> =
        (Json.parseToJsonElement(ProviderStandIn.MODELS) as JsonObject)["data"].let { it as JsonArray }
            .mapNotNull { (it as? JsonObject)?.let(CopilotModels::model) }

    /** A target at the stand-in, built as CopilotTargets builds one, over the real ProviderHttp (design D20). */
    private fun standInTarget(server: ProviderStandIn, profile: Profile, listed: DiscoveredModel): ModelTarget {
        val entry = ModelEntries.withOwnerChoices(ModelEntries.entryFor(graph.catalog.provider(CatalogLoader.COPILOT), listed.id, listOf(listed)), profile.lightweight)
        val style = requireNotNull(listed.style)
        return ModelTarget(
            providerId = CatalogLoader.COPILOT,
            style = style,
            baseUrl = server.base.toHttpUrl(),
            model = entry,
            auth = ApiKeyAuth("test-standin", KeyHeader.BEARER),
            headers = CopilotHeaders.forRequests(graph.catalog.overrides.copilot.runtimeHeaders),
            options = CopilotTargets.options(style, entry.compat),
            requestPath = requireNotNull(listed.copilotPath),
        )
    }

    /** The profile client's search at the stand-in, which costs nothing. */
    private fun standInSearch(server: ProviderStandIn): ProfileClient {
        val profile = standInProfile()
        return ProfileClient(
            profile, graph.catalog, MutableStateFlow(ProvidersSetting(listOf(profile))),
            { current, _ -> standInTarget(server, current, standInModels().first { it.id == current.lightweight.id }) },
            graph.providers::adapter, graph.providers.localNetwork, { _, _, _, _ -> }, NoLimits,
            webSearch = CopilotSearch(graph.providerHttp, graph.catalog) { standInModels() },
        )
    }

    private fun headers(text: String): Map<String, String> =
        text.split(';').filter { it.isNotBlank() }.associate { pair ->
            val name = pair.substringBefore('=').trim()
            if (name.isEmpty() || '=' !in pair) throw HookError("give --es headers as 'name=value;name=value'")
            name to pair.substringAfter('=').trim()
        }

    private object NoLimits : PlanLimits {
        override fun reached(profileId: String) = Unit

        override fun cleared(profileId: String) = Unit
    }

    companion object {
        val COMMANDS = setOf("PROVIDER_LIVE", "PROVIDER_STANDIN", "PROVIDER_DELETE")
        private const val AGENT = "agent"
        val CASES = listOf("text", "tool", "image", "json", AGENT, "allowance", "catalogue", "search")

        /** The cases that take no model. */
        private val WITHOUT_MODEL = setOf("allowance", "catalogue", "search")

        /** Fixed, harmless searches. */
        private val SEARCHES = listOf(
            "Android 17 release date", "latest stable version of Kotlin", "height of Mount Everest", "history of the bicycle",
            "meaning of the face with tears of joy emoji",
        )
        private val searches = AtomicInteger()

        /** The word of the test picture, which the image case's model must read. */
        const val PICTURE_WORD = "ORANGE"

        private val GET_NUMBER = ToolSpec(
            "get_number",
            "Returns the number to use.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {}
            },
        )

        /**
         * The test picture: [PICTURE_WORD] in black on white, drawn at run time, so that no binary file is needed in the
         * repository.
         */
        fun picture(): ByteArray {
            val bitmap = createBitmap(480, 160, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 96f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(PICTURE_WORD, 240f, 115f, paint)
            return ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                bitmap.recycle()
                out.toByteArray()
            }
        }

        /**
         * A case's answer: the style of its last call, and the tokens and credits of all its calls, as the profile's
         * spending counts them (design D14); estimated when any call's tokens were.
         */
        internal fun line(case: String, matched: Boolean, calls: List<PricedResponse>, millis: Long, standIn: Boolean): String {
            val input = calls.sumOf { it.response.usage.totalInput }
            val output = calls.sumOf { it.response.usage.output }
            val estimated = calls.any { it.response.usage.estimated }
            val credits = String.format(Locale.ROOT, "%.3f", calls.sumOf { it.cost.credits })
            val priceKnown = calls.all { it.cost.priceKnown }
            return "case=$case outcome=ok matched=$matched style=${calls.last().style} input=$input output=$output estimated=$estimated " +
                "credits=$credits priceKnown=$priceKnown millis=$millis${if (standIn) " standin=on" else ""}"
        }

        /**
         * A search's answer: how many results it gave, how many of them have a summary, its tokens and its credits. It
         * matched when there is a result and no summary holds a rest of a citation, such as a wrong offset leaves.
         */
        internal fun searchLine(reply: WebSearchReply, millis: Long, standIn: Boolean): String {
            val end = "input=${reply.usage?.totalInput ?: 0} output=${reply.usage?.output ?: 0} " +
                "credits=${String.format(Locale.ROOT, "%.3f", reply.cost?.credits ?: 0.0)} priceKnown=${reply.cost?.priceKnown ?: true} " +
                "millis=$millis${if (standIn) " standin=on" else ""}"
            return when (val outcome = reply.outcome) {
                is WebSearchOutcome.Failed ->
                    "case=search outcome=failed error=${outcome.failure} cause=${outcome.error?.toString()?.replace(" ", "") ?: "none"} $end"
                is WebSearchOutcome.Found -> {
                    val summaries = outcome.results.map { it.summary }.filter { it.isNotEmpty() }
                    val matched = outcome.results.isNotEmpty() && summaries.none { "](" in it || "://" in it }
                    "case=search outcome=ok matched=$matched results=${outcome.results.size} summaries=${summaries.size} $end"
                }
            }
        }

        /**
         * The answer of `provider-standin`: whether the stand-in runs, the kind of the default profile (none, copilot or
         * other), the number of Copilot profiles, the default profile's ID, which Kestrel makes at random and which holds
         * nothing secret (`id=none` without a default profile), and whether its credential is stored: present, missing,
         * or none for a profile that has no credential or for no default profile ([credentialStored] is null then).
         */
        internal fun standInAnswer(on: Boolean, setting: ProvidersSetting, credentialStored: Boolean?): String {
            val profile = setting.defaultProfile
            val kind = when {
                profile == null -> "none"
                profile.providerId == CatalogLoader.COPILOT -> "copilot"
                else -> "other"
            }
            val credential = when (credentialStored) {
                null -> "none"
                true -> "present"
                false -> "missing"
            }
            return "standin=${if (on) "on" else "off"} profile=$kind copilot=${setting.profiles.count { it.providerId == CatalogLoader.COPILOT }} " +
                "id=${profile?.id ?: "none"} credential=$credential"
        }

        private val lock = Any()

        @Volatile
        private var running = false

        @Volatile
        private var outcome: String? = null

        @Volatile
        private var standIn: ProviderStandIn? = null

        @Volatile
        private var standInLease: AutoCloseable? = null
        private const val EXTRA_RESULT = "result"
        private const val EXTRA_ON = "on"
        private const val EXTRA_CASE = "case"
        private const val EXTRA_MODEL = "model"
        private const val EXTRA_HEADERS = "headers"
        private const val EXTRA_MESSAGES_PATH = "messagesPath"
        private const val SETTING_WAIT_MILLIS = 5_000L
    }
}
