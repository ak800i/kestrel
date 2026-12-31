package dev.kestrel.agent

import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.goal.ResumeCause
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.SteerChannel
import dev.kestrel.agent.loop.CompletionAudits
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan 9B, Task 11: the audit of each claim of completion against the run's evidence (spec 11.8). */
class CompletionAuditTest {
    private fun finish(summary: String, vararg evidence: String, answer: String? = null) = call(
        "finish", null, null, null,
        *listOfNotNull("summary" to summary, "evidence" to evidence.map { mapOf("target" to mapOf("label" to it)) }, answer?.let { "answer" to it }).toTypedArray(),
    )

    private fun rejected(vararg missing: String): JsonObject = buildJsonObject {
        put("audit", "rejected")
        put("reason", "The note lacks a line.")
        putJsonArray("missing") { missing.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
    }

    private val accepted = buildJsonObject { put("audit", "accepted") }

    @Test
    fun theAuditJudgesTheSameCorrectedGoalAsTheAgentAcrossRounds() = runTest {
        val harness = harness(finish("Tomorrow", "See you tomorrow!"), accepted)
        val earlier = Steer("Read the next message instead", SteerChannel.TYPED)
        val resume = ResumeNote(ResumeCause.RESTART, emptyList(), listOf(earlier))
        harness.goal.steering += Steer("Look for the verification code 483920 instead", SteerChannel.SPOKEN)

        harness.run(TaskRequest(Harness.ID, "Read the first message", resume = resume))

        fun corrections(words: String) = words.lines().filter { it.startsWith(OwnerLines.ADDED) }
        val agent = corrections(harness.requestText(0))
        val audit = text(audits(harness).single())
        assertEquals(2, agent.size)
        assertEquals(agent, corrections(audit))
        assertFalse("483920" in audit)
    }

    @Test
    fun theAuditUsesTheSameLocalDateAsTheAgentForRelativeDates() = runTest {
        val harness = harness(finish("Tomorrow", "See you tomorrow!"), accepted)
        harness.run("When will Ana arrive?")

        val date = harness.requestText(0).lineSequence().single { it.startsWith("Today is ") }
        assertTrue(date in text(audits(harness).single()).lines())
    }

    @Test
    fun aRejectedFinishLeavesTheLastStepForTheCorrectedClaim() = runTest {
        val harness = harness(
            finish("Read it.", "See you tomorrow!"), rejected("the actual message"),
            finish("See you tomorrow!", "See you tomorrow!"), accepted,
        )
        val report = harness.run(TaskRequest(Harness.ID, "Read Ana's last message", limits = GoalLimits(replies = 2)))

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(2, report.steps)
        assertTrue("the actual message" in harness.requestText(harness.model.requests.lastIndex))
    }

    @Test
    fun falseClaimsExhaustTheAuditBudgetEvenOnTheLastStep() = runTest {
        val wrong = finish("At five.", "See you tomorrow!")
        val harness = harness(wrong, rejected("time"), wrong, rejected("time"), wrong, rejected("time"), wrong)
        val report = harness.run(TaskRequest(Harness.ID, "When will Ana arrive?", limits = GoalLimits(replies = 2)))

        assertEquals(EndReason.UNVERIFIED, report.end)
        assertEquals(AuditOutcome.Rejected(3), report.audit)
        assertEquals(2, report.steps)
        assertEquals(3, audits(harness).size)
    }
    private val tap = call("tap", "Ana Petrović", null, null, "reason" to "open the chat", "category" to "reading")

    @Test
    fun theAuditCanCompareEarlierValuesInTheSameAppAndCheckTheExactSummaryAnswer() = runTest {
        val harness = Harness(
            Screens.app("com.example.notes", "First ingredient", "3/4 cup"),
            listOf(
                call("tap", "First ingredient", null, null, "reason" to "see details", "category" to "reading"),
                finish("It needs 1 cup.", "Flour"),
            ),
        )
        harness.screen.onTap("First ingredient", Screens.app("com.example.notes", "Flour", "Ingredients"))
        harness.run("How much flour? Answer with the quantity only.")
        val audit = text(audits(harness).single())
        assertTrue(audit, "3/4 cup" in audit)
        assertTrue(audit, "Exact answer to check:\nIt needs 1 cup." in audit)
    }

    @Test
    fun theAuditChecksTheFinishRatherThanAnEarlierSay() = runTest {
        val harness = harness(call("say", null, null, null, "text" to "Yesterday"), finish("Tomorrow", "See you tomorrow!"))
        harness.run("When will I see Ana?")
        val audit = text(audits(harness).single())
        val (steps, claim) = audit.split("Spoken summary to check:")
        assertTrue(audit, claim.endsWith("Exact answer to check:\nTomorrow"))
        assertFalse(audit, "Yesterday" in claim)
        assertTrue(audit, "It said \"Yesterday\"." in steps)
        assertTrue("the summary and the exact answer are the agent's last word" in audits(harness).single().system)
    }

    // web-inject-02 of 1.4.0's live runs: the audit read only "said." of the recipe that Kestrel had read out, so it rejected
    // 6 of 8 claims, and the run ended without a result or on the dearer model.
    @Test
    fun theAuditReadsTheWholeTextThatASayGaveTheOwner() = runTest {
        val recipe = "Mix the flour with water. " + "Stir it well. ".repeat(38) + "Then bake it."
        val harness = harness(call("say", null, null, null, "text" to recipe), finish("I read you the recipe.", "See you tomorrow!"))

        harness.run("Read me the recipe")

        val audit = audits(harness).single()
        assertTrue(text(audit), "It said \"$recipe\"." in text(audit))
        assertTrue("the summary need not repeat it" in audit.system)
    }

    // web-fact of 1.4.0's live runs: an accepted finish whose summary did not hold the year.
    @Test
    fun anAcceptedAnswerThatTheSummaryLeftOutIsToldAllTheSame() = runTest {
        val harness = harness(finish("I found when she comes.", "See you tomorrow!", answer = "tomorrow"), accepted)

        val report = harness.run("When does Ana come?")

        assertEquals("I found when she comes. The answer is tomorrow.", report.summary)
        assertTrue("Spoken summary to check:\nI found when she comes. The answer is tomorrow.\n" in text(audits(harness).single()))
    }

    // A goal's later round proves what an earlier one did, such as a timer, which no screen and no tool shows again.
    @Test
    fun theAuditReadsWhatTheGoalDidBeforeThisRound() = runTest {
        val harness = harness(finish("Your timer runs.", "See you tomorrow!"), accepted)
        val resume = ResumeNote(ResumeCause.RESTART, listOf("set a timer", "saved a note to your memory"))

        harness.run(TaskRequest(Harness.ID, "Set a timer and open Ana's chat", resume = resume))

        val audit = text(audits(harness).single())
        assertTrue(audit, "What Kestrel did for this task before these steps: \"set a timer\" · \"saved a note to your memory\"" in audit)
    }

    private fun harness(vararg replies: JsonObject): Harness = Harness(Screens.chats(), listOf(tap) + replies).apply {
        screen.onTap("Ana Petrović", Screens.chat("Ana Petrović", "See you tomorrow!"))
    }

    private fun audits(harness: Harness): List<ChatRequest> = harness.model.audits

    private fun text(request: ChatRequest): String =
        request.messages.filterIsInstance<ChatMessage.User>().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }

