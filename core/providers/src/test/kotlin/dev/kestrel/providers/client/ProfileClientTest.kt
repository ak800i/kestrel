package dev.kestrel.providers.client

import dev.kestrel.providers.catalog.AuthMethod
import dev.kestrel.providers.catalog.LocalServerKind
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.catalog.ToolMode
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatAdapter
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.ModelTarget
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.ToolSpec
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.cost.Price
import dev.kestrel.providers.http.NoAuth
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.http.ProviderException
import dev.kestrel.providers.http.RequestMeta
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.profiles.ProvidersSetting
import dev.kestrel.providers.search.WebSearch
import dev.kestrel.providers.search.WebSearchAnswer
import dev.kestrel.providers.search.WebSearchFailure
import dev.kestrel.providers.search.WebSearchOutcome
import dev.kestrel.providers.search.WebSearchReply
import dev.kestrel.providers.search.WebSearchResult
import dev.kestrel.providers.signin.SignInFixtures.catalog
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.coroutines.cancellation.CancellationException

/** ProfileClient's limit per attempt, its retries, its checks before a request, and its cost (design D4, D11, D14, D17). */
@OptIn(ExperimentalCoroutinesApi::class)
class ProfileClientTest {
    private val request = ChatRequest("You are a test.", listOf(ChatMessage.User(listOf(Part.Text("Hi")))), maxOutputTokens = 100)
    private val answer = ChatResponse(ChatMessage.Assistant(listOf(AssistantPart.Text("OK"))), StopReason.END, Usage(1_000, 500), "test-model")
    private val spent = mutableListOf<Triple<String, Double, Long>>()
    private val calls = mutableListOf<Long>()

    private fun profile(provider: String = "anthropic", choice: String = "apiKey", method: AuthMethod = AuthMethod.API_KEY, base: String? = null) =
        Profile(
            "test-profile", "Test", provider, choice, method, "test-credential", baseUrl = base,
            localServer = if (base != null) LocalServerKind.OLLAMA else null,
            lightweight = ProfileModel("test-model", price = Price(input = 1.0, output = 2.0)),
            versatile = ProfileModel("test-model"),
        )

    private fun target(base: String = "https://api.anthropic.com") =
        ModelTarget("anthropic", RequestStyle.ANTHROPIC, base.toHttpUrl(), ModelEntry("test-model", "Test model"), auth = NoAuth)

    /** An adapter that runs one step per call, in order; each step answers, throws or waits. */
    private fun TestScope.adapter(vararg steps: suspend () -> ChatResponse) = object : ChatAdapter {
        private var next = 0

        override suspend fun complete(request: ChatRequest, target: ModelTarget): ChatResponse {
            calls += currentTime
            return steps[next++]()
        }
    }

    private fun client(
        profile: Profile,
        adapter: ChatAdapter,
        applied: MutableStateFlow<ProvidersSetting?> = MutableStateFlow(ProvidersSetting(listOf(profile))),
        target: ModelTarget = target(),
        lan: Boolean = true,
        limits: PlanLimits = NoLimits,
    ) = ProfileClient(
        profile, catalog, applied, { _, _ -> target }, { adapter }, { lan },
        spend = { id, _, credits, tokens -> spent += Triple(id, credits, tokens) }, limits = limits, clock = { 1_800_000_000_000L },
    )

    private object NoLimits : PlanLimits {
        override fun reached(profileId: String) = Unit

        override fun cleared(profileId: String) = Unit
    }

    private suspend fun errorOf(block: suspend () -> Unit): ProviderError =
        try {
            block()
            fail("expected a ProviderException")
            throw AssertionError()
        } catch (e: ProviderException) {
            e.error
        }

    @Test
    fun anAnswerIsPricedAndItsCreditsAndTokensAreAdded() = runTest {
        val priced = client(profile(), adapter({ answer })).complete(ModelRole.LIGHTWEIGHT, request)

        // 1,000 input tokens at $1 and 500 output tokens at $2 per million: $0.002, which is 0.2 credits.
        assertEquals(0.002, priced.cost.usd, 1e-9)
        assertEquals(0.2, priced.cost.credits, 1e-9)
        assertEquals(RequestStyle.ANTHROPIC, priced.style)
        assertEquals("test-profile", spent.single().first)
        assertEquals(0.2, spent.single().second, 1e-9)
        assertEquals(1_500L, spent.single().third)
    }

