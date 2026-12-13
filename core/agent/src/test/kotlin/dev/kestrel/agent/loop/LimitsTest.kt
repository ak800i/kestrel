package dev.kestrel.agent.loop

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Harness
import dev.kestrel.agent.ModelUsage
import dev.kestrel.agent.Screens
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.observe.ObservationBuilder
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.port.Gate
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.testing.FakeClock
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A round's limits with "Continue?" (design 7.4 of sub-project 7), and spec 11.7's escalation (design D7). */
class LimitsTest {
    private companion object {
        // Steps between the long pages that take the lightweight requests past the chosen budget of behaviour 5's run.
        const val STEPS_PAST_THE_CHOSEN_BUDGET = 60
    }

    private fun twoScreens(): Pair<ScreenSnapshot, ScreenSnapshot> {
        val a = ScreenBuilder.screen("com.example.app") { text("Page A", 100, viewId = "toolbar_title"); button("Go to B", 600) }
        val b = ScreenBuilder.screen("com.example.app") { text("Page B", 100, viewId = "toolbar_title"); button("Go to A", 900) }
        return a to b
    }

    // Taps back and forth between the two pages: each of them is progress.
    private fun goingOn(count: Int, credits: Double? = null): List<JsonObject> = (1..count).map {
        if (it % 2 == 1) {
            call("tap", "Go to B", null, credits, "reason" to "on", "category" to "reading")
        } else {
            call("tap", "Go to A", null, credits, "reason" to "back", "category" to "reading")
        }
    }

    private fun harness(replies: List<JsonObject>): Harness {
        val (a, b) = twoScreens()
        return Harness(a, replies).apply {
            screen.onTap("Go to B", b)
            screen.onTap("Go to A", a)
        }
    }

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
        val limits = Limits(FakeClock(), countsCredits = true, round = GoalLimits(replies = 10, workMinutes = 5, credits = 10)) { spent }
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
        assertNull(Limits(FakeClock(), countsCredits = false, round = GoalLimits(credits = 10)) { 50.0 }.reached(0))
    }

    @Test
    fun aNoAtTheCreditLimitStopsTheGoal() = runTest {
        val harness = harness(goingOn(3, credits = 6.0))
        harness.owner.answers += Answer.No

        val report = harness.run(keepGoing(GoalLimits(credits = 10)))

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

        harness.run(keepGoing(GoalLimits(credits = 10)))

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

    // Two pages of sixteen long rows each, whose observations outweigh each step's call and result line.
    private fun longPagesHarness(replies: List<JsonObject>, info: ModelInfo): Harness {
        fun page(name: String, button: String) = ScreenBuilder.screen("com.example.app") {
            text("Page $name", 100, viewId = "toolbar_title")
            for (row in 0 until 16) text("Row $row of page $name: " + "the notes of the long meeting ".repeat(3), 220 + row * ScreenBuilder.ROW)
            button(button, 2200)
        }
        val a = page("A", "Go to B")
        val b = page("B", "Go to A")
        return Harness(a, replies, model = info).apply {
            screen.onTap("Go to B", b)
            screen.onTap("Go to A", a)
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
        val progress = Progress()
        val escalation = Escalation(ScriptedModel.INFO.copy(choice = RunChoice.PINNED))

        assertEquals(Escalate.NOTHING, escalation.invalid(progress))
        assertEquals(Escalate.NOTHING, escalation.invalid(progress))
        assertFalse(escalation.switchesFor(ProviderError.Timeout, progress))
        assertEquals(Escalate.END_INVALID, escalation.invalid(progress))
        assertEquals(ModelRole.LIGHTWEIGHT, escalation.role)
    }

    @Test
    fun escalationResetsItsCountsAndStaysWhenTheVersatileModelIsRefused() {
        val progress = Progress()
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