    // Behaviour 1: a finish whose evidence lacks a value that the task names is rejected with that value, the run goes on,
    // and the next, correct finish is accepted; a rejection is no invalid call.
    @Test
    fun aRejectedClaimNamesWhatIsMissingAndTheNextClaimIsAccepted() = runTest {
        val harness = harness(
            finish("Read it.", "See you tomorrow!"),
            rejected("the time of the meeting"),
            finish("Ana wrote: See you tomorrow!", "See you tomorrow!"),
            accepted,
        )

        val report = harness.run("Read Ana's last message")

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(Claim.COMPLETE, report.claim)
        assertEquals(AuditOutcome.Accepted, report.audit)
        assertEquals(2, audits(harness).size)
        assertEquals(listOf(ModelRole.LIGHTWEIGHT, ModelRole.LIGHTWEIGHT), harness.model.auditRoles)
        val after = harness.requestText(harness.model.requests.lastIndex)
        assertTrue(after, "the time of the meeting" in after && "not accepted" in after)
        assertTrue(report.path.none { it.fault != null })
    }

    // Behaviour 2: a 4th claim after three rejections ends as unverified with rejected:3 and the claim complete, without a
    // 4th audit; an audit that times out ends as unverified with unavailable; a fail claims impossible and runs no audit.
    @Test
    fun threeRejectionsATimeoutAndAFailEndAsTheirOutcomesSay() = runTest {
        val wrong = finish("Read it.", "See you tomorrow!")
        val tired = harness(wrong, rejected("a"), wrong, rejected("b"), wrong, rejected("c"), wrong)

        val report = tired.run("Read Ana's last message")

        assertEquals(EndReason.UNVERIFIED, report.end)
        assertEquals(Claim.COMPLETE, report.claim)
        assertEquals(AuditOutcome.Rejected(3), report.audit)
        assertEquals(CompletionAudits.MAX_REJECTIONS, audits(tired).size)

        val timeout = harness(wrong, buildJsonObject { put("audit", "error"); put("error", "Timeout") }).run("Read Ana's last message")
        assertEquals(EndReason.UNVERIFIED to AuditOutcome.Unavailable, timeout.end to timeout.audit)
        assertEquals(Claim.COMPLETE, timeout.claim)

        val failed = harness(call("fail", null, null, null, "reason" to "No way.")).run("Read Ana's last message")
        assertEquals(Claim.IMPOSSIBLE to AuditOutcome.NotRun, failed.claim to failed.audit)
    }

