package dev.kestrel.agent.loop

import dev.kestrel.agent.Claim
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Harness
import dev.kestrel.agent.ModelUsage
import dev.kestrel.agent.Screens
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.goal.CreditLimit
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.Direction
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.FakeClock
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.ReasoningLevel
import dev.kestrel.providers.chat.ToolChoice
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A round's limits with "Continue?" (design 7.4 of sub-project 7), and spec 11.7's escalation (design D7). */
class LimitsTest {
    private companion object {
        // Steps between the long pages that take the lightweight requests past the chosen budget of behaviour 5's run.
        const val STEPS_PAST_THE_CHOSEN_BUDGET = 60

        const val CLOCK = "com.google.android.deskclock"

        // The numbers of a time picker's dial that behaviour 5's alarms use.
        val HOURS = listOf("6", "7")
        val MINUTES = listOf("15", "30", "45")
    }

    private fun page(number: Int) = ScreenBuilder.screen("com.example.app") { text("Page $number", 100, viewId = "toolbar_title"); button("Next", 600) }

    // Taps on to a page that the run has not seen, each time: each step is progress (spec 11.7).
    private fun goingOn(count: Int, credits: Double? = null): List<JsonObject> =
        List(count) { call("tap", "Next", null, credits, "reason" to "on", "category" to "reading") }

    private fun harness(replies: List<JsonObject>): Harness = paging(replies, ScriptedModel.INFO, ::page)

    // A run that starts on page 0, where each tap on "Next" shows the next page.
    private fun paging(replies: List<JsonObject>, info: ModelInfo, page: (Int) -> ScreenSnapshot): Harness {
        var shown = 0
        return Harness(page(0), replies, model = info).apply {
            screen.on({ action, current -> tapped(action, current) == "Next" }) { page(++shown) }
        }
    }

    // The label of the element that [action] taps on [screen], if it taps one.
    private fun tapped(action: ScreenAction, screen: ScreenSnapshot): String? = (action as? ScreenAction.Tap)?.key?.let(screen::element)?.label

    private fun keepGoing(limits: GoalLimits) = TaskRequest(Harness.ID, "Keep going", limits = limits)

    @Test
    fun atTheReplyLimitKestrelAsksAndANoStopsTheGoal() = runTest {
        val harness = harness(goingOn(10))
        harness.owner.answers += Answer.No

        val report = harness.run(keepGoing(GoalLimits(replies = 4)))

        assertEquals(EndReason.STOPPED_AT_LIMIT, report.end)
        assertEquals(4, harness.model.requests.size)
        assertEquals(0, report.switches)
        val (question, kind) = harness.owner.asked.single()
        assertEquals(AnswerKind.LIMIT, kind)
        assertTrue(question, question.startsWith("I've used 4 model replies on this. "))
        assertTrue(question, question.endsWith(" Continue?"))
    }

    // Plan 9B, A79: the model plans within the round's steps only when it knows them, so the task message names them, and
    // that each of a repeat's actions is a step; with 10 steps, a model that verified every equal row by opening it ran out.
    @Test
    fun theTaskMessageNamesTheRoundsSteps() = runTest {
        val harness = harness(goingOn(1))
        harness.owner.answers += Answer.No

        harness.run(keepGoing(GoalLimits(replies = 4)))

        val message = harness.requestText(0)
        assertTrue(message, "This round may take up to 4 steps; each result says how many are left, and each action of a repeat is a step of its own." in message)
    }