    @Test
    fun onlyAModelSpecificCopilotRefusalMarksTheModelUnavailableForThisClient() = runTest {
        val copilot = profile("github-copilot", "github-copilot", AuthMethod.DEVICE_CODE)
        val target = target().copy(providerId = copilot.providerId)
        val notFound = ProviderError.BadRequest(404, null)
        val transport = adapter(
            { throw ProviderException(notFound) },
            { throw ProviderException(ProviderError.BadRequest(400, "model_not_supported")) },
            { answer },
        )
        val client = client(copilot, transport, target = target)
        assertEquals(notFound, errorOf { client.complete(ModelRole.LIGHTWEIGHT, request) })
        repeat(2) { assertEquals(ProviderError.ModelUnavailable, errorOf { client.complete(ModelRole.LIGHTWEIGHT, request) }) }
        assertEquals(2, calls.size)
        assertEquals(answer, client(copilot, transport, target = target).complete(ModelRole.LIGHTWEIGHT, request).response)
    }

    // Spec 10.6: every provider's documented code for a model that does not exist, but no other refusal.
    @Test
    fun aProvidersOwnCodeForAMissingModelIsTold() = runTest {
        suspend fun told(error: ProviderError) = errorOf { client(profile(), adapter({ throw ProviderException(error) })).complete(ModelRole.LIGHTWEIGHT, request) }
        val missing = listOf(
            ProviderError.BadRequest(404, "model_not_found"), ProviderError.BadRequest(404, "not_found_error"), ProviderError.BadRequest(404, "NOT_FOUND"),
            ProviderError.BadRequest(404, "ResourceNotFoundException"), ProviderError.QuotaOrPolicy(403, "model_not_found"),
        )
        val other = listOf(
            ProviderError.BadRequest(404, null), ProviderError.BadRequest(400, "not_found_error"), ProviderError.BadRequest(400, "invalid_request_error"),
            ProviderError.QuotaOrPolicy(403, null),
        )

        assertEquals(missing.map { ProviderError.ModelUnavailable }, missing.map { told(it) })
        assertEquals(other, other.map { told(it) })
    }

    // Spec 22.2.6; plan 8B: a client whose roles hold another of the profile's models sends every request to that model
    // and prices it as that model, while the stored profile's roles stay as they are.
    @Test
    fun aClientWithRolesSendsEachRequestToTheirModelAndPricesItAsThatModel() = runTest {
        val pinned = ProfileModel("pinned-model", price = Price(input = 10.0, output = 20.0))
        val sent = mutableListOf<String>()
        val recording = object : ChatAdapter {
            override suspend fun complete(request: ChatRequest, target: ModelTarget): ChatResponse {
                sent += target.model.id
                return answer
            }
        }
        val stored = profile()
        val client = ProfileClient(
            stored, catalog, MutableStateFlow(ProvidersSetting(listOf(stored))),
            { current, role -> target().copy(model = ModelEntry(current.model(role).id, "Model")) }, { recording }, { true },
            spend = { id, _, credits, tokens -> spent += Triple(id, credits, tokens) }, limits = NoLimits, clock = { 1_800_000_000_000L },
        ).withRoles { current -> current.copy(lightweight = pinned, versatile = pinned) }

        val light = client.complete(ModelRole.LIGHTWEIGHT, request)
        client.complete(ModelRole.VERSATILE, request)

        assertEquals(listOf("pinned-model", "pinned-model"), sent)
        // 1,000 input tokens at $10 and 500 output tokens at $20 per million: $0.02, the pinned model's price.
        assertEquals(0.02, light.cost.usd, 1e-9)
        assertEquals("test-model", client.profile.lightweight.id)
    }

    /** A search with [model], whose calls run [answer]; it records the model that each target names. */
    private class FakeSearch(private val model: ProfileModel?, private val answer: suspend () -> WebSearchAnswer) : WebSearch {
        val sent = mutableListOf<String>()

        override suspend fun model(profile: Profile): ProfileModel? = model

