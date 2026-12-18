package dev.kestrel.app.debug

import dev.kestrel.providers.copilot.CopilotModels
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.http.NoAuth
import dev.kestrel.providers.http.ProviderHttp
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CopilotCatalogueCaseTest {
    @Test
    fun oneCatalogueGetReportsTheSelectedPublicIdsPathsAndPolicyWithoutOtherAccountData() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val rows = """{"data":[
                {"id":"claude-opus-5.5","model_picker_enabled":true,"policy":{"state":"disabled","terms":"private terms"},
                 "supported_endpoints":["/v1/messages","/chat/completions","https://private.invalid"]},
                {"id":"claude-sonnet-5.5-20261101","name":"Claude Sonnet 5.5","model_picker_enabled":true,"supported_endpoints":["/chat/completions"]},
                {"id":"private-id","name":"GPT-6 Luna","model_picker_enabled":false,"policy":{"state":"private-state"}},
                {"id":"not-a-probe","model_picker_enabled":true,"supported_endpoints":["/responses"]}
            ]}"""
            server.enqueue(MockResponse.Builder().body(rows).build())
            val models = CopilotModels(ProviderHttp(OkHttpClient()), server.url("/"), NoAuth, emptyMap())
            val cached = listOf(DiscoveredModel("claude-sonnet-5.5", "Claude Sonnet 5.5"))
            assertEquals(
                "case=catalogue outcome=ok opus.cached=none opus.id=claude-opus-5.5 opus.picker=true opus.policy=disabled " +
                    "opus.http=/v1/messages,/chat/completions opus.selected=none opus.cachedWindow=none opus.window=none opus.cachedPrompt=none opus.limits=none " +
                    "sonnet.cached=claude-sonnet-5.5 sonnet.id=claude-sonnet-5.5-20261101 sonnet.picker=true sonnet.policy=absent " +
                    "sonnet.http=/chat/completions sonnet.selected=/chat/completions sonnet.cachedWindow=unknown sonnet.window=unknown sonnet.cachedPrompt=unknown sonnet.limits=none " +
                    "gpt.cached=none gpt.id=redacted gpt.picker=false gpt.policy=unknown gpt.http=none gpt.selected=none " +
                    "gpt.cachedWindow=none gpt.window=none gpt.cachedPrompt=none gpt.limits=none",
                CopilotCatalogueCase.run(models, cached),
            )
            assertEquals(1, server.requestCount)
            val call = server.takeRequest()
            assertEquals("GET", call.method)
            assertEquals("/models", call.url.encodedPath)
        }
    }

    // The window and the prompt limit that Kestrel stored with the profile's list, the window that the list gives now, and
    // every number of the row's `capabilities.limits` by its field's name, so that a limit under another field shows (plan 9A,
    // the budget).
    @Test
    fun theCatalogueReportsEachProbesStoredAndListedWindowAndTheNumbersOfItsLimits() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val rows = """{"data":[
                {"id":"gpt-6-luna","name":"GPT-6 Luna","model_picker_enabled":true,"supported_endpoints":["/responses"],
                 "capabilities":{"type":"chat","supports":{"streaming":true,"tool_calls":true},"limits":{"max_prompt_tokens":272000,
                 "max_context_window_tokens":400000,"max_output_tokens":128000,"vision":{"max_prompt_images":1},"note":"words"}}}
            ]}"""
            server.enqueue(MockResponse.Builder().body(rows).build())
            val models = CopilotModels(ProviderHttp(OkHttpClient()), server.url("/"), NoAuth, emptyMap())
            val cached = listOf(DiscoveredModel("gpt-6-luna", "GPT-6 Luna", contextWindow = 1_050_000, promptLimit = 272_000))
            val answer = CopilotCatalogueCase.run(models, cached)
            assertTrue(
                answer,
                answer.endsWith(
                    " gpt.cachedWindow=1050000 gpt.window=400000 gpt.cachedPrompt=272000 " +
                        "gpt.limits=max_prompt_tokens:272000,max_context_window_tokens:400000,max_output_tokens:128000",
                ),
            )
        }
    }
}
