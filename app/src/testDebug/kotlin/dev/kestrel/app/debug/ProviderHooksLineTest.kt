package dev.kestrel.app.debug

import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.Usage
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.cost.Cost
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.search.WebSearchFailure
import dev.kestrel.providers.search.WebSearchOutcome
import dev.kestrel.providers.search.WebSearchReply
import dev.kestrel.providers.search.WebSearchResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** The answer of the hook provider-live: a case's line counts every call of the case, as the spending does (design D20). */
class ProviderHooksLineTest {
    private fun call(usage: Usage, credits: Double, priceKnown: Boolean, style: RequestStyle) = PricedResponse(
        ChatResponse(ChatMessage.Assistant(listOf(AssistantPart.Text("test"))), StopReason.END, usage, "test-model"),
        Cost(usd = credits * 0.04, credits = credits, estimated = usage.estimated, priceKnown = priceKnown, planUsage = true),
        style,
    )

    @Test
    fun theToolCasesLineAddsUpBothCalls() {
        val first = call(Usage(input = 100, output = 5, cacheRead = 20), credits = 0.010, priceKnown = true, style = RequestStyle.RESPONSES)
        val last = call(Usage(input = 130, output = 7, estimated = true), credits = 0.020, priceKnown = false, style = RequestStyle.ANTHROPIC)

        assertEquals(
            "case=tool outcome=ok matched=true style=ANTHROPIC input=250 output=12 estimated=true credits=0.030 priceKnown=false millis=900 standin=on",
            ProviderHooks.line("tool", true, listOf(first, last), 900, standIn = true),
        )
    }

    @Test
    fun theSearchCasesLineGivesCountsAndTheFailureButNoWordOfAResult() {
        fun found(summary: String) = WebSearchReply(
            WebSearchOutcome.Found(listOf(WebSearchResult("Title", "https://a.example/", summary), WebSearchResult("Other", "https://b.example/", ""))),
            "gpt-6-luna", Usage(input = 100, output = 5, cacheRead = 20), Cost(0.001, 0.1, estimated = false, priceKnown = true, planUsage = false),
        )

        assertEquals(
            "case=search outcome=ok matched=true results=2 summaries=1 input=120 output=5 credits=0.100 priceKnown=true millis=900",
            ProviderHooks.searchLine(found("A page."), 900, standIn = false),
        )
        assertEquals(
            "case=search outcome=ok matched=false results=2 summaries=1 input=120 output=5 credits=0.100 priceKnown=true millis=900 standin=on",
            ProviderHooks.searchLine(found("A page. ([a.example](https://a.example/)"), 900, standIn = true),
        )
        assertEquals(
            "case=search outcome=failed error=REFUSED cause=QuotaOrPolicy(status=403,code=null) input=0 output=0 credits=0.000 priceKnown=true millis=900",
            ProviderHooks.searchLine(WebSearchReply(WebSearchOutcome.Failed(WebSearchFailure.REFUSED, ProviderError.QuotaOrPolicy(403))), 900, standIn = false),
        )
    }
}
