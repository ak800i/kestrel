package dev.kestrel.conversation.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.transcript.BeforeTestMode
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.CostUnit
import dev.kestrel.agent.transcript.DecisionAnswer
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.InputPart
import dev.kestrel.agent.transcript.InputPartKind
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.ModelCall
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.ThinkingKind
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.SafetyRule
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.Deflater

/** The transcript's stored form and its bounds (spec 22.2.3; plan 8A). */
class TranscriptCodecTest {
    private val run = "0123456789abcdef0123456789abcdef"

    private fun result(body: String) = TranscriptEvent.Run(
        TurnEvent.ResultSent(run, "call-1", 1, 1, "tap", CallStatus.DONE, "Result (step 1): tapped \"Send\" (Button) → another screen.", body, screenshot = false, actionMillis = 120),
    )

    @Test
    fun everyKindReadsBackFromItsDetailsAndItsSummaryHoldsWhatARowShows() {
        val events = listOf(
            TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, "Пошаљи Мили поруку", InputChannel.VOICE),
            TranscriptEvent.KestrelLine(KestrelLineKind.SAID, "On it."),
            TranscriptEvent.Run(TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.RESUME_RESTART, "Copilot", "light", "versatile")),
            TranscriptEvent.Run(TurnEvent.RunInput(run, listOf(InputPart(InputPartKind.TASK, "The owner's task: \"x\""), InputPart(InputPartKind.FIRST_OBSERVATION, "Observation 1")))),
            result("Observation 2 · App: Viber"),
            TranscriptEvent.Run(TurnEvent.RunEnded(run, EndReason.FINISHED, handedToAgent = false, requests = 2, steps = 1, workMillis = 3_000, elapsedMillis = 4_000, credits = 0.2, usage = TokenUsage.NONE)),
            // Plan 8C: a row says whose instructions arrived after which step.
            TranscriptEvent.Run(TurnEvent.GuidanceArrived(run, 2, "The owner's instructions (instructions/a.instructions.md):\n  A", listOf(GuidanceReference("instructions/a.instructions.md", "r1")))),
        )

        for (event in events) {
            val encoded = TranscriptCodec.encode(event)
            val decoded = TranscriptCodec.details(encoded.details)!!
            assertEquals(event, decoded.event)
            assertEquals(0, decoded.cut)
        }
        val started = TranscriptCodec.summary(TranscriptCodec.encode(events[2]).summary)!!
        assertEquals(RunKind.AGENT to RunCause.RESUME_RESTART, started.runKind to started.cause)
        val sent = TranscriptCodec.summary(TranscriptCodec.encode(events[4]).summary)!!
        assertEquals(listOf("tap", "call-1"), listOf(sent.tool, sent.call))
        assertEquals(CallStatus.DONE, sent.status)
        assertEquals("Result (step 1): tapped \"Send\" (Button) → another screen.", sent.text)
        assertEquals(120L, sent.millis)
        val arrived = TranscriptCodec.summary(TranscriptCodec.encode(events[6]).summary)!!
        assertEquals(2 to listOf(GuidanceReference("instructions/a.instructions.md", "r1")), arrived.afterStep to arrived.references)
        assertEquals(EventKind.GUIDANCE_ARRIVED, events[6].kind)
    }

    // Plan 8B: a summary holds what a collapsed row and a turn's footer show: a run's choice and cost unit, a request's
    // model name, a response's tools in their order and a run's models; the encoding gives the same summary from memory.
    @Test
    fun aSummaryHoldsTheChoiceTheModelsAndTheToolsAndTheEncodingGivesItFromMemory() {
        val usage = TokenUsage(1_000, 50, 500, 0, 0, estimated = false)
        val events = listOf(
            TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.COMMAND, "Copilot", "light", "versatile", choice = RunChoice.PINNED, cost = CostUnit.DOLLARS),
            TurnEvent.RequestSent(run, 1, 1, ModelRole.LIGHTWEIGHT, "gpt-6-luna", name = "GPT-6 Luna"),
            TurnEvent.ResponseReceived(
                run, 1, 900, null, ThinkingKind.NONE, null,
                listOf(ModelCall("c1", "tap", buildJsonObject {}), ModelCall("c2", "say", buildJsonObject {})),
                null, StopReason.TOOL_CALL, usage, 0.3, 0.003, costEstimated = false, hidden = false,
            ),
            TurnEvent.RunEnded(run, EndReason.FINISHED, false, 1, 1, 2_000, 2_500, 0.3, usage, models = listOf("GPT-6 Luna", "Claude Sonnet 5.5")),
        ).map(TranscriptEvent::Run)

        val summaries = events.map { TranscriptCodec.encode(it) }.map { encoded ->
            assertEquals(encoded.shown, TranscriptCodec.summary(encoded.summary))
            encoded.shown
        }

        assertEquals(RunChoice.PINNED to CostUnit.DOLLARS, summaries[0].choice to summaries[0].cost)
        assertEquals("GPT-6 Luna" to "gpt-6-luna", summaries[1].modelName to summaries[1].model)
        assertEquals(listOf("tap", "say"), summaries[2].tools)
        assertEquals(listOf("GPT-6 Luna", "Claude Sonnet 5.5"), summaries[3].models)
    }

    // Spec 22.2.3: at most 256 KB of details and 64 KB compressed; the longest texts are shortened until both hold.
    @Test
    fun anEventPastEitherBoundHasItsLongestTextCutAndCountsWhatWasLeftOut() {
        val long = "Observation 2\n" + "[1] Text \"Hello\" @top\n".repeat(20_000)
        val random = Random(1)
        val incompressible = String(CharArray(200_000) { 'a' + random.nextInt(26) })

        for (body in listOf(long, incompressible)) {
            val encoded = TranscriptCodec.encode(result(body))
            val decoded = TranscriptCodec.details(encoded.details)!!
            val kept = ((decoded.event as TranscriptEvent.Run).event as TurnEvent.ResultSent).body!!

            assertTrue(encoded.details.size <= TranscriptCodec.COMPRESSED_BYTES)
            assertTrue(body.startsWith(kept))
            assertEquals(body.length - kept.length, decoded.cut)
            assertEquals(decoded.cut, TranscriptCodec.summary(encoded.summary)!!.cut)
        }
    }

    // Spec 22.2.3: the reader stops inflating at 256 KB, so no stored row can expand without limit.
    @Test
    fun theReaderStopsInflatingAtTheBoundAndDamagedDetailsAreUnreadable() {
        val huge = ByteArray(TranscriptCodec.DETAILS_BYTES + 1) { ' '.code.toByte() }
        val deflater = Deflater()
        deflater.setInput(huge)
        deflater.finish()
        val bomb = ByteArrayOutputStream().apply {
            val buffer = ByteArray(8192)
            while (!deflater.finished()) write(buffer, 0, deflater.deflate(buffer))
        }.toByteArray()
        deflater.end()

        assertNull(TranscriptCodec.details(bomb))
        assertNull(TranscriptCodec.details(byteArrayOf(1, 2, 3)))
    }

    // A summary's text has at most SUMMARY_TEXT characters, the "…" of its cut included, and a text that fits is whole.
    @Test
    fun aSummaryCutsItsTextAndOneThatDoesNotDecodeIsNone() {
        val summary = TranscriptCodec.summary(TranscriptCodec.encode(TranscriptEvent.KestrelLine(KestrelLineKind.SAID, "x".repeat(5_000))).summary)!!
        val fits = "y".repeat(TranscriptCodec.SUMMARY_TEXT)

        assertEquals(TranscriptCodec.SUMMARY_TEXT, summary.text!!.length)
        assertTrue(summary.text.endsWith("…"))
        assertEquals(fits, TranscriptCodec.summary(TranscriptCodec.encode(TranscriptEvent.KestrelLine(KestrelLineKind.SAID, fits)).summary)!!.text)
        assertNull(TranscriptCodec.summary("not json".encodeToByteArray()))
    }

    // Plan 8A: the lines and the summary store every kind by a fixed word of its own, never by its name in the code, each in a
    // field of its type, so that a collapsed row can name a line's kind, its channel, a failure and a message without the
    // event's details; the summary's text is only ever text.
    @Test
    fun theLinesAndTheSummaryStoreTheirKindsByFixedWords() {
        val json = Json { encodeDefaults = true }
        assertEquals(
            """{"type":"owner-line","line":"too-late","text":"x","channel":"voice"}""",
            json.encodeToString(TranscriptEvent.serializer(), TranscriptEvent.OwnerLine(OwnerLineKind.TOO_LATE, "x", InputChannel.VOICE)),
        )
        assertEquals(listOf("request", "answered", "steered", "continued", "too-late"), OwnerLineKind.entries.map { it.wire })
        assertEquals(listOf("said", "asked", "note", "answer"), KestrelLineKind.entries.map { it.wire })

        fun stored(event: TranscriptEvent) = json.encodeToString(TurnSummary.serializer(), TurnSummary.of(event, cut = 0))
        val owner = stored(TranscriptEvent.OwnerLine(OwnerLineKind.TOO_LATE, "x", InputChannel.VOICE))
        assertTrue(owner.contains(""""ownerLine":"too-late"""") && owner.contains(""""channel":"voice""""))
        assertTrue(stored(TranscriptEvent.KestrelLine(KestrelLineKind.ASKED, "x")).contains(""""kestrelLine":"asked""""))
        assertTrue(stored(TranscriptEvent.Run(TurnEvent.RunEnded(run, EndReason.FAILED_BY_MODEL, false, 1, 1, 10, 10, 0.0, TokenUsage.NONE))).contains(""""end":"failed-by-model""""))
        val failed = TurnSummary.of(TranscriptEvent.Run(TurnEvent.RequestFailed(run, 2, RequestFailure.CANCELLED)), cut = 0)
        assertTrue(json.encodeToString(TurnSummary.serializer(), failed).contains(""""failure":"cancelled""""))
        assertNull(failed.text)
        val reprompt = TurnSummary.of(TranscriptEvent.Run(TurnEvent.MessageSent(run, 1, MessageKind.REPROMPT, "Answer with one call.")), cut = 0)
        assertTrue(json.encodeToString(TurnSummary.serializer(), reprompt).contains(""""message":"reprompt""""))
        assertEquals("Answer with one call.", reprompt.text)
        assertEquals(TurnSummary(ownerLine = OwnerLineKind.TOO_LATE, channel = InputChannel.VOICE, text = "x"), TranscriptCodec.summary(owner.encodeToByteArray()))
    }

    // Spec 22.2.2 and 22.8.1 (plan 8E): a turn's suggestions are stored by their ids under the fixed word "suggested".
    @Test
    fun aTurnsSuggestionsAreStoredByTheirIds() {
        val json = Json { encodeDefaults = true }
        val event = TranscriptEvent.Suggested(listOf("s1", "s2"))

        val encoded = TranscriptCodec.encode(event)

        assertEquals(EventKind.SUGGESTED, event.kind)
        assertEquals("suggested", event.kind.wire)
        assertTrue(json.encodeToString(TranscriptEvent.serializer(), event).contains("\"type\":\"suggested\""))
        assertEquals(listOf("s1", "s2"), TranscriptCodec.summary(encoded.summary)!!.suggestions)
        assertEquals(event, TranscriptCodec.details(encoded.details)!!.event)
    }

    // Plan 8C's amendment of 2026-12-02: a decided call stores the rule that decided it by its fixed word, in its details and
    // its summary, and a call decided before the rule was recorded reads back without one.
    @Test
    fun aDecidedCallStoresItsRuleByItsFixedWord() {
        val decided = TranscriptEvent.Run(TurnEvent.CallDecided(run, "call-1", 1, "tap", "sending", DecisionKind.CONFIRM, "Send it?", DecisionAnswer.NO, SafetyRule.ALLOWANCE))
        val encoded = TranscriptCodec.encode(decided)
        val json = Json { encodeDefaults = true }

        assertEquals(decided, TranscriptCodec.details(encoded.details)!!.event)
        assertEquals(SafetyRule.ALLOWANCE, TranscriptCodec.summary(encoded.summary)!!.rule)
        assertTrue(json.encodeToString(TurnSummary.serializer(), TurnSummary.of(decided, cut = 0)).contains(""""rule":"allowance""""))
        // The stored form of a call decided before the rule was recorded has no "rule" at all.
        val unruled = TranscriptEvent.Run((decided.event as TurnEvent.CallDecided).copy(rule = null))
        val before = json.encodeToString(TranscriptEvent.serializer(), unruled).replace(""","rule":null""", "")
        assertTrue(before, !before.contains("rule"))
        assertEquals(unruled, json.decodeFromString(TranscriptEvent.serializer(), before))
    }

    // Plan 8F's amendment of 2026-12-04: a call whose decision test mode changed stores the decision and rule before it by
    // their fixed words, in its details and its summary; one that test mode did not change stores none.
    @Test
    fun aDecidedCallStoresTheDecisionBeforeTestModeByItsFixedWords() {
        val blocked = TranscriptEvent.Run(
            TurnEvent.CallDecided(
                run, "call-1", 1, "open_url", "sending", DecisionKind.BLOCK, "Test mode", null, SafetyRule.TEST_MODE,
                BeforeTestMode(DecisionKind.CONFIRM, SafetyRule.ALLOWANCE),
            ),
        )
        val encoded = TranscriptCodec.encode(blocked)
        val json = Json { encodeDefaults = true }

        assertEquals(blocked, TranscriptCodec.details(encoded.details)!!.event)
        assertEquals(BeforeTestMode(DecisionKind.CONFIRM, SafetyRule.ALLOWANCE), TranscriptCodec.summary(encoded.summary)!!.before)
        assertTrue(json.encodeToString(TurnSummary.serializer(), TurnSummary.of(blocked, cut = 0)).contains(""""before":{"decision":"confirm","rule":"allowance"}"""))
        val asked = TranscriptEvent.Run(TurnEvent.CallDecided(run, "call-1", 1, "tap", "sending", DecisionKind.CONFIRM, "Send it?", DecisionAnswer.NO, SafetyRule.ALLOWANCE))
        assertEquals(null, TranscriptCodec.summary(TranscriptCodec.encode(asked).summary)!!.before)
    }

    // Plan 8A: each field of a summary has one meaning: a step's number is never a run's count of steps, and a run's
    // models, its requests, its hand-over, a reply's stop and its cost in dollars and whether it was estimated are their own.
    @Test
    fun eachFieldOfASummaryMeansOneThing() {
        val started = TurnSummary.of(TranscriptEvent.Run(TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.COMMAND, "copilot", "light", "versatile")), cut = 0)
        assertEquals(listOf("copilot", "light", "versatile"), listOf(started.provider, started.lightweight, started.versatile))
        assertNull(started.model)

        val sent = TurnSummary.of(TranscriptEvent.Run(TurnEvent.RequestSent(run, 3, 2, ModelRole.VERSATILE, "versatile")), cut = 0)
        assertEquals(Triple(3, 2, ModelRole.VERSATILE), Triple(sent.request, sent.step, sent.role))
        assertEquals("versatile", sent.model)

        val usage = TokenUsage(input = 100, output = 20, cacheRead = 50, cacheWrite = 0, reasoning = 0, estimated = true)
        val received = TurnSummary.of(
            TranscriptEvent.Run(
                TurnEvent.ResponseReceived(
                    run, 3, 900, "x", ThinkingKind.NONE, null, emptyList(), null, StopReason.TOOL_CALL, usage, credits = 0.3, usd = 0.01,
                    costEstimated = true, hidden = false,
                ),
            ),
            cut = 0,
        )
        assertEquals(StopReason.TOOL_CALL, received.stop)
        assertEquals(listOf(0.3, 0.01), listOf(received.credits, received.usd))
        assertEquals(listOf(100L, 20L, 50L), listOf(received.inputTokens, received.outputTokens, received.cachedTokens))
        assertTrue(received.costEstimated && received.tokensEstimated)

        val ended = TurnSummary.of(TranscriptEvent.Run(TurnEvent.RunEnded(run, null, handedToAgent = true, requests = 4, steps = 3, workMillis = 5_000, elapsedMillis = 9_000, credits = 0.0, usage = TokenUsage.NONE)), cut = 0)
        assertEquals(listOf(4, 3), listOf(ended.requests, ended.steps))
        assertEquals(5_000L, ended.millis)
        assertTrue(ended.handedToAgent)
        assertNull(ended.step)

        val message = TurnSummary.of(TranscriptEvent.Run(TurnEvent.MessageSent(run, 2, MessageKind.STEERING, "Also Mila.")), cut = 0)
        assertEquals(2, message.afterStep)
        assertNull(message.step)
    }

    // Plan 8A: an event of many medium texts past its bounds has all its long texts cut to one length, the longest that
    // fits, found by a binary search over the lengths in about log2 of the longest text's length encodings, not one text
    // and one encoding at a time.
    @Test
    fun manyMediumTextsAreCutToTheLongestLengthThatFitsInAFewEncodings() {
        val random = Random(3)
        val parts = List(1_000) { InputPart(InputPartKind.FACTS, String(CharArray(1_000) { 'a' + random.nextInt(16) })) }
        val input = TranscriptEvent.Run(TurnEvent.RunInput(run, parts))
        // Whether the details fitted, by the length of the longest text that each encoding held.
        val fitted = mutableMapOf<Int, Boolean>()
        var encodings = 0

        val encoded = TranscriptCodec.encode(input) { element, cut ->
            encodings++
            TranscriptCodec.compressed(element, cut).also { details -> element?.let { fitted[longest(it)] = details != null } }
        }

        assertTrue(encoded.details.size <= TranscriptCodec.COMPRESSED_BYTES)
        val decoded = TranscriptCodec.details(encoded.details)!!
        val kept = ((decoded.event as TranscriptEvent.Run).event as TurnEvent.RunInput).parts
        assertEquals(1, kept.map { it.text.length }.distinct().size)
        assertTrue(kept.first().text.length >= 64)
        assertTrue(parts.zip(kept).all { (part, cut) -> part.text.startsWith(cut.text) })
        assertEquals(parts.sumOf { it.text.length } - kept.sumOf { it.text.length }, decoded.cut)
        assertTrue("$encodings encodings", encodings <= Int.SIZE_BITS - Integer.numberOfLeadingZeros(1_000) + 2)
        val length = kept.first().text.length
        assertEquals(true to false, fitted[length] to fitted[length + 1])
    }

    private fun longest(element: JsonElement): Int = when (element) {
        is JsonObject -> element.values.maxOfOrNull(::longest) ?: 0
        is JsonArray -> element.maxOfOrNull(::longest) ?: 0
        is JsonPrimitive -> if (element.isString) element.content.length else 0
    }

    // Plan 8A: a cut never splits a surrogate pair, so a kept text is always the start of the text as it was.
    @Test
    fun aCutNeverSplitsASurrogatePair() {
        for (body in listOf("🙂".repeat(100_000), "x" + "🙂".repeat(100_000))) {
            val encoded = TranscriptCodec.encode(result(body))
            val kept = ((TranscriptCodec.details(encoded.details)!!.event as TranscriptEvent.Run).event as TurnEvent.ResultSent).body!!

            assertTrue(kept.length < body.length)
            assertTrue(body.startsWith(kept))
            assertTrue(!Character.isHighSurrogate(kept.last()))
        }
    }

    // Plan 8A: an event that does not fit even with its texts cut to 64 characters keeps its summary, and its details say
    // only that they were too large, so that it never costs the events of its batch.
    @Test
    fun anEventThatCannotBeCutKeepsItsSummaryAndItsDetailsSayTheyWereTooLarge() {
        val random = Random(2)
        val parts = List(20_000) { InputPart(InputPartKind.FACTS, String(CharArray(50) { 'a' + random.nextInt(26) })) }
        val input = TranscriptEvent.Run(TurnEvent.RunInput("run-1", parts))

        val encoded = TranscriptCodec.encode(input)

        assertTrue(encoded.details.size <= TranscriptCodec.COMPRESSED_BYTES)
        val decoded = TranscriptCodec.details(encoded.details)!!
        assertNull(decoded.event)
        assertEquals(TurnSummary.of(input, decoded.cut), TranscriptCodec.summary(encoded.summary))
    }
}