    private val done = call("finish", null, null, null, "summary" to "Done.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Next"))))

    private fun stepsLeft(request: ChatRequest): List<String> = request.messages.flatMap { message ->
        when (message) {
            is ChatMessage.ToolResult -> message.text.lines()
            is ChatMessage.User -> message.parts.filterIsInstance<Part.Text>().flatMap { it.text.lines() }
            is ChatMessage.Assistant -> emptyList()
        }
    }.filter { "Steps left:" in it }

    // 1.3.3: each result ends with the steps that are left, also after a reply without a usable call and one that could not
    // be read, and the last step's request says that it is the last. A written line never changes.
    @Test
    fun everyStepSaysHowManyAreLeftAndTheLastOneSaysSo() = runTest {
        val text = buildJsonObject { put("text", "Hmm.") }
        val unreadable = buildJsonObject { put("error", "Malformed") }
        val harness = harness(goingOn(1) + text + goingOn(1) + unreadable + goingOn(1))
        harness.owner.answers += Answer.No

        harness.run(keepGoing(GoalLimits(replies = 5)))

        val last = harness.model.requests.last()
        assertEquals(5, harness.model.requests.size)
        assertEquals(
            listOf("Steps left: 4 of 5.", "Steps left: 3 of 5.", "Steps left: 2 of 5.", "Steps left: 1 of 5. ${TaskText.LAST_STEP}"),
            stepsLeft(last),
        )
        assertTrue((harness.model.requests[1].messages.last() as ChatMessage.ToolResult).text.endsWith("\nSteps left: 4 of 5."))
        assertEquals(listOf("Steps left: 4 of 5."), stepsLeft(harness.model.requests[1]))
    }

    // Spec 11.7: a round that closes gets one reply after its last step, which reports a finished task as done; its last step
    // is then no last reply, and the owner is not asked.
    @Test
    fun aRoundThatClosesReportsATaskThatItsLastStepFinished() = runTest {
        val harness = harness(goingOn(2) + done)

        val report = harness.run(keepGoing(GoalLimits(replies = 2)).copy(closes = true))

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(3, report.steps)
        assertTrue(harness.owner.asked.isEmpty())
        assertEquals(listOf("Steps left: 1 of 2.", "Steps left: 0 of 2. ${TaskText.CLOSING}"), stepsLeft(harness.model.requests.last()))
    }

    // Any other call of the closing reply does nothing, and neither a refused finish nor a later reply gets another one: the
    // owner is asked, and his yes gives a round of its own, which closes in its turn.
    @Test
    fun theClosingReplyIsOneAndOnlyEndsTheTask() = runTest {
        val harness = harness(goingOn(3) + goingOn(2) + done)
        harness.owner.answers += Answer.Yes

        val report = harness.run(keepGoing(GoalLimits(replies = 2)).copy(closes = true))

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(1, harness.owner.asked.size)
        assertEquals(4, harness.screen.actions.size)
        val left = stepsLeft(harness.model.requests.last())
        assertTrue("$left", "${TaskText.NEXT_ROUND} Steps left: 2 of 2." in left)
        assertTrue(harness.requestText(3), TaskText.NOT_RUN_AT_LIMIT in harness.requestText(3))

        val unproved = call("finish", null, null, null, "summary" to "Done.", "evidence" to emptyList<Any>())
        val refused = harness(goingOn(2) + unproved + done)
        refused.owner.answers += Answer.No
        assertEquals(EndReason.STOPPED_AT_LIMIT, refused.run(keepGoing(GoalLimits(replies = 2)).copy(closes = true)).end)
        assertEquals(3, refused.model.requests.size)
    }

    // A benchmark's step budget is the benchmark's, so its round gets no closing reply. The last step still runs any action,
    // and its notice leaves the choice to the model: RetroPlaylistDuration failed one tap short, because it said "finish or
    // fail now" (plan 9B, A95).
    @Test
    fun aRoundThatDoesNotCloseGetsNoReplyAfterItsLastStep() = runTest {
        val harness = harness(goingOn(2) + done)

        val report = harness.run(keepGoing(GoalLimits(replies = 2)))

        assertEquals(EndReason.PAUSED_AT_LIMIT, report.end)
        assertEquals(2, harness.model.requests.size)
        assertEquals(2, harness.screen.actions.size)
        assertEquals(
            "Steps left: 1 of 2. This is the last action: the run ends right after it, and nothing can be checked or reported afterwards. " +
                "If one more action completes the task, take it; otherwise finish or fail now.",
            stepsLeft(harness.model.requests.last()).last(),
        )
    }

    @Test
    fun aYesGivesTheSameAgainAndNoAnswerPausesTheGoal() = runTest {
        val harness = harness(goingOn(10))
        harness.owner.answers += Answer.Yes

        val report = harness.run(keepGoing(GoalLimits(replies = 3)))

        assertEquals(EndReason.PAUSED_AT_LIMIT, report.end)
        assertEquals(6, harness.model.requests.size)
        val asked = harness.owner.asked.map { it.first }
        assertEquals(2, asked.size)
        assertTrue(asked[0], asked[0].startsWith("I've used 3 model replies on this. "))
        assertTrue(asked[1], asked[1].startsWith("I've used 6 model replies on this. "))
    }

    // The third interruption of "Continue?" in a row counts as no answer, which keeps a goal open (design 7.4 of sub-project 7).
    @Test
    fun threeInterruptionsOfTheLimitsQuestionPauseTheGoal() = runTest {
        val harness = harness(goingOn(10))
        harness.owner.answers += List(3) { Answer.Interrupted }

        val report = harness.run(keepGoing(GoalLimits(replies = 2)))

        assertEquals(EndReason.PAUSED_AT_LIMIT, report.end)
        assertEquals(3, harness.owner.asked.size)
        assertEquals(2, harness.model.requests.size)
    }

    @Test
    fun workingTimeLeavesOutTheOwnersWaits() = runTest {
        val clock = FakeClock()
        val limits = Limits(clock, countsCredits = true, round = GoalLimits(workMinutes = 5)) { 0.0 }
        clock.elapsed = 60_000
        limits.waiting { clock.elapsed += 120_000 }
        clock.elapsed += 30_000

        assertEquals(90_000, limits.workMillis)
        assertNull(limits.reached(0))
        clock.elapsed += 210_000
        assertEquals(Limit.TIME, limits.reached(0))
    }

    // Plan 8I's fix round: the limits read the credits from the run's one record of each model's usage.
    @Test
    fun eachLimitIsReachedInItsOrderAndARoundGivesTheSameAgain() {
        var spent = 0.0
        val limits = Limits(FakeClock(), countsCredits = true, round = GoalLimits(replies = 10, workMinutes = 5, credits = CreditLimit.Credits(10))) { spent }
        spent += 9.5
        assertNull(limits.reached(9))
        spent += 3.2
        assertEquals(Limit.CREDITS, limits.reached(9))
        assertEquals(Limit.REPLIES, limits.reached(10))

        limits.nextRound(10)

        assertNull(limits.reached(19))
        assertEquals(Limit.REPLIES, limits.reached(20))
        spent += 10.0
        assertEquals(Limit.CREDITS, limits.reached(19))
        assertNull(Limits(FakeClock(), countsCredits = false, round = GoalLimits(credits = CreditLimit.Credits(10))) { 50.0 }.reached(0))
    }

    // Plan 9B, decision 23: "No limit" is a limit of its own, never a large number.
    @Test
    fun noCreditLimitIsNeverReachedAndItsQuestionNeverNamesCredits() = runTest {
        val limits = Limits(FakeClock(), countsCredits = true, round = GoalLimits(replies = 10, credits = CreditLimit.None)) { 1.0e12 }
        assertNull(limits.reached(9))
        limits.nextRound(10)
        assertNull(limits.reached(19))
        assertEquals(Limit.REPLIES, limits.reached(20))

        val harness = harness(goingOn(3, credits = 6.0))
        harness.owner.answers += Answer.No
        val report = harness.run(keepGoing(GoalLimits(replies = 3, credits = CreditLimit.None)))

        assertEquals(EndReason.STOPPED_AT_LIMIT, report.end)
        assertTrue(harness.owner.asked.single().first.startsWith("I've used 3 model replies on this. "))
        assertFalse(harness.owner.asked.single().first.contains("Credits"))
    }

    @Test
    fun aStoredNumberOfCreditsReadsAsThatNumberAndNoLimitAsNone() {
        val json = Json
        assertEquals(GoalLimits(credits = CreditLimit.Credits(1_000)), json.decodeFromString(GoalLimits.serializer(), """{"replies":500,"workMinutes":60,"credits":1000}"""))
        assertEquals(GoalLimits(), json.decodeFromString(GoalLimits.serializer(), """{"replies":500,"workMinutes":60}"""))
        val none = GoalLimits(credits = CreditLimit.None)
        assertEquals("""{"replies":500,"workMinutes":60,"credits":"none"}""", Json { encodeDefaults = true }.encodeToString(GoalLimits.serializer(), none))
        assertEquals(none, json.decodeFromString(GoalLimits.serializer(), """{"replies":500,"workMinutes":60,"credits":"none"}"""))
        assertThrows(SerializationException::class.java) { json.decodeFromString(GoalLimits.serializer(), """{"credits":"lots"}""") }
    }

    @Test
    fun aNoAtTheCreditLimitStopsTheGoal() = runTest {
        val harness = harness(goingOn(3, credits = 6.0))
        harness.owner.answers += Answer.No

        val report = harness.run(keepGoing(GoalLimits(credits = CreditLimit.Credits(10))))

        assertEquals(EndReason.STOPPED_AT_LIMIT, report.end)
        assertTrue(harness.owner.asked.single().first.startsWith("This has used 12 AI Credits. "))
        assertEquals(2, harness.model.requests.size)
    }

    @Test
    fun aResumeDuringTheLimitsQuestionIsObservedBeforeThatTurnsModelCall() = runTest {
        val harness = harness(goingOn(2, credits = 6.0) + call("fail", null, null, null, "reason" to "Stop."))
        // The gates of the first two turns and their taps, then the gate of the limit's question.
        harness.owner.gates += listOf(Gate.GO, Gate.GO, Gate.GO, Gate.GO, Gate.GO, Gate.RESUMED)
        harness.owner.answers += Answer.Yes

        harness.run(keepGoing(GoalLimits(credits = CreditLimit.Credits(10))))

        assertTrue(harness.owner.asked.single().first.startsWith("This has used 12 AI Credits. "))
        assertEquals(3, harness.model.requests.size)
        assertTrue(harness.requestText(2).contains(TaskRun.RESUMED))
    }

    @Test
    fun twoInvalidCallsMoveTheTaskToTheVersatileModelWithItsReasoningLevel() = runTest {
        val text = buildJsonObject { put("text", "I will tap it.") }
        val harness = Harness(Screens.chats(), listOf(text, text, call("fail", null, null, null, "reason" to "Stop.")))

        harness.run("Open Ana's chat")

        assertEquals(listOf(ModelRole.LIGHTWEIGHT, ModelRole.LIGHTWEIGHT, ModelRole.VERSATILE), harness.model.roles)
        val versatile = harness.model.requests[2]
        assertEquals(ReasoningLevel.LOW, versatile.reasoning)
        assertEquals(ToolChoice.AUTO, versatile.toolChoice)
        assertNull(harness.model.requests[0].reasoning)
        assertEquals(ToolChoice.REQUIRED, harness.model.requests[0].toolChoice)
    }

    // Plan 9B, decision 25: a run reports its switches to the versatile model and its final claim apart from its end.
    @Test
    fun theReportCountsTheSwitchesAndNamesTheFinalClaim() = runTest {
        val text = buildJsonObject { put("text", "I will tap it.") }
        val switched = Harness(Screens.chats(), listOf(text, text, call("fail", null, null, null, "reason" to "Stop."))).run("Open Ana's chat")
        assertEquals(1, switched.switches)
        assertEquals(EndReason.FAILED_BY_MODEL, switched.end)
        assertEquals(Claim.IMPOSSIBLE, switched.claim)

        val limited = harness(goingOn(3)).apply { owner.answers += Answer.No }.run(keepGoing(GoalLimits(replies = 2)))
        assertEquals(0, limited.switches)
        assertEquals(EndReason.STOPPED_AT_LIMIT, limited.end)
        assertEquals(Claim.NONE, limited.claim)
    }

    // Plan 8I's fix round (F1): the report names each model that answered the run, with its own credits and tokens, in the
    // order of their first answers, and the run's credits and tokens are their sums. Plan 9A, Task 4: the scripted model's
    // tokens are its requests' by the one count, with the cache's share of the same model's previous request.
    @Test
    fun theReportNamesEachModelThatAnsweredWithItsOwnCreditsAndTokens() = runTest {
        val text = buildJsonObject {
            put("text", "I will tap it.")
            put("credits", 0.2)
        }
        val stop = JsonObject(call("fail", null, null, null, "reason" to "Stop.") + ("credits" to JsonPrimitive(1.5)))
        val harness = Harness(Screens.chats(), listOf(text, text, stop))

        val report = harness.run("Open Ana's chat")

        val requests = harness.model.requests
        val cached = RequestTokens.cached(requests[0], requests[1]).toLong()
        val light = (RequestTokens.of(requests[0]) + RequestTokens.of(requests[1])).toLong()
        val said = ScreenText.tokens("I will tap it.").toLong()
        val stopped = ScreenText.tokens("fail" + buildJsonObject { put("reason", "Stop.") }.toString()).toLong()
        assertTrue(cached > 0)
        assertEquals(
            listOf(
                ModelUsage("scripted-light", 0.4, light - cached, 2 * said, cached),
                ModelUsage("scripted-versatile", 1.5, RequestTokens.of(requests[2]).toLong(), stopped, 0),
            ),
            report.usage,
        )
        assertEquals(1.9, report.credits, 1e-9)
        assertEquals(light - cached + RequestTokens.of(requests[2]), report.inputTokens)
        assertEquals("scripted-light", report.modelId)
    }

    @Test
    fun afterASwitchALocalOllamaTaskUsesTheVersatileModelsBudget() = runTest {
        val text = buildJsonObject { put("text", "I will tap it.") }
        val info = ScriptedModel.INFO.copy(
            localOllama = true,
            lightweight = ScriptedModel.INFO.lightweight.copy(contextWindow = 32_768),
            versatile = ScriptedModel.INFO.versatile.copy(contextWindow = 2_000),
        )
        val harness = Harness(Screens.chats(), listOf(text, text, call("fail", null, null, null, "reason" to "Stop.")), model = info)

        val report = harness.run("Open Ana's chat")

        assertEquals(EndReason.CONTEXT_TOO_SMALL, report.end)
        assertEquals(listOf(ModelRole.LIGHTWEIGHT, ModelRole.LIGHTWEIGHT), harness.model.roles)
    }

    // Plan 9A, Task 5, behaviour 9: the budget is the one of the model that gets the request. Twenty steps between two long
    // pages stay in full within the lightweight model's large budget; the switch after two invalid calls gives the next
    // request to a versatile model whose window holds only its floor, so that request compacts at once and fits it.
    @Test
    fun aSwitchOfModelsAppliesTheBudgetOfTheModelThatGetsTheRequest() = runTest {
        val text = buildJsonObject { put("text", "I will tap it.") }
        val stop = call("fail", null, null, null, "reason" to "Stop.")
        val fixed = longPagesFixedTokens()
        val window = fixed + 2 * ObservationBuilder.TOKEN_CAP + 2 * Conversation.MAX_OUTPUT_TOKENS
        val info = ScriptedModel.INFO.copy(
            lightweight = ScriptedModel.INFO.lightweight.copy(contextWindow = 400_000),
            versatile = ScriptedModel.INFO.versatile.copy(contextWindow = window),
        )
        val versatileBudget = HistoryBudget.of(info.versatile, localOllama = false, fixedTokens = fixed, chosen = null)!!
        assertEquals(fixed + 2 * ObservationBuilder.TOKEN_CAP + Conversation.MAX_OUTPUT_TOKENS, versatileBudget.tokens)
        val harness = longPagesHarness(goingOn(20) + listOf(text, text, stop), info)

        harness.run(keepGoing(GoalLimits()))

        assertEquals(List(22) { ModelRole.LIGHTWEIGHT } + ModelRole.VERSATILE, harness.model.roles)
        val requests = harness.model.requests
        val lastLight = RequestTokens.of(requests[21])
        assertTrue("$lastLight", lastLight > versatileBudget.tokens)
        assertFalse(firstScreenText(requests[21]).startsWith("First screen:"))
        val versatile = requests[22]
        assertTrue("${RequestTokens.of(versatile)}", RequestTokens.of(versatile) <= versatileBudget.tokens)
        assertTrue(firstScreenText(versatile).startsWith("First screen:"))
    }

    // Plan 9A, Task 5B, behaviour 5: the owner's number replaces the base of both models, and each request still gets the cap
    // of the model that gets it, whose marks the compaction takes. The run shows it at a smaller scale: the chosen number is
    // below the lightweight model's ceiling, so it compacts the lightweight requests, and above the versatile model's, so
    // the request after the switch is compacted to the versatile model's own marks.
    @Test
    fun aChosenBudgetIsCappedByTheWindowOfTheModelThatGetsTheRequest() = runTest {
        val large = ScriptedModel.INFO.lightweight.copy(contextWindow = 1_000_000)
        val smaller = ScriptedModel.INFO.versatile.copy(contextWindow = 200_000)
        assertEquals(300_000, HistoryBudget.of(large, localOllama = false, fixedTokens = 8_000, chosen = 300_000)!!.tokens)
        val capped = HistoryBudget.of(smaller, localOllama = false, fixedTokens = 8_000, chosen = 300_000)!!
        assertEquals(195_904, capped.tokens)
        assertEquals(8_000 + (195_904 - 8_000) / 2, capped.lowWater(HistoryBudget.Stage.SCREENS))

        val text = buildJsonObject { put("text", "I will tap it.") }
        val stop = call("fail", null, null, null, "reason" to "Stop.")
        val fixed = longPagesFixedTokens()
        val versatileWindow = fixed + 2 * ObservationBuilder.TOKEN_CAP + 2 * Conversation.MAX_OUTPUT_TOKENS + 2_000
        val versatileCeiling = versatileWindow - Conversation.MAX_OUTPUT_TOKENS
        // Twice the versatile model's room and more, so that the lightweight requests after a compaction still pass its ceiling.
        val chosen = fixed + 2 * (versatileCeiling - fixed) + 4_000
        val info = ScriptedModel.INFO.copy(
            lightweight = large,
            versatile = ScriptedModel.INFO.versatile.copy(contextWindow = versatileWindow),
            historyBudget = chosen,
        )
        val versatileBudget = HistoryBudget.of(info.versatile, localOllama = false, fixedTokens = fixed, chosen = chosen)!!
        assertEquals(versatileCeiling, versatileBudget.tokens)
        val harness = longPagesHarness(goingOn(STEPS_PAST_THE_CHOSEN_BUDGET) + listOf(text, text, stop), info)

        harness.run(keepGoing(GoalLimits()))

        assertEquals(List(STEPS_PAST_THE_CHOSEN_BUDGET + 2) { ModelRole.LIGHTWEIGHT } + ModelRole.VERSATILE, harness.model.roles)
        val light = harness.model.requests.dropLast(1).map(RequestTokens::of)
        assertTrue("$light", light.all { it <= chosen })
        assertTrue("$light", light.zipWithNext().any { (before, after) -> after < before })
        assertTrue("$light", light.last() > versatileBudget.tokens)
        val versatile = RequestTokens.of(harness.model.requests.last())
        assertTrue("$versatile", versatile <= versatileBudget.lowWater(HistoryBudget.Stage.SCREENS))
    }

    // Plan 9A, Task 6, behaviour 1: every request carries the budget in force and whether the owner chose it; a request after
    // a compaction carries that compaction's budget, and the next request without one carries none. A compaction always
    // shrinks a step that the request before it held in full or leaves one out, so it shows as a change of those two lists.
    // A run on Automatic carries Automatic's budget of the model that gets the request.
    @Test
    fun eachRequestCarriesTheBudgetInForceAndTheRequestAfterACompactionSaysSo() = runTest {
        val stop = call("fail", null, null, null, "reason" to "Stop.")
        val fixed = longPagesFixedTokens()
        val large = ScriptedModel.INFO.lightweight.copy(contextWindow = 1_000_000)
        val chosen = fixed + 4 * ObservationBuilder.TOKEN_CAP + Conversation.MAX_OUTPUT_TOKENS
        val owners = longPagesHarness(goingOn(30) + stop, ScriptedModel.INFO.copy(lightweight = large, historyBudget = chosen))

        owners.run(keepGoing(GoalLimits()))

        val sent = owners.goal.events.filterIsInstance<TurnEvent.RequestSent>()
        assertEquals(31, sent.size)
        assertTrue(sent.all { it.budget == chosen && it.budgetChosen })
        val compacted = listOf(false) + sent.zipWithNext { before, after -> (before.shrunk to before.leftOutSteps) != (after.shrunk to after.leftOutSteps) }
        assertEquals(compacted.map { if (it) chosen else null }, sent.map { it.compactedAt })
        assertTrue("$compacted", compacted.zipWithNext().any { (compaction, next) -> compaction && !next })

        val automatic = longPagesHarness(goingOn(2) + stop, ScriptedModel.INFO.copy(lightweight = large))
        automatic.run(keepGoing(GoalLimits()))

        val budget = HistoryBudget.of(large, localOllama = false, fixedTokens = fixed, chosen = null)!!.tokens
        assertEquals(List(3) { budget to false }, automatic.goal.events.filterIsInstance<TurnEvent.RequestSent>().map { it.budget to it.budgetChosen })
    }

    private fun firstScreenText(request: ChatRequest): String = ((request.messages[1] as ChatMessage.User).parts.first() as Part.Text).text

    // The fixed part of a request on the long pages: its first request less its first observation.
    private suspend fun longPagesFixedTokens(): Int {
        val stop = call("fail", null, null, null, "reason" to "Stop.")
        val probe = longPagesHarness(listOf(stop), ScriptedModel.INFO).also { it.run(keepGoing(GoalLimits())) }.model.requests.single()
        return RequestTokens.of(probe) - RequestTokens.of(probe.messages[1])
    }

    // Pages of sixteen long rows each, whose observations outweigh each step's call and result line.
    private fun longPagesHarness(replies: List<JsonObject>, info: ModelInfo): Harness = paging(replies, info) { number ->
        ScreenBuilder.screen("com.example.app") {
            text("Page $number", 100, viewId = "toolbar_title")
            for (row in 0 until 16) text("Row $row of page $number: " + "the notes of the long meeting ".repeat(3), 220 + row * ScreenBuilder.ROW)
            button("Next", 2200)
        }
    }

    @Test
    fun threeStepsWithoutProgressSwitchModelsAndThenAskTheOwner() = runTest {
        val stay = call("tap", "Hi", null, null, "reason" to "look", "category" to "reading")
        val harness = Harness(Screens.chat("Ana Petrović", "Hi"), List(6) { stay })
        harness.owner.answers += Answer.No

        val report = harness.run("Do something")

        assertEquals(EndReason.STUCK, report.end)
        assertEquals(List(3) { ModelRole.LIGHTWEIGHT } + List(3) { ModelRole.VERSATILE }, harness.model.roles)
        assertEquals(Limits.STUCK_QUESTION, harness.owner.asked.single().first)
        // Plan 9A, Task 4: the report counts the run's switch of models, which the measurements compare.
        assertEquals(1, report.switches)
    }

    // A day of two meetings, each with a screen of its own, and back to the day from either.
    private fun meetingsHarness(replies: List<JsonObject>): Harness = Harness(Screens.day(), replies).apply { Screens.meetings(screen) }

    private fun open(meeting: String) = call("tap", meeting, null, null, "reason" to "read it", "category" to "reading")

    private fun back() = call("back", null, null, null, "reason" to "back to the day")

    private fun scroll(direction: String) = call("scroll", null, null, null, "direction" to direction, "reason" to "read on", "category" to "reading")

    private fun stop() = call("fail", null, null, null, "reason" to "Stop.")

    private fun userTexts(request: ChatRequest): List<String?> =
        request.messages.map { message -> (message as? ChatMessage.User)?.parts?.filterIsInstance<Part.Text>()?.joinToString("|") { it.text } }

    @Test
    fun aDetailDrawnBeforeWaitStartsBreaksTheWaitBackTapStreak() = runTest {
        val loading = ScreenBuilder.screen(Screens.CALENDAR) { text("Loading", 300) }
        val wait = call("wait", null, null, null, "seconds" to 2, "reason" to "read the detail")
        val harness = Harness(Screens.day(), listOf(open("Meeting A"), wait, back(), open("Meeting B"), stop()))
        harness.screen.onTap("Meeting A", loading)
        harness.screen.onTap("Meeting B", loading)
        Screens.meetings(harness.screen)
        // The first tap returned the loading frame. Its detail was already drawn when the model asked to wait.
        harness.screen.onSnapshot = {
            if (harness.screen.current === loading && harness.model.requests.size == 2) {
                harness.screen.current = Screens.meeting("Meeting A")
            }
        }

        val report = harness.run("Read both meetings")

        assertEquals(EndReason.FAILED_BY_MODEL, report.end)
        assertTrue(harness.requestText(1), "Loading" in harness.requestText(1))
        assertTrue(harness.requestText(2), "10:00 to 10:45" in harness.requestText(2))
        assertEquals(report.modelSwitch?.fields(), 0, report.switches)
    }

    // Plan 9A, Task 7, behaviour 3: once both meetings were seen, a back, a reopening and a back are three steps without
    // progress, and the task switches models; the old rule took every other screen for progress.
    @Test
    fun reopeningAndBackingBetweenSeenScreensSwitchesModels() = runTest {
        val harness = meetingsHarness(listOf(open("Meeting A"), back(), open("Meeting B"), back(), open("Meeting A"), back(), stop()))

        val report = harness.run("Read my two meetings")

        assertEquals(List(6) { ModelRole.LIGHTWEIGHT } + ModelRole.VERSATILE, harness.model.roles)
        assertEquals(1, report.switches)
        val end = harness.goal.events.filterIsInstance<TurnEvent.RunEnded>().single()
        assertEquals("switch=noProgress streak=back,tap,back switchAt=6", end.modelSwitch?.fields())
    }

    // Behaviour 8: the run's first screen counts as seen, so a run that only goes back to it after one meeting makes no
    // progress by it.
    @Test
    fun aRunThatReturnsToItsFirstScreenMakesNoProgressByIt() = runTest {
        val harness = meetingsHarness(listOf(open("Meeting A"), back(), open("Meeting A"), back(), stop()))

        harness.run("Read my meeting")

        assertEquals(List(4) { ModelRole.LIGHTWEIGHT } + ModelRole.VERSATILE, harness.model.roles)
    }

    // The screen after a pause counts as seen: a meeting that the owner opened during the pause is no news when the run
    // opens it later.
    @Test
    fun theScreenAfterAPauseCountsAsSeen() = runTest {
        val harness = meetingsHarness(listOf(open("Meeting A"), call("say", null, null, null, "text" to "One moment."), back(), open("Meeting B"), stop()))
        // The gates of the first turn and its tap, then of the second turn and its `say`, at which the owner pauses.
        harness.owner.gates += listOf(Gate.GO, Gate.GO, Gate.GO, Gate.RESUMED)
        harness.owner.onSay = { harness.screen.current = Screens.meeting("Meeting B") }

        harness.run("Read my two meetings")

        assertTrue(harness.requestText(2).contains(TaskRun.RESUMED))
        assertEquals(List(4) { ModelRole.LIGHTWEIGHT } + ModelRole.VERSATILE, harness.model.roles)
    }

    // Behaviour 7: the switch for steps without progress adds Kestrel's fixed message after the last step, which the
    // requests after it hold unchanged in its place.
    @Test
    fun aSwitchForStepsWithoutProgressTellsTheModelWhy() = runTest {
        val harness = meetingsHarness(listOf(open("Meeting A"), back(), open("Meeting B"), back(), open("Meeting A"), back(), open("Meeting B"), stop()))

        harness.run("Read my two meetings")

        val (afterSwitch, later) = harness.model.requests.takeLast(2)
        val texts = userTexts(afterSwitch)
        assertEquals(Escalation.STUCK_SWITCH_NOTE, texts.last())
        assertTrue(afterSwitch.messages[texts.size - 2] is ChatMessage.ToolResult)
        assertEquals(texts, userTexts(later).take(texts.size))
        assertEquals(1, userTexts(later).count { it == Escalation.STUCK_SWITCH_NOTE })
        val sent = harness.goal.events.filterIsInstance<TurnEvent.MessageSent>().single()
        assertEquals(Triple(MessageKind.STUCK_SWITCH, 6, Escalation.STUCK_SWITCH_NOTE), Triple(sent.kind, sent.afterStep, sent.text))
    }

    // Behaviour 7: a switch after invalid calls adds no message, since their results say what was wrong.
    @Test
    fun aSwitchAfterInvalidCallsAddsNoMessage() = runTest {
        val text = buildJsonObject { put("text", "Hmm.") }
        val harness = Harness(Screens.chats(), listOf(text, text, stop()))

        harness.run("Open Ana's chat")

        assertEquals(listOf(ModelRole.LIGHTWEIGHT, ModelRole.LIGHTWEIGHT, ModelRole.VERSATILE), harness.model.roles)
        assertFalse(userTexts(harness.model.requests.last()).contains(Escalation.STUCK_SWITCH_NOTE))
        assertTrue(harness.goal.events.filterIsInstance<TurnEvent.MessageSent>().none { it.kind == MessageKind.STUCK_SWITCH })
        val end = harness.goal.events.filterIsInstance<TurnEvent.RunEnded>().single()
        assertEquals("switch=invalidCalls streak=none,none switchAt=2", end.modelSwitch?.fields())
    }

    // Behaviour 4: twelve scrolls that each move the list are twelve steps of progress, also the six back up over rows that
    // the run has seen; three scrolls that change only the clock above the list are three steps without progress.
    @Test
    fun scrollsThatMoveTheListAreProgressAndScrollsThatChangeOnlyTheirSurroundingsAreNot() = runTest {
        fun reader(clock: String, first: Int) = ScreenBuilder.screen("com.example.reader") {
            text("Notes", 100, viewId = "toolbar_title")
            text(clock, 200, viewId = "clock")
            val rows = list("Items", 300, 2000, viewId = "items")
            for (row in first until first + 5) text("Item $row of the long list", 320 + (row - first) * ScreenBuilder.ROW, parent = rows)
        }
        var first = 0
        fun scrolled(direction: Direction): (ScreenAction, ScreenSnapshot) -> Boolean = { action, _ -> (action as? ScreenAction.Scroll)?.direction == direction }
        val reading = Harness(reader("12:00", 0), List(6) { scroll("down") } + List(6) { scroll("up") } + stop()).apply {
            screen.on(scrolled(Direction.DOWN)) { reader("12:00", first + 5).also { first += 5 } }
            screen.on(scrolled(Direction.UP)) { reader("12:00", first - 5).also { first -= 5 } }
        }

        val read = reading.run("Read the whole list")

        assertEquals(List(13) { ModelRole.LIGHTWEIGHT }, reading.model.roles)
        assertEquals(0, read.switches)
        assertTrue(reading.owner.asked.isEmpty())

        var minute = 0
        val ticking = Harness(reader("12:00", 0), List(3) { scroll("down") } + stop()).apply {
            screen.on({ action, _ -> action is ScreenAction.Scroll }) { reader("12:0${++minute}", 0) }
        }

        ticking.run("Read the whole list")

        assertEquals(List(3) { ModelRole.LIGHTWEIGHT } + ModelRole.VERSATILE, ticking.model.roles)
    }

    // Behaviour 5: three alarms, each through the same list, add screen and time picker. The add screen repeats, and so may
    // a time that the picker's dial passes through, but each alarm's picker comes to a time that the run has not seen, and
    // the list then shows one more alarm: the run is never switched or stopped.
    @Test
    fun oneThingDoneThreeTimesThroughTheSameScreensStaysProgress() = runTest {
        val saved = mutableListOf<String>()
        fun alarms() = ScreenBuilder.screen(CLOCK) {
            text("Alarm", 100, viewId = "toolbar_title")
            val list = list("Alarms", 300, 1800, viewId = "alarms")
            saved.forEachIndexed { index, time -> text(time, 320 + index * ScreenBuilder.ROW, parent = list) }
            button("Add alarm", 2000)
        }

        // The time picker's dial: a tap on one of its numbers changes the time that the picker's header shows.
        fun picker(time: String) = ScreenBuilder.screen(CLOCK) {
            text("Set alarm", 100, viewId = "toolbar_title")
            text(time, 300, viewId = "header_time")
            (HOURS + MINUTES).forEachIndexed { index, number -> button(number, 600 + index * ScreenBuilder.ROW) }
            button("OK", 2000)
        }
        fun time(screen: ScreenSnapshot) = screen.elements.single { it.viewId == "$CLOCK:id/header_time" }.text!!
        fun set(label: String) = call("tap", label, null, null, "reason" to "set the alarm", "category" to "ordinary_settings")
        val replies = listOf("6:30", "6:45", "7:15").flatMap { alarm -> listOf(set("Add alarm"), set(alarm.substringBefore(':')), set(alarm.substringAfter(':')), set("OK")) }
        val harness = Harness(alarms(), replies + stop()).apply {
            screen.on({ action, current -> tapped(action, current) == "Add alarm" }) { picker("7:00") }
            for (hour in HOURS) screen.on({ action, current -> tapped(action, current) == hour }) { picker("$hour:" + time(it).substringAfter(':')) }
            for (minute in MINUTES) screen.on({ action, current -> tapped(action, current) == minute }) { picker(time(it).substringBefore(':') + ":$minute") }
            screen.on({ action, current -> tapped(action, current) == "OK" }) { saved += time(it); alarms() }
        }

        val report = harness.run("Set alarms for 6:30, 6:45 and 7:15")

        assertEquals(listOf("6:30", "6:45", "7:15"), saved)
        assertEquals(List(13) { ModelRole.LIGHTWEIGHT }, harness.model.roles)
        assertEquals(EndReason.FAILED_BY_MODEL, report.end)
        assertTrue(harness.owner.asked.isEmpty())
    }

    @Test
    fun threeInvalidCallsOnTheVersatileModelEndTheTask() = runTest {
        val text = buildJsonObject { put("text", "Hmm.") }
        val harness = Harness(Screens.chats(), List(5) { text })

        assertEquals(EndReason.INVALID_CALLS, harness.run("Open Ana's chat").end)
        assertEquals(5, harness.model.requests.size)
    }

    // Spec 22.2.6: a pinned model never switches; 3 steps without progress ask the owner at once.
    @Test
    fun aPinnedModelNeverSwitchesAndAsksAfterThreeStepsWithoutProgress() = runTest {
        val stay = call("tap", "Hi", null, null, "reason" to "look", "category" to "reading")
        val harness = Harness(Screens.chat("Ana Petrović", "Hi"), List(3) { stay }, model = ScriptedModel.INFO.copy(choice = RunChoice.PINNED))
        harness.owner.answers += Answer.No

        val report = harness.run("Do something")

        assertEquals(EndReason.STUCK, report.end)
        assertEquals(List(3) { ModelRole.LIGHTWEIGHT }, harness.model.roles)
        assertEquals(Limits.STUCK_QUESTION, harness.owner.asked.single().first)
    }

    // Spec 22.2.6: 3 invalid calls end a pinned model's task, and an error that would move Auto's task to the versatile
    // model never moves a pinned one.
    @Test
    fun threeInvalidCallsEndAPinnedModelsTaskWithoutASwitch() {
        val progress = Progress(first = "the first screen")
        val escalation = Escalation(ScriptedModel.INFO.copy(choice = RunChoice.PINNED))

        assertEquals(Escalate.NOTHING, escalation.invalid(progress))
        assertEquals(Escalate.NOTHING, escalation.invalid(progress))
        assertFalse(escalation.switchesFor(ProviderError.Timeout, progress))
        assertEquals(Escalate.END_INVALID, escalation.invalid(progress))
        assertEquals(ModelRole.LIGHTWEIGHT, escalation.role)
    }

    @Test
    fun escalationResetsItsCountsAndStaysWhenTheVersatileModelIsRefused() {
        val progress = Progress(first = "the first screen")
        val escalation = Escalation(ScriptedModel.INFO)
        assertEquals(Escalate.NOTHING, escalation.invalid(progress))
        assertEquals(Escalate.SWITCHED, escalation.invalid(progress))
        assertEquals(ModelRole.VERSATILE, escalation.role)

        val refused = ScriptedModel.INFO.copy(versatile = ScriptedModel.INFO.versatile.copy(unusable = "Claude Opus 5 and Sonnet 5 work on Vertex only in the global, us and eu locations. Change the profile's location or model."))
        val stays = Escalation(refused)
        repeat(3) { progress.record("tap", Outcome.NothingChanged) }
        assertEquals(Escalate.END_STUCK, stays.afterStep(progress))
        assertEquals(ModelRole.LIGHTWEIGHT, stays.role)
    }
}
