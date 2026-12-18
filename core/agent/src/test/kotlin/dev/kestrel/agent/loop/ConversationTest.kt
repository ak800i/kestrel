package dev.kestrel.agent.loop

import dev.kestrel.agent.DataResultText
import dev.kestrel.agent.MemoryCounts
import dev.kestrel.agent.loop.HistoryBudget.Stage
import dev.kestrel.agent.observe.Observation
import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.observe.ObservationInput
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.OcrLine
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.tools.Tools
import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.ChatRequests
import dev.kestrel.providers.chat.ImageType
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.ReasoningLevel
import dev.kestrel.providers.chat.ReasoningState
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.ToolChoice
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationTest {
    private val vault = Vault()
    private val redactor = Redactor(vault)
    private val builder = ObservationBuilder(redactor, AgentFreeApps(), Quoting.OFF)

    private fun chat(title: String, vararg messages: String, focused: Boolean = false): ScreenSnapshot = ScreenBuilder.screen("com.viber.voip") {
        text(title, 100, viewId = "toolbar_title")
        messages.forEachIndexed { index, message -> text(message, 400 + index * 130) }
        field("Type a message…", "", 2100, focused = focused)
    }

    // A screen of fifteen long messages, so that its observation outweighs a step's call, result line and summary.
    private fun page(step: Int): ScreenSnapshot = ScreenBuilder.screen("com.viber.voip") {
        text("Ana Petrović", 100, viewId = "toolbar_title")
        for (row in 0 until 15) text("Message $step.$row: " + "the plan for the trip ".repeat(3), 240 + row * 120)
        field("Type a message…", "", 2100)
    }

    // A screen whose picture has no text in the tree, for look_closer's OCR lines.
    private fun picture(): ScreenSnapshot = ScreenBuilder.screen("com.viber.voip") {
        text("Photo", 100, viewId = "toolbar_title")
        image(300)
    }

    private fun observe(step: Int, snapshot: ScreenSnapshot, previous: Observation? = null, last: String? = null, ocr: List<OcrLine> = emptyList()): Observation =
        builder.build(ObservationInput(step, snapshot, "Viber", last = last, previous = previous, ocr = ocr))

    private fun conversation(
        first: Observation,
        signedThinking: Boolean = false,
        context: String? = "Facts the owner saved: none.",
    ) = Conversation(
        system = "SYSTEM PROMPT",
        tools = Tools.ALL,
        context = context?.let { Redacted.of(redactor, it) },
        task = Redacted.of(redactor, "Send Ana a Viber message"),
        first = first,
        taskId = "task-1-0a1b2c3d",
        signedThinking = signedThinking,
    )

    private fun reply(id: String, vararg extra: AssistantPart): ChatMessage.Assistant =
        ChatMessage.Assistant(extra.toList() + AssistantPart.ToolCall(id, Tools.TAP, buildJsonObject { put("target", 3) }))

    private fun tapStep(number: Int, observation: Observation, vararg extra: AssistantPart, screenshot: Part.Image? = null) = Step(
        number = number,
        reply = reply("call-$number", *extra),
        results = listOf(ResultText("call-$number", Tools.TAP, Redacted.kestrel(TAP_RESULT))),
        observedCall = "call-$number",
        observation = observation,
        summary = Redacted.kestrel(tapSummary(number)),
        screenshot = screenshot,
    )

    private fun tapSummary(number: Int) = "Step $number: tapped \"Ana\" (row) in Viber → another screen."

    // A data tool's step: its result line with its lines below it, which are a fact (plan 9A, decision 1).
    private fun dataStep(number: Int, lines: List<DataLine>, from: String = "2026-11-21"): Step {
        val id = "data-$number"
        return Step(
            number = number,
            reply = ChatMessage.Assistant(listOf(AssistantPart.ToolCall(id, Tools.LIST_EVENTS, buildJsonObject { put("from", from) }))),
            results = listOf(ResultText(id, Tools.LIST_EVENTS, Redacted.kestrel(dataResult(lines.size)))),
            observedCall = id,
            data = DataResultText.of(DataResult.Ok(lines), redactor, Quoting.OFF),
            summary = Redacted.kestrel("Step $number: list_events → ${lines.size} items."),
        )
    }

    private fun dataResult(count: Int) = "Result: list_events → ok ($count items)."

    private fun meetings(step: Int, count: Int = 4): List<DataLine> = (1..count).map { index ->
        val hour = "%02d".format(7 + index)
        DataLine(
            "event · 2026-11-21 $hour:00 to $hour:45",
            listOf(DataField("title", "Meeting $step.$index about the plan for the trip"), DataField("calendar", "Work")),
        )
    }

    // A look_closer step: its observation, with what OCR read, is a fact (plan 9A, decision 1).
    private fun lookStep(number: Int, observation: Observation): Step {
        val id = "look-$number"
        return Step(
            number = number,
            reply = ChatMessage.Assistant(listOf(AssistantPart.ToolCall(id, Tools.LOOK_CLOSER, buildJsonObject { put("reason", "read the picture") }))),
            results = listOf(ResultText(id, Tools.LOOK_CLOSER, Redacted.kestrel(LOOK_RESULT))),
            observedCall = id,
            observation = observation,
            summary = Redacted.kestrel("Step $number: look_closer read 3 lines."),
        )
    }

    private fun ocr(vararg texts: String): List<OcrLine> =
        texts.mapIndexed { index, text -> OcrLine(text, IntRect(60, 310 + index * 30, 600, 335 + index * 30), 0.95) }

    // A step whose call loaded a skill's text, which has no shrunk form (spec 22.6.2; plan 9A, decision 1).
    private fun skillStep(number: Int, text: String): Step {
        val id = "skill-$number"
        return Step(
            number = number,
            reply = ChatMessage.Assistant(listOf(AssistantPart.ToolCall(id, Tools.SKILL, buildJsonObject { put("name", "Trip plans") }))),
            results = listOf(ResultText(id, Tools.SKILL, Redacted.kestrel("Result (step $number): $SKILL_LOADED\n$text"))),
            summary = Redacted.kestrel("Step $number: $SKILL_LOADED"),
        )
    }

    // A budget that holds anything that these tests send, so that nothing is compacted.
    private fun large(conversation: Conversation) = HistoryBudget(1_000_000, null, conversation.fixedTokens)

    // A budget one token below the request that the conversation would send now, so that the request compacts.
    private fun tight(conversation: Conversation, step: Int) =
        HistoryBudget(RequestTokens.of(request(conversation, step)) - 1, null, conversation.fixedTokens)

    private fun request(conversation: Conversation, step: Int, budget: HistoryBudget = large(conversation)): ChatRequest =
        conversation.request(ToolChoice.REQUIRED, null, step, budget)!!.also { ChatRequests.check(it) }

    private fun text(message: ChatMessage): String = when (message) {
        is ChatMessage.User -> message.parts.joinToString("|") { if (it is Part.Text) it.text else "IMAGE" }
        is ChatMessage.Assistant -> "ASSISTANT"
        is ChatMessage.ToolResult -> message.text
    }

    private fun texts(request: ChatRequest): List<String> = request.messages.map(::text)

    private fun signed(reply: ChatMessage.Assistant) = reply.parts.any { it is AssistantPart.Reasoning && it.state.style == RequestStyle.ANTHROPIC }

    @Test
    fun theFirstRequestHasTheTaskTheFirstObservationAndTheFixedParts() {
        val first = observe(1, chat("Chats", "Ana Petrović"))
        val conversation = conversation(first)
        val request = request(conversation, step = 1)

        assertEquals("SYSTEM PROMPT", request.system)
        assertEquals(Tools.ALL, request.tools)
        assertEquals("Facts the owner saved: none.", request.context)
        assertEquals(listOf("Send Ana a Viber message", first.text), texts(request))
        assertEquals(0, request.cacheAfter)
        assertEquals(ToolChoice.REQUIRED, request.toolChoice)
        assertEquals(Conversation.MAX_OUTPUT_TOKENS, request.maxOutputTokens)
        assertEquals(Conversation.CACHE_KEY, request.cacheKey)
        assertEquals("task-1-0a1b2c3d", request.meta.taskId)
        assertFalse(request.meta.agentStep)
        // The fixed part: the tools, the system prompt, the context and the task message, by the requests' one count.
        assertEquals(RequestTokens.of(request) - RequestTokens.of(request.messages[1]), conversation.fixedTokens)
    }

    // Spec 22.2.1: a request names the steps whose observation it carried as their one-line summary (0 is the run's first
    // observation), so that the screen can say when a step was shrunk; under the budget, none is.
    @Test
    fun theConversationNamesTheStepsThatItsRequestCarriesShrunk() {
        val observations = mutableListOf(observe(1, chat("Chats", "Ana Petrović")))
        val conversation = conversation(observations[0])
        for (step in 1..3) {
            observations += observe(step + 1, chat("Ana Petrović", "Hi", "Message $step"), observations.last())
            conversation.add(tapStep(step, observations.last()))
        }
        request(conversation, 4)
        assertEquals(emptyList<Int>(), conversation.shrunkSteps)

        request(conversation, 4, tight(conversation, 4))

        assertEquals(listOf(0, 1), conversation.shrunkSteps)
        assertEquals(emptyList<Int>(), conversation.leftOutSteps)
    }

    @Test
    fun laterStepsAreAgentStepsAndKeepTheirReasoningLevel() {
        val first = observe(1, chat("Chats", "Ana Petrović"))
        val conversation = conversation(first)
        conversation.add(tapStep(1, observe(2, chat("Ana Petrović", "Hi"), first)))

        val request = conversation.request(ToolChoice.AUTO, ReasoningLevel.LOW, step = 2, budget = large(conversation))!!

        assertTrue(request.meta.agentStep)
        assertEquals(ToolChoice.AUTO, request.toolChoice)
        assertEquals(ReasoningLevel.LOW, request.reasoning)
    }

    // Plan 9A, Task 5, behaviour 1: under the budget every step's observation and data lines stay in full; an observation
    // is relabelled once, when the next one arrives, with (n) in its lines, its Focus and its Last line, while a [n] in
    // quoted text stays.
    @Test
    fun underTheBudgetEveryStepStaysInFullAndEachEarlierObservationIsRelabelledOnce() {
        val observations = mutableListOf(observe(1, chat("Chats", "Ana Petrović")))
        val conversation = conversation(observations[0])
        val data = mutableListOf<Step>()
        for (step in 1..10) {
            if (step % 3 == 0) {
                data += dataStep(step, meetings(step)).also(conversation::add)
            } else {
                val screen = chat("Ana Petrović", "See [7] below", "Message $step", focused = true)
                observations += observe(step + 1, screen, observations.last(), last = "tapped [3] \"Ana [3]\" (row) → another screen")
                conversation.add(tapStep(step, observations.last()))
            }
        }

        val texts = texts(request(conversation, 11))

        assertEquals(emptyList<Int>(), conversation.shrunkSteps)
        assertNull(conversation.compactedAt)
        assertEquals(observations[0].earlier(), texts[1])
        for (observation in observations.subList(1, observations.size - 1)) assertTrue(texts.contains(TAP_RESULT + "\n" + observation.earlier()))
        assertTrue(texts.contains(TAP_RESULT + "\n" + observations.last().text))
        for (step in data) assertTrue(texts.contains(dataResult(4) + "\n" + step.data!!.text))
        val earlier = observations[observations.size - 2].earlier()
        assertTrue(earlier, earlier.startsWith("Earlier screen (step 9); its numbers are no longer valid."))
        assertTrue(earlier, Regex("Focus: \\(\\d+\\)").containsMatchIn(earlier))
        assertTrue(earlier, earlier.contains("Last: tapped (3) \"Ana [3]\" (row) → another screen"))
        assertTrue(earlier, earlier.contains("\"See [7] below\""))
        assertFalse(earlier, Regex("(?m)^\\[\\d+]").containsMatchIn(earlier))
    }

    // Behaviour 2: a new step changes only the previous newest observation, which is relabelled, and appends its own
    // messages; cacheAfter is the last message before the newest observation's step.
    @Test
    fun eachRequestIsThePreviousOneWithOnlyThePreviousNewestRelabelledAndTheNewStepAppended() {
        val observations = mutableListOf(observe(1, chat("Chats", "Ana Petrović")))
        val conversation = conversation(observations[0])
        var before = request(conversation, 1)
        assertEquals(0, before.cacheAfter)
        for (step in 1..9) {
            val tap = step % 3 != 0
            if (tap) {
                observations += observe(step + 1, chat("Ana Petrović", "Message $step"), observations.last())
                conversation.add(tapStep(step, observations.last()))
            } else {
                conversation.add(dataStep(step, meetings(step)))
            }

            val now = request(conversation, step + 1)

            assertEquals(before.messages.size + 2, now.messages.size)
            val changed = before.messages.indices.filter { before.messages[it] != now.messages[it] }
            val relabelled = if (tap) listOf(before.messages.indexOfLast { text(it).endsWith(observations[observations.size - 2].text) }) else emptyList()
            assertEquals("step $step", relabelled, changed)
            val newest = now.messages.indexOfLast { text(it).endsWith(observations.last().text) }
            assertEquals("step $step", newest - 2, now.cacheAfter)
            before = now
        }
    }

    // Behaviour 3: a screenshot goes with its step only; an owner's message is no step, and from the next step on the
    // screenshot is one line.
    @Test
    fun aScreenshotGoesWithItsStepAndIsALineFromTheNextStepOn() {
        val first = observe(1, chat("Chats", "Ana Petrović"))
        val second = observe(2, chat("Ana Petrović", "Hi"), first)
        val third = observe(3, chat("Ana Petrović", "Hi", "Bye"), second)
        val conversation = conversation(first)
        conversation.add(tapStep(1, second, screenshot = Part.Image(ImageType.JPEG, byteArrayOf(1, 2, 3))))
        assertEquals("IMAGE", texts(request(conversation, 2))[4])
        conversation.addOwnerMessage(1, Redacted.kestrel("The owner added (typed) at step 1: \"Also Mila\""))
        assertEquals("IMAGE", texts(request(conversation, 2))[4])

        conversation.add(tapStep(2, third))
        val request = request(conversation, 3)

        assertEquals("(The screenshot of step 1 was here.)", texts(request)[4])
        assertFalse(request.messages.any { message -> message is ChatMessage.User && message.parts.any { it is Part.Image } })
        assertEquals(emptyList<Int>(), conversation.shrunkSteps)
    }

    // Behaviour 4: past the budget, the oldest earlier screens shrink first, down to the fixed part and half the room; the
    // data lines and a look_closer step's observation are facts and stay, and so do the newest observation and the step
    // before it.
    @Test
    fun aCompactionShrinksTheOldestEarlierScreensFirstDownToHalfTheRoom() {
        val observations = mutableListOf(observe(1, page(0)))
        val conversation = conversation(observations[0])
        val data = dataStep(1, meetings(1)).also(conversation::add)
        val look = observe(2, picture(), observations.last(), ocr = ocr("Alarm 8:50", "Alarm 13:30", "Alarm 21:00"))
        observations += look
        conversation.add(lookStep(2, look))
        for (step in 3..8) {
            observations += observe(step + 1, page(step), observations.last())
            conversation.add(tapStep(step, observations.last()))
        }
        val budget = tight(conversation, 9)

        val request = request(conversation, 9, budget)

        val texts = texts(request)
        assertEquals(budget.tokens, conversation.compactedAt)
        assertTrue(RequestTokens.of(request) <= budget.lowWater(Stage.SCREENS))
        assertTrue(texts.contains(dataResult(4) + "\n" + data.data!!.text))
        assertTrue(look.earlier(), look.earlier().contains("Alarm 13:30"))
        assertTrue(texts.contains(LOOK_RESULT + "\n" + look.earlier()))
        assertTrue(texts.contains(TAP_RESULT + "\n" + observations.last().text))
        assertTrue(texts.contains(TAP_RESULT + "\n" + observations[observations.size - 2].earlier()))
        val shrunk = conversation.shrunkSteps
        assertTrue("$shrunk", shrunk.size >= 2)
        assertEquals(listOf(0) + (3 until 3 + shrunk.size - 1), shrunk)
        assertEquals(emptyList<Int>(), conversation.leftOutSteps)
    }

    // Behaviour 5: when every earlier screen has shrunk and the request still holds more than half the room, the oldest
    // facts shrink, down to three quarters of the room and no further.
    @Test
    fun thenTheOldestFactsShrinkDownToThreeQuartersOfTheRoomAndNoFurther() {
        val observations = mutableListOf(observe(1, chat("Chats", "Ana Petrović")))
        val conversation = conversation(observations[0])
        val facts = (1..6).map { step -> dataStep(step, meetings(step, count = 12)).also(conversation::add) }
        for (step in 7..8) {
            observations += observe(step + 1, chat("Ana Petrović", "Message $step"), observations.last())
            conversation.add(tapStep(step, observations.last()))
        }
        val budget = tight(conversation, 9)

        val request = request(conversation, 9, budget)

        val tokens = RequestTokens.of(request)
        assertEquals(budget.tokens, conversation.compactedAt)
        assertTrue("$tokens", tokens > budget.lowWater(Stage.SCREENS) && tokens <= budget.lowWater(Stage.FACTS))
        val shrunk = conversation.shrunkSteps
        assertTrue("$shrunk", shrunk.size in 2..6)
        assertEquals(listOf(0) + (1 until shrunk.size), shrunk)
        assertTrue(texts(request).contains(dataResult(12) + "\n" + facts.last().data!!.text))
        assertEquals(emptyList<Int>(), conversation.leftOutSteps)
    }

    // Plan 9A, Task 7, behaviour 9: the working memory's counts. A compaction shrinks the first screen and the oldest facts;
    // reading one of those facts again by the same tool with the same arguments counts that fact once, however often, and
    // each step that brings the shrunk first screen again counts; a fact or a screen that is still in full counts nothing.
    @Test
    fun theMemoryCountsTheFactsAndScreensThatTheRunReadAgainAfterTheyShrank() {
        val observations = mutableListOf(observe(1, chat("Chats", "Ana Petrović")))
        val conversation = conversation(observations[0])
        val days = (1..6).map { "2026-11-%02d".format(20 + it) }
        days.forEachIndexed { index, day -> conversation.add(dataStep(index + 1, meetings(index + 1, count = 12), from = day)) }
        for (step in 7..8) {
            observations += observe(step + 1, chat("Ana Petrović", "Message $step"), observations.last())
            conversation.add(tapStep(step, observations.last()))
        }
        request(conversation, 9, tight(conversation, 9))
        val shrunk = conversation.shrunkSteps
        assertEquals(MemoryCounts(compactions = 1, factsShrunk = shrunk.size - 1), conversation.memory)

        conversation.add(dataStep(9, meetings(1, count = 12), from = days.last()))
        conversation.add(dataStep(10, meetings(1, count = 12), from = days.first()))
        conversation.add(dataStep(11, meetings(1, count = 12), from = days.first()))
        observations += observe(13, chat("Ana Petrović", "Message 8"), observations.last())
        conversation.add(tapStep(12, observations.last()))
        observations += observe(14, chat("Chats", "Ana Petrović"), observations.last())
        conversation.add(tapStep(13, observations.last()))
        conversation.add(tapStep(14, observe(15, chat("Chats", "Ana Petrović"), observations.last())))

        assertEquals(MemoryCounts(compactions = 1, factsShrunk = shrunk.size - 1, factsReread = 1, screensReopenedAfterShrink = 2), conversation.memory)
    }

    // Behaviour 6: then the oldest steps are left out whole, down to half the room, a skill step's text with its step and
    // never shrunk before; owner messages, guidance messages and the newest two steps stay; when even they do not fit, there
    // is no request.
    @Test
    fun thenTheOldestStepsAreLeftOutWholeButNeverTheMessagesOrTheNewestTwoSteps() {
        val observations = mutableListOf(observe(1, page(0)))
        val conversation = conversation(observations[0])
        val skill = "Skill \"Trip plans\": " + "Ask before booking anything. ".repeat(70)
        conversation.add(skillStep(1, skill))
        val owner = Redacted.kestrel("The owner added (typed) at step 1: \"Also Mila\"")
        conversation.addOwnerMessage(1, owner)
        val guidance = Redacted.kestrel("The owner's instructions for Viber: \"Write in English.\"")
        for (step in 2..6) {
            observations += observe(step + 1, if (step <= 4) page(step) else chat("Ana Petrović", "Message $step"), observations.last())
            conversation.add(tapStep(step, observations.last()))
            if (step == 3) conversation.addGuidance(3, guidance)
        }
        val fixed = conversation.fixedTokens

        // Shrinking the screens suffices: the skill's text has no shrunk form and stays.
        request(conversation, 7, tight(conversation, 7))
        assertTrue(texts(request(conversation, 7)).any { skill in it })
        assertTrue(conversation.holdsStep(1))
        assertEquals(emptyList<Int>(), conversation.leftOutSteps)

        val budget = HistoryBudget(fixed + (RequestTokens.of(request(conversation, 7)) - fixed) * 3 / 5, null, fixed)
        val request = request(conversation, 7, budget)

        val texts = texts(request)
        assertEquals(budget.tokens, conversation.compactedAt)
        assertTrue(RequestTokens.of(request) <= budget.lowWater(Stage.STEPS))
        val left = conversation.leftOutSteps
        assertTrue("$left", left.isNotEmpty())
        assertEquals("(${left.size} earlier steps left out.)", texts[2])
        assertFalse(texts.any { skill in it })
        assertFalse(conversation.holdsStep(1))
        assertTrue(texts.contains(owner.text))
        assertTrue(texts.contains(guidance.text))
        assertTrue(conversation.holdsStep(5) && conversation.holdsStep(6))
        assertTrue(texts.contains(TAP_RESULT + "\n" + observations.last().text))
        assertTrue(texts.contains(TAP_RESULT + "\n" + observations[observations.size - 2].earlier()))

        assertNull(conversation.request(ToolChoice.REQUIRED, null, 7, HistoryBudget(fixed + 100, null, fixed)))
    }

    // Behaviour 7: a compaction removes Claude's signed thinking of the replies up to the last step that it shrank, for
    // signedThinking only; growOnly undoes what no accepted request carried; from then on nothing is rewritten, and a
    // request above the window less the reply is none.
    @Test
    fun aCompactionRemovesTheSignedThinkingOfWhatItShrankAndGrowOnlyStopsEveryRewrite() {
        fun thinking(n: Int) = AssistantPart.Reasoning(ReasoningState(RequestStyle.ANTHROPIC, "anthropic", "claude-sonnet-5-5", JsonPrimitive("sig-$n")))
        val responses = AssistantPart.Reasoning(ReasoningState(RequestStyle.RESPONSES, "openai", "gpt-6-luna", JsonPrimitive("enc")))
        fun built(signedThinking: Boolean): Pair<Conversation, MutableList<Observation>> {
            val observations = mutableListOf(observe(1, page(0)))
            val conversation = conversation(observations[0], signedThinking = signedThinking)
            for (step in 1..6) {
                observations += observe(step + 1, page(step), observations.last())
                val extra = if (step == 1) arrayOf(responses, thinking(step)) else arrayOf(thinking(step))
                conversation.add(tapStep(step, observations.last(), *extra))
            }
            return conversation to observations
        }
        val (conversation, observations) = built(signedThinking = true)
        val accepted = request(conversation, 7)
        observations += observe(8, page(7), observations.last())
        val seventh = tapStep(7, observations.last(), thinking(7))
        conversation.add(seventh)
        val budget = tight(conversation, 8)

        val compacted = request(conversation, 8, budget)

        assertEquals(budget.tokens, conversation.compactedAt)
        val last = conversation.shrunkSteps.max()
        assertTrue("$last", last >= 2)
        val replies = compacted.messages.filterIsInstance<ChatMessage.Assistant>()
        assertEquals((1..7).map { it > last }, replies.map(::signed))
        assertTrue(replies.first().parts.contains(responses))

        conversation.growOnly()
        val retry = request(conversation, 8)
        assertEquals(accepted.messages, retry.messages.take(accepted.messages.size))
        assertEquals(
            listOf(seventh.reply, ChatMessage.ToolResult("call-7", Tools.TAP, TAP_RESULT + "\n" + observations.last().text)),
            retry.messages.drop(accepted.messages.size),
        )
        assertTrue(retry.messages.filterIsInstance<ChatMessage.Assistant>().all(::signed))

        observations += observe(9, page(8), observations.last())
        conversation.add(tapStep(8, observations.last(), thinking(8)))
        val fixed = conversation.fixedTokens
        val grown = request(conversation, 9, HistoryBudget(fixed + 10, null, fixed))
        assertNull(conversation.compactedAt)
        assertTrue(conversation.growsOnly)
        assertEquals(retry.messages, grown.messages.take(retry.messages.size))
        assertNull(conversation.request(ToolChoice.REQUIRED, null, 9, HistoryBudget(fixed + 10, RequestTokens.of(grown) - 1, fixed)))

        val (plain, plainObservations) = built(signedThinking = false)
        plainObservations += observe(8, page(7), plainObservations.last())
        plain.add(tapStep(7, plainObservations.last(), thinking(7)))
        val unsigned = request(plain, 8, tight(plain, 8))
        assertNotNull(plain.compactedAt)
        assertTrue(unsigned.messages.filterIsInstance<ChatMessage.Assistant>().all(::signed))
    }

    // Behaviour 10: a compaction leaves at least a quarter of the room, so that ⌊room ÷ 4 ÷ the largest step⌋ steps of the
    // largest size follow before the next one; a compaction that stopped at the budget itself would compact again at once.
    @Test
    fun aCompactionLeavesAQuarterOfTheRoomForTheNextSteps() {
        val observations = mutableListOf(observe(1, page(0)))
        val conversation = conversation(observations[0])
        fun next(step: Int) {
            observations += observe(step + 1, page(step), observations.last())
            conversation.add(tapStep(step, observations.last()))
        }

        // A step's size once it is an earlier step, whose relabelled observation is the larger form.
        fun size(step: Int) = RequestTokens.of(reply("call-$step")) + ScreenText.tokens(TAP_RESULT + "\n" + observations[step].earlier())
        next(1)
        val largest = size(1) + 20
        val fixed = conversation.fixedTokens
        val budget = HistoryBudget(fixed + 4 * 5 * largest, null, fixed)
        val k = (budget.tokens - fixed) / 4 / largest
        assertTrue("$k", k >= 4)

        var step = 1
        while (conversation.compactedAt == null && step < 40) {
            next(++step)
            request(conversation, step + 1, budget)
        }
        assertNotNull("no compaction in $step steps", conversation.compactedAt)

        repeat(k) {
            next(++step)
            assertTrue(size(step) <= largest)
            request(conversation, step + 1, budget)
            assertNull("step $step", conversation.compactedAt)
        }
    }

    @Test
    fun theReasoningStateStaysWithItsAssistantMessageAfterTheShrink() {
        val observations = mutableListOf(observe(1, page(0)))
        val responses = AssistantPart.Reasoning(ReasoningState(RequestStyle.RESPONSES, "openai", "gpt-6-luna", JsonPrimitive("enc")))
        val conversation = conversation(observations[0], signedThinking = true)
        for (step in 1..3) {
            observations += observe(step + 1, page(step), observations.last())
            conversation.add(if (step == 1) tapStep(step, observations.last(), responses) else tapStep(step, observations.last()))
        }

        val request = request(conversation, 4, tight(conversation, 4))

        assertEquals(listOf(0, 1), conversation.shrunkSteps)
        assertEquals(TAP_RESULT + "\n" + tapSummary(1), texts(request)[3])
        assertEquals(responses, (request.messages[2] as ChatMessage.Assistant).parts.first())
    }

    @Test
    fun aRewriteThatAProviderAcceptedStaysAfterGrowOnly() {
        val observations = mutableListOf(observe(1, chat("Chats", "Ana Petrović")))
        val conversation = conversation(observations[0], signedThinking = true)
        for (step in 1..3) {
            observations += observe(step + 1, chat("Ana Petrović", "Message $step"), observations.last())
            conversation.add(tapStep(step, observations.last()))
        }
        val accepted = request(conversation, 4)
        conversation.add(
            Step(
                4, ChatMessage.Assistant(listOf(AssistantPart.Text("Shall I?"))), emptyList(),
                reprompt = Redacted.kestrel("Reply with exactly one tool call."),
            ),
        )
        val refused = request(conversation, 5)

        conversation.growOnly()

        assertEquals(refused.messages, request(conversation, 5).messages)
        assertEquals(accepted.messages, refused.messages.take(accepted.messages.size))
    }

    @Test
    fun everyCallOfAStepKeepsItsResult() {
        val first = observe(1, chat("Chats", "Ana Petrović"))
        val second = observe(2, chat("Ana Petrović", "Hi"), first)
        val two = ChatMessage.Assistant(
            listOf(
                AssistantPart.ToolCall("a", Tools.TAP, buildJsonObject { put("target", 3) }),
                AssistantPart.ToolCall("b", Tools.BACK, buildJsonObject { put("reason", "x") }),
            ),
        )
        val conversation = conversation(first)
        conversation.add(
            Step(
                number = 1,
                reply = two,
                results = listOf(
                    ResultText("a", Tools.TAP, Redacted.kestrel("Result: tapped.")),
                    ResultText("b", Tools.BACK, Redacted.kestrel("Not run: Kestrel runs one action per step."), failed = true),
                ),
                observedCall = "a",
                observation = second,
                summary = Redacted.kestrel("Step 1: tapped."),
            ),
        )

        val request = request(conversation, 2)
        assertEquals(listOf("a", "b"), request.messages.filterIsInstance<ChatMessage.ToolResult>().map { it.callId })
        assertThrows(IllegalArgumentException::class.java) {
            Step(1, two, listOf(ResultText("a", Tools.TAP, Redacted.kestrel("Result: tapped."))))
        }
    }

    @Test
    fun aReplyWithoutACallGetsItsRepromptAfterIt() {
        val first = observe(1, chat("Chats", "Ana Petrović"))
        val conversation = conversation(first)
        conversation.add(
            Step(
                1, ChatMessage.Assistant(listOf(AssistantPart.Text("Shall I?"))), emptyList(),
                reprompt = Redacted.kestrel("Reply with exactly one tool call."),
            ),
        )

        val request = request(conversation, 2)
        assertEquals(listOf("Send Ana a Viber message", first.text, "ASSISTANT", "Reply with exactly one tool call."), texts(request))
    }

    @Test
    fun anObservationAfterAPauseGoesInAUserMessageAndShrinksToo() {
        val first = observe(1, page(0))
        val second = observe(2, page(1), first)
        val paused = observe(3, page(2), second)
        val conversation = conversation(first)
        conversation.add(tapStep(1, second))
        conversation.addObservation(1, Redacted.kestrel("The task was paused; this is the screen now."), paused)
        assertEquals("The task was paused; this is the screen now.\n" + paused.text, texts(request(conversation, 2))[4])

        val fourth = observe(4, page(3), paused)
        conversation.add(tapStep(2, fourth))
        conversation.add(tapStep(3, observe(5, page(4), fourth)))
        assertEquals("The task was paused; this is the screen now.\n" + paused.earlier(), texts(request(conversation, 4))[4])
        val request = request(conversation, 4, tight(conversation, 4))

        assertEquals(paused.firstScreen().replaceFirst("First screen", "Screen after the pause"), texts(request)[4])
    }

    // Spec 22.6.2 (plan 8C): a step holds its texts while it is in the request; a step that a compaction left out does
    // not, so that skill may load its text again.
    @Test
    fun aStepIsHeldUntilACompactionLeavesItOut() {
        val observations = mutableListOf(observe(1, chat("Chats", "Ana Petrović")))
        val conversation = conversation(observations[0], context = null)
        for (step in 1..8) {
            observations += observe(step + 1, chat("Ana Petrović", "Message $step"), observations.last())
            conversation.add(tapStep(step, observations.last()))
        }
        val fixed = conversation.fixedTokens
        val tokens = RequestTokens.of(request(conversation, 9))
        assertTrue(conversation.holdsStep(1))

        request(conversation, 9, HistoryBudget(fixed + (tokens - fixed) / 3, null, fixed))

        assertTrue(conversation.leftOutSteps.isNotEmpty())
        assertFalse(conversation.holdsStep(1))
        assertTrue(conversation.holdsStep(8))
        assertFalse(conversation.holdsStep(0))
    }

    // Section 11.2: a compaction leaves out the oldest steps whole, a step with the screen after a pause that came with it,
    // also where the step alone reaches the mark, and the requests count each step once. Each budget from half the history's
    // room to three fifths of it compacts a conversation of its own, so that one of them leaves out the first step alone.
    @Test
    fun aStepLeftOutGoesWholeWithTheScreenAfterItsPauseAndCountsOnce() {
        val paused = Redacted.kestrel("The task was paused; this is the screen now.")
        fun built(): Conversation {
            val observations = mutableListOf(observe(1, page(0)))
            val conversation = conversation(observations[0])
            conversation.add(skillStep(1, "Skill \"Trip plans\": " + "Ask before booking anything. ".repeat(70)))
            observations += observe(2, page(1), observations.last())
            conversation.addObservation(1, paused, observations.last())
            for (step in 2..6) {
                observations += observe(step + 1, page(step), observations.last())
                conversation.add(tapStep(step, observations.last()))
            }
            return conversation
        }

        val lefts = (50..60).map { percent ->
            val conversation = built()
            val fixed = conversation.fixedTokens
            val tokens = RequestTokens.of(request(conversation, 7))
            val texts = texts(request(conversation, 7, HistoryBudget(fixed + (tokens - fixed) * percent / 100, null, fixed)))
            val left = conversation.leftOutSteps
            assertEquals("$percent", (1..left.size).toList(), left)
            assertEquals("$percent", emptyList<Int>(), left.filter { it in conversation.shrunkSteps })
            if (left.isNotEmpty()) {
                assertFalse("$percent", texts.any { paused.text in it || "Screen after the pause" in it })
                assertEquals("(${left.size} earlier steps left out.)", texts[2])
            }
            left
        }

        assertTrue("$lefts", listOf(1) in lefts)
    }

    // D54: the newest observation, the step before it and the newest two steps are protected by their step numbers, since
    // the screen after a pause shares its step's number; so after a pause the step before the paused one stays in full too.
    @Test
    fun afterAPauseTheStepBeforeThePausedStepNeverShrinks() {
        val observations = mutableListOf(observe(1, page(0)))
        val conversation = conversation(observations[0])
        for (step in 1..5) {
            observations += observe(step + 1, page(step), observations.last())
            conversation.add(tapStep(step, observations.last()))
        }
        observations += observe(7, page(6), observations.last())
        conversation.addObservation(5, Redacted.kestrel("The task was paused; this is the screen now."), observations.last())
        val fixed = conversation.fixedTokens
        val tokens = RequestTokens.of(request(conversation, 6))

        val texts = texts(request(conversation, 6, HistoryBudget(fixed + (tokens - fixed) * 3 / 5, null, fixed)))

        assertTrue(conversation.shrunkSteps.isNotEmpty())
        assertEquals(emptyList<Int>(), (conversation.shrunkSteps + conversation.leftOutSteps).filter { it >= 4 })
        assertTrue(texts.contains(TAP_RESULT + "\n" + observations[4].earlier()))
        assertTrue(texts.contains(TAP_RESULT + "\n" + observations[5].earlier()))
    }

    // The count that the budget used before plan 9A moved it, written out on its own: each text by spec 11.3's count, a
    // tool by its name, description and parameters, an image as 1,000 tokens, and an assistant's texts, calls and reasoning.
    private fun tokensOf(request: ChatRequest): Int {
        val text = ScreenText::tokens
        var total = text(request.system) + text(request.context.orEmpty()) + request.tools.sumOf { text(it.name + it.description + it.parameters.toString()) }
        for (message in request.messages) {
            total += when (message) {
                is ChatMessage.User -> message.parts.sumOf { if (it is Part.Text) text(it.text) else 1_000 }
                is ChatMessage.Assistant -> message.parts.sumOf {
                    when (it) {
                        is AssistantPart.Text -> text(it.text)
                        is AssistantPart.ToolCall -> text(it.name + it.arguments.toString())
                        is AssistantPart.Reasoning -> text(it.state.payload.toString())
                    }
                }
                is ChatMessage.ToolResult -> text(message.text)
            }
        }
        return total
    }

    // Plan 9A, Task 4 (behaviour 1): the budget, the scripted model and the measurements count a request by one count, which
    // is the budget's count before the move, over every part of a request: its context, an image, an assistant's text and
    // reasoning as well as its calls and the tools' results.
    @Test
    fun aRequestIsCountedByTheOneCountThatItsBudgetUses() {
        val observations = mutableListOf(observe(1, chat("Chats", "Ana Petrović")))
        val conversation = conversation(observations[0])
        val reasoning = AssistantPart.Reasoning(ReasoningState(RequestStyle.RESPONSES, "openai", "gpt-6-luna", JsonPrimitive("enc")))
        for (step in 1..8) {
            observations += observe(step + 1, chat("Ana Petrović", "Message $step"), observations.last())
            val screenshot = Part.Image(ImageType.JPEG, byteArrayOf(1, 2, 3)).takeIf { step == 8 }
            conversation.add(tapStep(step, observations.last(), AssistantPart.Text("Opening the chat."), reasoning, screenshot = screenshot))
        }

        val request = request(conversation, 9)

        assertNotNull(request.context)
        assertTrue(request.messages.any { message -> message is ChatMessage.User && message.parts.any { it is Part.Image } })
        assertEquals(tokensOf(request), RequestTokens.of(request))
        val first = request(conversation(observations[0], context = null), 1)
        assertEquals(tokensOf(first), RequestTokens.of(first))
    }

    @Test
    fun aCodeBesideItsKeywordReachesTheRequestOnlyAsAPlaceholder() {
        val screen = ScreenBuilder.screen("com.google.android.apps.messaging") {
            text("Your verification code", 400)
            text("483920", 530)
        }
        val conversation = conversation(observe(1, screen))

        val all = texts(request(conversation, 1)).joinToString("\n")
        assertTrue(all.contains("[OTP_1]"))
        assertFalse(all.contains("483920"))
    }

    @Test
    fun aCodeInAnSmsBodyWithALineBreakReachesTheRequestOnlyAsAPlaceholder() {
        val first = observe(1, chat("Chats", "Ana Petrović"))
        val conversation = conversation(first)
        val sms = DataResult.Ok(
            listOf(
                DataLine(
                    "SMS 1 · 10:20",
                    listOf(
                        DataField("from", "Banka"),
                        DataField("body", "Poštovani,\nkod za potvrdu je 483920"),
                    ),
                ),
            ),
        )
        val call = ChatMessage.Assistant(listOf(AssistantPart.ToolCall("s", Tools.LIST_SMS, buildJsonObject { put("limit", 1) })))
        conversation.add(
            Step(
                number = 1,
                reply = call,
                results = listOf(ResultText("s", Tools.LIST_SMS, Redacted.kestrel("Result: list_sms → ok (1 items)."))),
                observedCall = "s",
                data = DataResultText.of(sms, redactor, Quoting.OFF),
                summary = Redacted.kestrel("Step 1: list_sms → 1 items."),
            ),
        )

        val result = texts(request(conversation, 2))[3]
        assertTrue(result.contains("body: \"Poštovani,\\nkod za potvrdu je [OTP_1]\""))
        assertFalse(result.contains("483920"))
    }

    @Test
    fun aLongPressOnACodeNamesItByItsPlaceholderInTheResultAndTheSummary() {
        val screen = ScreenBuilder.screen("com.google.android.apps.messaging") {
            text("Your verification code", 400)
            button("483920", 530)
            for (row in 0 until 14) text("Message $row: " + "the plan for the trip ".repeat(3), 660 + row * 110)
        }
        val first = observe(1, screen)
        val target = first.table.entries.single { it.label == "483920" }
        val result = StepResult(1, Tools.LONG_PRESS, Outcome.TargetChanged, target = target, appLabel = "Messages", quoting = Quoting.OFF)
        val conversation = conversation(first)
        val observations = mutableListOf(first)
        for (step in 1..3) {
            observations += observe(step + 1, screen, observations.last())
            conversation.add(
                Step(
                    number = step,
                    reply = ChatMessage.Assistant(listOf(AssistantPart.ToolCall("p$step", Tools.LONG_PRESS, buildJsonObject { put("target", target.number) }))),
                    results = listOf(ResultText("p$step", Tools.LONG_PRESS, Redacted.kestrel(result.resultLine()))),
                    observedCall = "p$step",
                    observation = observations.last(),
                    summary = Redacted.kestrel(result.copy(step = step).summary()),
                ),
            )
        }

        val all = texts(request(conversation, 4, tight(conversation, 4)))
        assertEquals(listOf(0, 1), conversation.shrunkSteps)
        val summary = all[3].lines().last()
        assertTrue(summary, summary.startsWith("Step 1:") && summary.contains("[OTP_1]"))
        assertTrue(all[5].contains("[OTP_1]"))
        assertFalse(all.joinToString("\n").contains("483920"))
        assertNotNull(vault.valueOf("[OTP_1]"))
    }

    // Design 7.3 of sub-project 7: an owner's message follows the last step and never changes, also when that step shrinks.
    @Test
    fun anOwnersMessageFollowsTheLastStepAndNeverChanges() {
        val observations = mutableListOf(observe(1, page(0)))
        val conversation = conversation(observations[0])
        observations += observe(2, page(1), observations.last())
        conversation.add(tapStep(1, observations.last()))
        val message = Redacted.kestrel("The owner added (typed) at step 1: \"Also Mila\"")

        conversation.addOwnerMessage(1, message)

        assertEquals(message.text, texts(request(conversation, 2)).last())
        for (step in 2..3) {
            observations += observe(step + 1, page(step), observations.last())
            conversation.add(tapStep(step, observations.last()))
        }
        val later = texts(request(conversation, 4))
        assertEquals(1, later.count { it == message.text })
        assertEquals(later.indexOf(TAP_RESULT + "\n" + observations[1].earlier()) + 1, later.indexOf(message.text))
        val shrunk = texts(request(conversation, 4, tight(conversation, 4)))
        assertEquals(listOf(0, 1), conversation.shrunkSteps)
        assertEquals(1, shrunk.count { it == message.text })
        assertEquals(shrunk.indexOf(TAP_RESULT + "\n" + tapSummary(1)) + 1, shrunk.indexOf(message.text))
    }

    private companion object {
        const val TAP_RESULT = "Result: tapped \"Ana\" (row) → another screen."
        const val LOOK_RESULT = "Result: look_closer read 3 lines of text."
        const val SKILL_LOADED = "loaded the owner's skill \"Trip plans\"."
    }
}