        override suspend fun search(query: String, target: ModelTarget, meta: RequestMeta): WebSearchAnswer {
            sent += target.sentModelId
            return answer()
        }
    }

    private fun searching(search: WebSearch?): ProfileClient {
        val stored = profile()
        return ProfileClient(
            stored, catalog, MutableStateFlow(ProvidersSetting(listOf(stored))),
            { current, role -> target().copy(model = ModelEntry(current.model(role).id, "Model"), sentModelId = current.model(role).id) }, { error("no chat request") }, { true },
            spend = { id, _, credits, tokens -> spent += Triple(id, credits, tokens) }, limits = NoLimits, clock = { 1_800_000_000_000L }, webSearch = search,
        )
    }

    @Test
    fun aSearchRunsWithTheSearchsModelAlsoUnderAPinAndCountsItsCostEvenWithoutResults() = runTest {
        val found = WebSearchOutcome.Found(listOf(WebSearchResult("Page", "https://a.example/", "A summary.")))
        val pinned = ProfileModel("pinned-model", price = Price(input = 10.0, output = 20.0))
        val model = ProfileModel("search-model", price = Price(input = 1.0, output = 2.0))
        for (outcome in listOf(found, WebSearchOutcome.Failed(WebSearchFailure.NOT_SEARCHED))) {
            spent.clear()
            val search = FakeSearch(model) { WebSearchAnswer(outcome, Usage(1_000, 500)) }

            val reply = searching(search).withRoles { it.copy(lightweight = pinned, versatile = pinned) }.search("test")

            assertEquals(outcome, reply.outcome)
            assertEquals("search-model", reply.modelId)
            assertEquals(Usage(1_000, 500), reply.usage)
            assertEquals(0.2, reply.cost!!.credits, 1e-9)
            assertEquals(listOf("search-model"), search.sent)
            assertEquals(1_500L, spent.single().third)
        }
    }

    @Test
    fun onlyAProfileWhoseProviderNamesASearchModelHasASearch() = runTest {
        val without = FakeSearch(null) { error("no search") }

        assertTrue(searching(FakeSearch(ProfileModel("search-model")) { error("not called") }).hasWebSearch())
        for (search in listOf(null, without)) {
            assertEquals(false, searching(search).hasWebSearch())
            val outcome = searching(search).search("test").outcome as WebSearchOutcome.Failed
            assertEquals(WebSearchFailure.NOT_AVAILABLE, outcome.failure)
        }
        assertEquals(emptyList<String>(), without.sent)
    }

    @Test
    fun aSearchThatFailsOrTakesTooLongIsNotTriedAgainAndCostsNothing() = runTest {
        val slow = FakeSearch(ProfileModel("search-model")) { awaitCancellation() }
        assertEquals(WebSearchReply(WebSearchOutcome.Failed(WebSearchFailure.TIMED_OUT)), searching(slow).search("test"))
        assertEquals(30_000L, currentTime)
        assertEquals(1, slow.sent.size)

        for ((error, failure) in listOf(
            ProviderError.QuotaOrPolicy(403) to WebSearchFailure.REFUSED,
            ProviderError.BadRequest(400, null) to WebSearchFailure.REFUSED,
            ProviderError.RateLimited(null) to WebSearchFailure.REFUSED,
            ProviderError.Timeout to WebSearchFailure.TIMED_OUT,
            ProviderError.ServerError(503) to WebSearchFailure.UNREACHABLE,
            ProviderError.Malformed to WebSearchFailure.UNREADABLE,
        )) {
            val search = FakeSearch(ProfileModel("search-model")) { throw ProviderException(error) }
            assertEquals(WebSearchReply(WebSearchOutcome.Failed(failure, error)), searching(search).search("test"))
            assertEquals(1, search.sent.size)
        }
        assertEquals(30_000L, currentTime)
        assertEquals(emptyList<Triple<String, Double, Long>>(), spent)
    }

