package dev.kestrel.agent

import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceBudgets
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.loop.RunGuidance
import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The index's files through the `skill` tool (spec 22.6.2 for the instructions domain; plan 8C). */
class SkillToolTest {
    private val fail = call("fail", null, null, null, "reason" to "I stop here.")
    private val always = FakeGuidance.file("kestrel-instructions", Applies.Always, "Answer in English.\n", path = "instructions/kestrel-instructions.md")
    private val travel = FakeGuidance.file("travel", Applies.OnDemand, "Book with Ana.\n", description = "How the owner books trips.")
    private val recipes = FakeGuidance.file("recipes", Applies.OnDemand, "Salt last.\n", description = "Cooking notes.")

    private fun skill(vararg arguments: Pair<String, Any?>) = call("skill", null, null, null, *arguments)

    private fun Harness.results() = goal.events.filterIsInstance<TurnEvent.ResultSent>()

    // Spec 22.6.2 and 22.5.4: a load is the owner's text in the step's result, under its header, and the first load of a
    // file counts as a data step with progress.
    @Test
    fun skillWithANameLoadsAnOnDemandFileIntoTheStepsResult() = runTest {
        val harness = Harness(Screens.chats(), listOf(skill("name" to "travel"), fail)).apply { guidance.files = listOf(travel) }

        harness.run("Book a trip")

        val result = harness.results().first()
        assertEquals(CallStatus.DONE, result.status)
        assertEquals("Result (step 1): loaded the owner's instructions \"travel\".\n" + GuidanceText.file(travel.path, travel.text), result.line)
        assertTrue(harness.requestText(1).contains(GuidanceText.file(travel.path, travel.text)))
    }

    // Spec 22.6.2: while a step that holds a text is in the request, loading it again says so; a file of the standing
    // block is in the context already.
    @Test
    fun aTextThatTheRequestHoldsIsNotLoadedAgain() = runTest {
        val harness = Harness(Screens.chats(), listOf(skill("name" to "travel"), skill("name" to "Travel"), skill("name" to "kestrel-instructions"), fail))
            .apply { guidance.files = listOf(always, travel) }

        harness.run("Book a trip")

        val lines = harness.results().take(3).map { it.line!! }
        assertEquals(listOf(CallStatus.DONE, CallStatus.FAILED, CallStatus.FAILED), harness.results().take(3).map { it.status })
        assertEquals("Result (step 2): Already loaded at step 1.", lines[1])
        assertEquals("Result (step 3): Already in the context.", lines[2])
    }

    // Spec 22.6.2: a query finds the files whose name or description hold at least half of its words, best first.
    @Test
    fun aQueryFindsTheFilesWhoseNameOrDescriptionHoldHalfItsWords() = runTest {
        val harness = Harness(Screens.chats(), listOf(skill("query" to "owner trips plane"), skill("query" to "garden"), fail))
            .apply { guidance.files = listOf(travel, recipes) }

        harness.run("Book a trip")

        val (found, none) = harness.results().take(2)
        assertEquals("Result (step 1): found 1 match for the query.\n" + GuidanceText.INDEX_HEADER + "\n- travel: How the owner books trips.", found.line + "\n" + found.body)
        assertEquals("Result (step 2): found nothing for the query.", none.line)
    }

    // Spec 22.6.2: only what a search shows or a load brings passes the run's redactor, a description whole before it is
    // cut, so that no part of a secret across the cut is readable and a match or a load that does not enter leaves no
    // secret in the run's vault.
    @Test
    fun onlyTheMatchesThatASearchShowsAndATextThatALoadBringsEnterTheRunsVault() {
        val cut = FakeGuidance.file("alpha cards", Applies.OnDemand, "Pay.\n", description = "x".repeat(GuidanceText.DESCRIPTION_LIMIT - 5) + " 4111 1111 1111 1111")
        val unshown = FakeGuidance.file("beta cards", Applies.OnDemand, "Pay.\n", description = "Pay with 5555 5555 5555 4444. " + "y".repeat(250))
        val loaded = FakeGuidance.file("gamma", Applies.OnDemand, "Pay with 4000 0566 5566 5556.\n")
        val vault = Vault()
        val guidance = RunGuidance(listOf(cut, unshown, loaded), emptyList(), GuidanceBudgets.DEFAULT.copy(search = 150), Redactor(vault), emptyList<LauncherApp>(), null)

        val found = guidance.search("cards")!!.text.text

        assertTrue(found.contains("- alpha cards: xxxx"))
        assertFalse(found.contains("beta"))
        assertFalse(found.contains("1111"))
        assertEquals(1, vault.values.size)
        assertTrue(guidance.loadTokens(RunGuidance.Named.Instructions(loaded)) > 0)
        assertEquals(1, vault.values.size)
        assertFalse(guidance.load(RunGuidance.Named.Instructions(loaded)).text.text.contains("5556"))
        assertEquals(2, vault.values.size)
    }

