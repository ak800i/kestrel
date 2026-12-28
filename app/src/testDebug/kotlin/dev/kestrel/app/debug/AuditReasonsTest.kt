package dev.kestrel.app.debug

import dev.kestrel.agent.loop.AuditEvidence
import dev.kestrel.agent.loop.CompletionAudits
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.Usage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** The evaluation's record of why the completion audit rejected a claim: Kestrel's own words only, never a value. */
class AuditReasonsTest {
    private val request = CompletionAudits.request(AuditEvidence("Read Ana's message", "Ana: door code 4711", emptyList(), emptyList(), "4711", "It is 4711."))

    @Before
    fun begin() = AuditReasons.begin()

    private fun answer(verdict: String, reason: String, vararg missing: String) = ChatResponse(
        ChatMessage.Assistant(
            listOf(
                AssistantPart.ToolCall(
                    "a1", CompletionAudits.TOOL,
                    JsonObject(mapOf("verdict" to JsonPrimitive(verdict), "reason" to JsonPrimitive(reason), "missing" to JsonArray(missing.map(::JsonPrimitive)))),
                ),
            ),
        ),
        StopReason.TOOL_CALL, Usage(0, 0), "m",
    )

    @Test
    fun aRejectionKeepsOnlyTheWordsOfTheAuditsOwnRules() {
        AuditReasons.note(request, answer("rejected", "The spoken summary does not convey the answer: Ana's door code is 4711.", "the code 4711 of step 3"))

        assertEquals("the_spoken_summary_does_not_convey_the_answer_*_is_*;the_*_of_step_3", AuditReasons.line())
    }

    @Test
    fun onlyRejectionsOfThisRunAreKept() {
        AuditReasons.note(request, answer("accepted", "The summary is supported."))
        assertNull(AuditReasons.line())
        AuditReasons.note(request, answer("rejected", "The summary omits items."))
        AuditReasons.note(request.copy(tools = emptyList()), answer("rejected", "The answer is wrong."))
        assertEquals("the_summary_omits_items", AuditReasons.line())
        AuditReasons.begin()
        assertNull(AuditReasons.line())
    }
}