    @Test
    fun aSpendingThatCannotBeWrittenIsReportedByItsClassAndTheAnswerIsReturned() = runTest {
        val reported = mutableListOf<Throwable>()
        val client = ProfileClient(
            profile(), catalog, MutableStateFlow(ProvidersSetting(listOf(profile()))), { _, _ -> target() }, { adapter({ answer }) }, { true },
            spend = { _, _, _, _ -> throw java.security.KeyStoreException("test: the Keystore failed") }, limits = NoLimits,
            report = { _, e -> reported += e },
        )

        val priced = client.complete(ModelRole.LIGHTWEIGHT, request)

        assertEquals(answer, priced.response)
        assertEquals(listOf(java.security.KeyStoreException::class), reported.map { it::class })
    }

    @Test
    fun anAttemptThatRunsOutOfTimeIsATimeoutAndIsTriedAgainAfterOneSecond() = runTest {
        val priced = client(profile(), adapter({ delay(31_000); answer }, { answer })).complete(ModelRole.LIGHTWEIGHT, request)

        assertEquals(answer, priced.response)
        assertEquals(listOf(0L, 31_000L), calls)
    }

    @Test
    fun aServerErrorIsTriedTwiceAfterOneAndThreeSecondsAndThenFails() = runTest {
        val failing: suspend () -> ChatResponse = { throw ProviderException(ProviderError.ServerError(503)) }

        val error = errorOf { client(profile(), adapter(failing, failing, failing)).complete(ModelRole.LIGHTWEIGHT, request) }

        assertEquals(ProviderError.ServerError(503), error)
        assertEquals(listOf(0L, 1_000L, 4_000L), calls)
    }

    @Test
    fun aRetryAfterOfAtMostTenSecondsIsWaitedForAndALongerOneFailsAtOnce() = runTest {
        val short: suspend () -> ChatResponse = { throw ProviderException(ProviderError.RateLimited(8_000)) }
        val long: suspend () -> ChatResponse = { throw ProviderException(ProviderError.RateLimited(11_000, "rate_limit")) }

        client(profile(), adapter(short, { answer })).complete(ModelRole.LIGHTWEIGHT, request)
        val error = errorOf { client(profile(), adapter(long)).complete(ModelRole.LIGHTWEIGHT, request) }

        assertEquals(ProviderError.RateLimited(11_000, "rate_limit"), error)
        assertEquals(listOf(0L, 8_000L, 8_000L), calls)
    }

    @Test
    fun theChatGptPlansUsageLimitIsNotRetriedAndHoldsUntilALaterCallWorks() = runTest {
        val plan = profile("openai", "chatgpt-plan", AuthMethod.BROWSER)
        val applied = MutableStateFlow<ProvidersSetting?>(ProvidersSetting(listOf(plan)))
        val limit = ProviderError.QuotaOrPolicy(429, "subscription_sharing_usage_limit_exceeded")
        val adapter = adapter({ throw ProviderException(limit) }, { answer })
        val repository = ProvidersRepository(MutableStateFlow(applied.value), applied) { profile, limits ->
            client(profile, adapter, applied, limits = limits)
        }

        assertEquals(limit, errorOf { repository.client("test-profile")!!.complete(ModelRole.LIGHTWEIGHT, request) })
        assertEquals(setOf("test-profile"), repository.planLimitReached.value)
        assertEquals(1, calls.size)
        val priced = repository.client("test-profile")!!.complete(ModelRole.LIGHTWEIGHT, request)
        assertEquals(emptySet<String>(), repository.planLimitReached.value)
        // The plan pays for its requests, so they count tokens but no credits (design D14).
        assertTrue(priced.cost.planUsage)
        assertEquals(0.0, spent.single().second, 0.0)
        assertEquals(1_500L, spent.single().third)
    }

    @Test
    fun aCancelledCallerGetsACancellationException() = runTest {
        val call = async { client(profile(), adapter({ awaitCancellation() })).complete(ModelRole.LIGHTWEIGHT, request) }
        runCurrent()

        call.cancel()

        try {
            call.await()
            fail("expected a CancellationException")
        } catch (e: CancellationException) {
            assertEquals(1, calls.size)
        }
    }

    @Test
    fun aSwitchedOffSignInFailsAtOnce() = runTest {
        val xai = profile("xai", "xai-oauth", AuthMethod.DEVICE_CODE)

        val error = errorOf { client(xai, adapter({ answer })).complete(ModelRole.LIGHTWEIGHT, request) }

        assertEquals(ProviderError.SignInSwitchedOff("xai"), error)
        assertEquals(0, calls.size)
    }