    // Spec 22.6.2: a search counts the matches that it shows, and each match is one line, also when its description holds
    // line breaks.
    @Test
    fun aSearchCountsItsMatchesAndShowsEachOnOneLine() {
        val notes = FakeGuidance.file("notes", Applies.OnDemand, "Notes.\n", description = "Trips by train.\nTrips by plane.\r\nAnd by bus.")
        val guidance = RunGuidance(listOf(notes, travel), emptyList(), GuidanceBudgets.DEFAULT, Redactor(Vault()), emptyList<LauncherApp>(), null)

        val found = guidance.search("trips")!!

        assertEquals(2, found.count)
        assertEquals(GuidanceText.INDEX_HEADER + "\n- notes: Trips by train. Trips by plane. And by bus.\n- travel: How the owner books trips.", found.text.text)
    }

    // Spec 22.6.2: a load's line names the file as the index and a search name it, redacted by the run's redactor.
    @Test
    fun aLoadsLineNamesTheFileRedactedAsTheIndexDoes() = runTest {
        val name = "pay 4111 1111 1111 1111"
        val pay = FakeGuidance.file(name, Applies.OnDemand, "Pay last.\n", description = "Payments.", path = "instructions/pay.instructions.md")
        val harness = Harness(Screens.chats(), listOf(skill("name" to name), fail)).apply { guidance.files = listOf(pay) }

        harness.run("Book a trip")

        assertTrue(harness.requestText(0).contains("- pay [CARD_1]: Payments."))
        val line = harness.results().first().line!!
        assertTrue(line.startsWith("Result (step 1): loaded the owner's instructions \"pay [CARD_1]\".\n"))
        assertFalse(line.contains("4111"))
    }

    // Spec 22.6.2: a run holds at most 12,000 tokens of loaded texts, and a file past 5,000 tokens is cut with a line.
    @Test
    fun theRunsLoadedTextsKeepTheirBudgetAndALongFileIsCut() = runTest {
        val files = (1..3).map { FakeGuidance.file("long$it", Applies.OnDemand, "Keep it short. ".repeat(1_400), description = "Long $it.") }
        val harness = Harness(Screens.chats(), files.map { skill("name" to it.name) } + fail).apply { guidance.files = files }

        harness.run("Read my chats")

        val results = harness.results().take(3)
        assertEquals(listOf(CallStatus.DONE, CallStatus.DONE, CallStatus.FAILED), results.map { it.status })
        assertTrue(results[0].line!!.endsWith(GuidanceText.CUT_LINE))
        assertTrue(GuidanceText.tokens(results[0].line!!.substringAfter('\n')) <= 5_000)
        assertEquals("Result (step 3): This run has loaded as much as it can; work with what is loaded.", results[2].line)
    }

    // Spec 22.6.2: anything else fails with a reason that the model reads; the instructions files have no other files.
    @Test
    fun aFileOfAnInstructionsFileOrAnUnknownNameFailsWithItsReason() = runTest {
        val harness = Harness(Screens.chats(), listOf(skill("name" to "travel", "file" to "notes.md"), skill("name" to "nothing"), fail))
            .apply { guidance.files = listOf(travel) }

        harness.run("Book a trip")

        val lines = harness.results().take(2).map { it.line }
        assertEquals("Result (step 1): An instructions file has no other files to load.", lines[0])
        assertEquals("Result (step 2): Kestrel has no skill or instructions file with that name; use skill with a query to find one.", lines[1])
        assertFalse(harness.requestText(2).contains("Book with Ana."))
    }
}