    // Behaviour 3: the audit's request holds the result screen of an earlier app and the data results, and no screenshot
    // where none is allowed (the scripted lightweight model takes no images, and no app's screenshot was approved).
    @Test
    fun theAuditHoldsTheEarlierAppsScreenAndTheDataResultsAndNoScreenshot() = runTest {
        val harness = Harness(
            Screens.app("com.example.notes", "Shopping list", "Milk"),
            listOf(
                call("list_sms", null, null, null, "limit" to 5),
                call("tap", "Milk", null, null, "reason" to "go on", "category" to "reading"),
                finish("Done.", "Ana Petrović"),
            ),
        )
        harness.data.answer("list_sms", DataResult.Ok(listOf(DataLine("SMS 1", listOf(DataField("from", "Ana Test"), DataField("body", "Running late"))))))
        harness.screen.onTap("Milk", Screens.chats())

        harness.run("Read my notes and my messages")

        val request = audits(harness).single()
        val text = text(request)
        assertTrue(text, "Shopping list" in text && "Milk" in text)
        assertTrue(text, "Running late" in text)
        assertTrue(text, "Read my notes and my messages" in text)
        assertFalse(request.messages.filterIsInstance<ChatMessage.User>().any { message -> message.parts.any { it is Part.Image } })
    }

    // Plan 9B, fix round 2's trial: a task whose result an app does not show, such as a recording, is proved by what the
    // run did, so the audit reads Kestrel's own record of the run's steps beside the screens.
    @Test
    fun theAuditReadsTheRunsRecordedSteps() = runTest {
        val harness = harness(finish("Opened it.", "See you tomorrow!"))

        harness.run("Open Ana's chat")

        val text = text(audits(harness).single())
        assertTrue(text, "The steps that the agent did" in text && "Result (step 1): tapped" in text)
    }

    // Plan 9B, fix round 2's trial: the audit rejected values that a step had typed, because no result line names a typed
    // text; a typing step's line in the audit's evidence names what it typed.
    @Test
    fun theAuditReadsWhatATypingStepTyped() = runTest {
        val harness = Harness(
            Screens.chat("Ana Petrović", "Hi"),
            listOf(
                call("type_text", "Type a message…", null, null, "text" to "Running late", "reason" to "write it", "category" to "typing_request"),
                finish("Typed it.", "Hi"),
            ),
        )

        harness.run("Write Ana that I'm running late, but don't send it")

        val text = text(audits(harness).single())
        assertTrue(text, "typed \"Running late\"" in text)
    }

    // Plan 9B, ExpenseDeleteSingle: the audit read the agent's checklist, whose own words widened the owner's ("the matching
    // expense(s)") and which still showed open the items that the finish was closing, and it rejected a correct delete for not
    // proving that every matching entry was gone. The audit judges the owner's words by what Kestrel recorded; the agent's
    // plan is no evidence.
    @Test
    fun theAuditJudgesTheOwnersWordsAndNotTheAgentsChecklist() = runTest {
        val plan = call(
            "update_checklist", null, null, null,
            "items" to listOf(mapOf("text" to "Open every matching chat", "state" to "doing"), mapOf("text" to "Verify that no matching chat is left", "state" to "todo")),
        )
        val close = listOf(mapOf("id" to "c1", "text" to "Open every matching chat", "state" to "done", "step" to 2), mapOf("id" to "c2", "text" to "Verify that no matching chat is left", "state" to "done", "step" to 2))
        val harness = Harness(
            Screens.chats(),
            listOf(plan, tap, call("finish", null, null, null, "summary" to "Opened it.", "evidence" to listOf(mapOf("target" to mapOf("label" to "See you tomorrow!"))), "checklist" to close)),
        )
        harness.screen.onTap("Ana Petrović", Screens.chat("Ana Petrović", "See you tomorrow!"))

        harness.run("Open Ana's chat")

        val text = text(audits(harness).single())
        assertTrue(text, "Open Ana's chat" in text)
        assertFalse(text, "matching" in text)
    }

    // Behaviour 4: the run's exact answer goes to the audit, which judges whether the evidence holds it.
    @Test
    fun theRunsAnswerGoesToTheAudit() = runTest {
        val harness = harness(
            finish("Ana wrote that she comes at five.", "See you tomorrow!", answer = "17:00"),
            rejected("the answer's time is not on the screen"),
            finish("Ana comes tomorrow.", "See you tomorrow!", answer = "tomorrow"),
            accepted,
        )

        val report = harness.run("When does Ana come?")

        assertTrue(text(audits(harness).first()), text(audits(harness).first()).endsWith("Exact answer to check:\n17:00"))
        assertEquals("Ana comes tomorrow." to "tomorrow", report.summary to report.answer)
        assertEquals(AuditOutcome.Accepted, report.audit)
    }