    @Test
    fun aProfileWhoseSignInChoiceTheCatalogNoLongerHasAsksForANewSignIn() = runTest {
        val gone = profile("github-copilot", "github-copilot-removed", AuthMethod.DEVICE_CODE)

        val error = errorOf { client(gone, adapter({ answer })).complete(ModelRole.LIGHTWEIGHT, request) }

        assertEquals(ProviderError.SignInExpired("github-copilot"), error)
        assertEquals(0, calls.size)
    }

    @Test
    fun aServerOnTheOwnersNetworkNeedsThePermissionAndOneOnThePhoneDoesNot() = runTest {
        val lan = profile("ollama", "ollama-server", AuthMethod.SERVER_ADDRESS, base = "http://192.168.1.20:11434")
        val phone = profile("ollama", "ollama-server", AuthMethod.SERVER_ADDRESS, base = "http://127.0.0.1:11434")

        val error = errorOf { client(lan, adapter({ answer }), target = target("http://192.168.1.20:11434"), lan = false).complete(ModelRole.LIGHTWEIGHT, request) }
        client(phone, adapter({ answer }), target = target("http://127.0.0.1:11434"), lan = false).complete(ModelRole.LIGHTWEIGHT, request)

        assertEquals(ProviderError.LocalNetworkNotAllowed, error)
        assertEquals(1, calls.size)
    }

    @Test
    fun theClientWaitsUntilTheAllowlistHoldsTheProfileAndFailsAfterFiveSeconds() = runTest {
        val applied = MutableStateFlow<ProvidersSetting?>(null)
        val call = async { client(profile(), adapter({ answer }), applied).complete(ModelRole.LIGHTWEIGHT, request) }
        advanceTimeBy(2_000)
        applied.value = ProvidersSetting(listOf(profile()))
        assertEquals(answer, call.await().response)

        val error = errorOf { client(profile(), adapter({ answer }), MutableStateFlow(ProvidersSetting())).complete(ModelRole.LIGHTWEIGHT, request) }
        assertEquals(ProviderError.NotAllowed, error)
        assertEquals(listOf(2_000L), calls)

        // A stored profile that gained a host, as after a new Copilot base, is in the applied setting once the allowlist holds
        // its hosts, and the call resolves the profile as the applied setting holds it, not as the client was made with.
        val moved = profile().copy(discoveredHosts = listOf("api.example.com"))
        val resolved = mutableListOf<Profile>()
        val later = adapter({ answer })
        ProfileClient(
            profile(), catalog, MutableStateFlow(ProvidersSetting(listOf(moved))), { found, _ -> target().also { resolved += found } }, { later },
            { true }, spend = { _, _, _, _ -> }, limits = NoLimits,
        ).complete(ModelRole.LIGHTWEIGHT, request)
        assertEquals(listOf(moved), resolved)
    }

    @Test
    fun theDefaultClientIsNullOnlyWithoutADefaultProfile() {
        val with = MutableStateFlow<ProvidersSetting?>(ProvidersSetting(listOf(profile()), defaultProfileId = "test-profile"))
        val without = MutableStateFlow<ProvidersSetting?>(ProvidersSetting(listOf(profile())))

        assertEquals("test-profile", ProvidersRepository(with, with) { p, l -> client(p, NeverAdapter, limits = l) }.defaultClient()?.profile?.id)
        assertEquals(null, ProvidersRepository(without, without) { p, l -> client(p, NeverAdapter, limits = l) }.defaultClient())
    }

    @Test
    fun aKeptClientFollowsTheOwnersEditsOfTheProfilesHostsAndPrice() = runTest {
        val before = profile().copy(discoveredHosts = listOf("api.example.com"))
        val after = profile().copy(discoveredHosts = listOf("api2.example.com"), lightweight = ProfileModel("test-model", price = Price(input = 2.0, output = 4.0)))
        val applied = MutableStateFlow<ProvidersSetting?>(ProvidersSetting(listOf(after)))
        val resolved = mutableListOf<Profile>()
        val later = adapter({ answer })

        val priced = ProfileClient(
            before, catalog, applied, { found, _ -> target().also { resolved += found } }, { later }, { true },
            spend = { id, _, credits, tokens -> spent += Triple(id, credits, tokens) }, limits = NoLimits, clock = { 1_800_000_000_000L },
        ).complete(ModelRole.LIGHTWEIGHT, request)

        // The edited profile no longer has the old host, so the client neither waits for it nor prices with the old price.
        assertEquals(listOf(after), resolved)
        assertEquals(listOf(0L), calls)
        assertEquals(0.4, priced.cost.credits, 1e-9)
        assertEquals(0.4, spent.single().second, 1e-9)
    }