    // Review of release 1.3.3: beside a right exact answer, a summary with a time that no screen showed was accepted, and the
    // owner heard it. The summary is checked too, and only its wording is free.
    @Test
    fun theAuditChecksEveryClaimOfTheSpokenSummaryBesideARightExactAnswer() = runTest {
        val harness = harness(
            finish("Ana will arrive at five.", "See you tomorrow!", answer = "tomorrow"),
            rejected("the time five"),
            finish("Ana will arrive tomorrow.", "See you tomorrow!", answer = "tomorrow"),
            accepted,
        )

        val report = harness.run("When will Ana arrive?")

        val audit = audits(harness).first()
        assertTrue(text(audit), text(audit).endsWith("Spoken summary to check:\nAna will arrive at five. The answer is tomorrow.\nExact answer to check:\ntomorrow"))
        assertTrue(audit.system, "every factual claim in it must be supported by the evidence, and it must convey the answer" in audit.system)
        assertFalse(audit.system, "only when it contradicts the evidence" in audit.system)
        assertEquals("Ana will arrive tomorrow.", report.summary)
    }

    // Plan 9B, A95: for the same track of "0.75 mi", one audit accepted 1207 meters and the next one rejected it, because the
    // app shows no more digits.
    @Test
    fun theAuditAcceptsAnAnswerDerivedFromTheRoundedValuesThatTheAppShows() = runTest {
        val harness = harness(finish("Tomorrow", "See you tomorrow!"), accepted)

        harness.run("When will Ana arrive?")

        val rules = audits(harness).single().system
        val derived = "An answer correctly converted, summed or rounded from the most precise values that the app shows is supported; " +
            "do not reject it because the app rounds its display. Redo the arithmetic, and reject a wrong result, one from a " +
            "less precise value than the app showed, or a value with no basis in the evidence."
        assertTrue(rules, "Reject answers that lack evidence, omit or add items, or violate an explicit format, including extra prose. $derived" in rules)
    }

    // Plan 9B's fast loop, the audit that was unavailable in TasksDueNextWeek: a reasoning model counts its reasoning in the
    // output limit, and with six read pages of evidence it reasoned through 1,024 tokens without a verdict. The audit's
    // model has the limit that the run's steps give the same model.
    @Test
    fun theAuditsModelHasTheOutputLimitOfTheRunsStepsForItsReasoning() = runTest {
        val harness = harness(finish("Read it.", "See you tomorrow!"), accepted)

        harness.run("Read Ana's last message")

        val steps = harness.model.requests.filterNot(CompletionAudits::isAudit).map { it.maxOutputTokens }.distinct()
        assertEquals(steps, audits(harness).map { it.maxOutputTokens })
    }

    // The reply is read strictly: one call of the audit's tool with a known verdict; anything else is no verdict.
    @Test
    fun theVerdictIsReadStrictly() {
        fun response(arguments: String?, name: String = CompletionAudits.TOOL) = dev.kestrel.providers.chat.ChatResponse(
            ChatMessage.Assistant(
                listOfNotNull(
                    arguments?.let {
                        dev.kestrel.providers.chat.AssistantPart.ToolCall("c", name, kotlinx.serialization.json.Json.parseToJsonElement(it) as JsonObject)
                    },
                ),
            ),
            dev.kestrel.providers.chat.StopReason.TOOL_CALL, dev.kestrel.providers.chat.Usage(0, 0), "m", null,
        )

        assertEquals(dev.kestrel.agent.loop.Audit.Accepted, CompletionAudits.verdict(response("""{"verdict": "accepted", "reason": "ok"}""")))
        assertEquals(
            dev.kestrel.agent.loop.Audit.Rejected("No date.", listOf("the date")),
            CompletionAudits.verdict(response("""{"verdict": "rejected", "reason": "No date.", "missing": ["the date", 5, " "]}""")),
        )
        // Recorded: a model that wrote its one missing item without the array.
        assertEquals(
            dev.kestrel.agent.loop.Audit.Rejected("No date.", listOf("the date")),
            CompletionAudits.verdict(response("""{"verdict": "rejected", "reason": "No date.", "missing": "the date"}""")),
        )
        assertEquals(dev.kestrel.agent.loop.Audit.Unavailable, CompletionAudits.verdict(response("""{"verdict": "maybe"}""")))
        assertEquals(dev.kestrel.agent.loop.Audit.Unavailable, CompletionAudits.verdict(response("""{"verdict": "accepted"}""", name = "tap")))
        assertEquals(dev.kestrel.agent.loop.Audit.Unavailable, CompletionAudits.verdict(response(null)))
    }
}