    @Test
    fun aModelWithJsonActionsGetsItsToolsThroughJsonActions() = runTest {
        val tool = ToolSpec(
            "open_app", "Opens an app.",
            Json.parseToJsonElement("""{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}""") as JsonObject,
        )
        val received = mutableListOf<ChatRequest>()
        val adapter = object : ChatAdapter {
            override suspend fun complete(request: ChatRequest, target: ModelTarget): ChatResponse {
                received += request
                return answer.copy(message = ChatMessage.Assistant(listOf(AssistantPart.Text("""{"tool":"open_app","arguments":{"name":"Clock"}}"""))))
            }
        }
        val json = target().copy(model = ModelEntry("test-model", "Test model", toolMode = ToolMode.JSON))

        val priced = client(profile(), adapter, target = json).complete(ModelRole.LIGHTWEIGHT, request.copy(tools = listOf(tool)))

        assertEquals(emptyList<ToolSpec>(), received.single().tools)
        assertTrue(received.single().jsonSchema != null)
        assertEquals(StopReason.TOOL_CALL, priced.response.stop)
        assertEquals("open_app", (priced.response.message.parts.single() as AssistantPart.ToolCall).name)
    }

    @Test
    fun resolvingTheTargetHasTheLimitOfOneAttempt() = runTest {
        val never = adapter({ answer })
        val slow = ProfileClient(
            profile(), catalog, MutableStateFlow(ProvidersSetting(listOf(profile()))), { _, _ -> delay(31_000); target() }, { never }, { true },
            spend = { _, _, _, _ -> }, limits = NoLimits,
        )

        assertEquals(ProviderError.Timeout, errorOf { slow.complete(ModelRole.LIGHTWEIGHT, request) })
        assertEquals(30_000L, currentTime)
        assertEquals(0, calls.size)
    }

    @Test
    fun aPaidAnswerIsAddedToTheSpendingAlsoWhenTheCallerStopsMeanwhile() = runTest {
        val added = mutableListOf<Double>()
        val client = ProfileClient(
            profile(), catalog, MutableStateFlow(ProvidersSetting(listOf(profile()))), { _, _ -> target() }, { adapter({ answer }) }, { true },
            spend = { _, _, credits, _ -> delay(1_000); added += credits }, limits = NoLimits, clock = { 1_800_000_000_000L },
        )
        val call = async { client.complete(ModelRole.LIGHTWEIGHT, request) }
        advanceTimeBy(500)

        call.cancel()
        advanceUntilIdle()

        assertTrue(call.isCancelled)
        assertEquals(listOf(0.2), added)
    }

    @Test
    fun theLocalNetworkPermissionIsCheckedBeforeEachAttempt() = runTest {
        val lan = profile("ollama", "ollama-server", AuthMethod.SERVER_ADDRESS, base = "http://192.168.1.20:11434")
        var allowed = true
        val failing: suspend () -> ChatResponse = {
            // The owner takes the permission back while the first attempt fails.
            allowed = false
            throw ProviderException(ProviderError.ServerError(503))
        }
        val client = ProfileClient(
            lan, catalog, MutableStateFlow(ProvidersSetting(listOf(lan))), { _, _ -> target("http://192.168.1.20:11434") }, { adapter(failing, { answer }) },
            { allowed }, spend = { _, _, _, _ -> }, limits = NoLimits,
        )

        assertEquals(ProviderError.LocalNetworkNotAllowed, errorOf { client.complete(ModelRole.LIGHTWEIGHT, request) })
        assertEquals(1, calls.size)
    }

    private object NeverAdapter : ChatAdapter {
        override suspend fun complete(request: ChatRequest, target: ModelTarget): ChatResponse = error("not called")
    }
}
