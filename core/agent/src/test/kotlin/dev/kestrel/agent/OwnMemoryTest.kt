package dev.kestrel.agent

import dev.kestrel.agent.goal.TraceEntry
import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceScope
import dev.kestrel.agent.guidance.MemoryEffect
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.MemoryRecall
import dev.kestrel.agent.guidance.MemoryWrite
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.Part
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A task whose work is a change of the owner's memory (spec 11.8, 14.5 and 22.5.2): it reads the change back, finishes by it and reports it. */
@OptIn(ExperimentalCoroutinesApi::class)
class OwnMemoryTest {
    private val stop = call("fail", null, null, null, "reason" to "Stop.")

    private fun memory(vararg arguments: Pair<String, Any>) = call("memory", null, null, null, *arguments)

    private fun add(entry: String) = memory("action" to "add", "entry" to entry)

    private fun recall(query: String) = memory("action" to "recall", "query" to query)

    private fun finish(step: Int, summary: String = "I'll remember it.") =
        call("finish", null, null, null, "summary" to summary, "evidence" to listOf(mapOf("step" to step)))

    // The command's own entries have no place in the pinned revision.
    private fun owner(pinned: List<MemoryEntry>, entries: List<MemoryEntry>, applies: Applies) =
        MemoryFile("memory/owner.md", "r-owner", "owner", applies, private = true, structured = false, entries, entries.map { entry -> pinned.indexOf(entry).takeIf { it >= 0 } })

    // A run whose store gives what the command wrote with the owner's yes, as StoreGuidance does from the command's pin.
    private fun harness(vararg replies: JsonObject, pinned: List<MemoryEntry> = emptyList(), applies: Applies = Applies.Always): Harness = Harness(Screens.chats(), replies.toList()).apply {
        var entries = pinned
        guidance.memory = listOf(owner(pinned, pinned, applies))
        repeat(replies.size) { owner.answers += Answer.Yes }
        guidance.writes.write = { ready ->
            fun entry(text: String) = when {
                " → " in text -> MemoryEntry.Alias(text.substringBefore(" → "), text.substringAfter(" → "))
                " = " in text -> MemoryEntry.Fact(text.substringBefore(" = "), text.substringAfter(" = "))
                else -> MemoryEntry.Note(text)
            }
            entries = when (val effect = ready.effect) {
                MemoryEffect.Add -> entries + entry(ready.shown)
                is MemoryEffect.Replace -> entries.map { if (it.decoded == effect.previous) entry(ready.shown) else it }
                is MemoryEffect.Remove -> entries.filterNot { it.decoded == ready.shown }
            }
            guidance.memory = listOf(owner(pinned, entries, applies))
            MemoryWrite.Done(ready.path)
        }
    }

    private fun result(harness: Harness, request: Int): String = harness.model.requests[request].messages.filterIsInstance<ChatMessage.ToolResult>().last().text

    private fun audit(harness: Harness): String =
        harness.model.audits.last().messages.filterIsInstance<ChatMessage.User>().single().parts.filterIsInstance<Part.Text>().single().text

    @Test
    fun aTaskThatOnlySavedANoteFinishesByCitingItAndTheAuditReadsWhatWasSaved() = runTest {
        val note = "The lamp's blue mode: hold the left key, then turn the wheel."
        val harness = harness(add(note), finish(1), stop)

        val report = harness.run("Without switching anything on, remember how the lamp's blue mode works")

        assertEquals(harness.requestText(harness.model.requests.lastIndex), EndReason.FINISHED, report.end)
        assertTrue(audit(harness), note in audit(harness))
    }

    @Test
    fun aRecallThatFoundSomethingIsEvidenceAndTheAuditReadsIt() = runTest {
        val harness = harness(recall("gate colour"), finish(1, "The gate is blue."), stop, pinned = listOf(MemoryEntry.Fact("gate colour", "blue")))

        val report = harness.run("What colour is the gate?")

        assertEquals(EndReason.FINISHED, report.end)
        assertTrue(audit(harness), "gate colour = blue" in audit(harness))
    }

    @Test
    fun theAuditCanInterpretASavedNameWithoutSeeingUnrelatedFacts() = runTest {
        val finish = call("finish", null, null, null, "summary" to "Done.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Ana Petrović"))))
        val harness = harness(
            finish,
            pinned = listOf(MemoryEntry.Fact("morning rounds", "show Ana in Chats"), MemoryEntry.Fact("gate colour", "green")),
        )

        harness.run("Do morning rounds")

        val facts = harness.requestText(0).lineSequence().single { "show Ana in Chats" in it }
        val evidence = audit(harness)
        assertTrue("the audit lacks the saved meaning of the task", facts in evidence)
        assertFalse("the audit includes an unrelated fact", "gate colour" in evidence)
    }

    @Test
    fun aRecallWithoutAMatchIsNoEvidence() = runTest {
        val harness = harness(recall("passport"), finish(1), stop)

        assertEquals(EndReason.FAILED_BY_MODEL, harness.run("Where is my passport?").end)
    }

    @Test
    fun theOwnersNoIsNoEvidenceAndNoChange() = runTest {
        val harness = harness(add("The lamp has a blue mode."), finish(1), stop)
        harness.owner.answers.clear()
        harness.owner.answers += Answer.No

        val report = harness.run("Remember the lamp's blue mode")

        assertEquals(EndReason.FAILED_BY_MODEL, report.end)
        assertEquals(emptyList<String>(), report.ledger)
        assertFalse(report.acted)
    }

    @Test
    fun aCommandRecallsWhatItAddedChangedAndRemoved() = runTest {
        val harness = harness(
            add("lamp = blue mode by the left key"), recall("lamp mode"),
            memory("action" to "change", "entry" to "lamp = blue mode by the left key", "replacement" to "lamp = blue mode by the right key"), recall("lamp mode"),
            memory("action" to "remove", "entry" to "lamp = blue mode by the right key"), recall("lamp mode"),
            stop,
        )

        harness.run("Remember how the lamp works")

        assertTrue(result(harness, 2), "lamp = blue mode by the left key" in result(harness, 2))
        assertTrue(result(harness, 4), "lamp = blue mode by the right key" in result(harness, 4))
        assertFalse(result(harness, 4), "left key" in result(harness, 4))
        assertTrue(result(harness, 6), MemoryRecall.NONE in result(harness, 6))
    }

    @Test
    fun anAliasThatTheCommandSavedResolvesAtOnce() = runTest {
        val harness = harness(
            add("coach → contact Vera Testova"), call("find_contact", null, null, null, "name" to "coach"),
            add("the cabin → Fixture Street 7"), call("navigate", null, null, null, "app" to "waze", "to" to "the cabin"), stop,
        )
        harness.data.answer("find_contact", DataResult.Ok(listOf(DataLine("contact 1", listOf(DataField("name", "Vera Testova"))))))
        harness.data.answer("navigate", DataResult.Opens(IntentSpec(IntentSpec.VIEW, "waze://?q=x", packageName = "com.waze"), "Kestrel opened the route."))

        harness.run("Remember who my coach is and where the cabin is, then find them")

        assertEquals(listOf("Vera Testova", "Fixture Street 7"), harness.data.names)
    }

    // Spec 22.5.3: a scoped file enters with its app, after the command changed it.
    @Test
    fun aScopedFileEntersAsTheCommandChangedIt() = runTest {
        val viber = Applies.Scoped(listOf(GuidanceScope.App("com.viber.voip")))
        val harness = harness(
            memory("action" to "change", "entry" to "sticker = the red one", "replacement" to "sticker = the blue one"),
            call("open_app", null, null, null, "name" to "Viber", "reason" to "Opening Viber"), stop,
            pinned = listOf(MemoryEntry.Fact("sticker", "the red one")), applies = viber,
        )
        harness.screen.onOpen(Screens.app("com.viber.voip", "Chats"))

        harness.run("Remember that my sticker is the blue one, then show the messenger")

        assertTrue(result(harness, 2), "sticker = the blue one" in result(harness, 2))
        assertFalse(result(harness, 2), "the red one" in result(harness, 2))
    }

    // Spec 22.8.2: a use of an entry in the very task that wrote it is no sign that it helps.
    @Test
    fun theLearningLoopCountsNoEntryThatTheCommandItselfWrote() = runTest {
        val harness = harness(add("lamp = blue"), recall("lamp gate"), finish(1), pinned = listOf(MemoryEntry.Fact("gate", "green")))

        harness.run("Remember the lamp")

        assertEquals(listOf(0), harness.guidance.uses.recorded.single().entries.map { it.index })
    }

    @Test
    fun theReportNamesEachChangeWithoutItsContent() = runTest {
        val harness = harness(
            add("lamp = blue"), memory("action" to "change", "entry" to "lamp = blue", "replacement" to "lamp = green"),
            memory("action" to "remove", "entry" to "lamp = green"), stop,
        )

        val report = harness.run("Remember the lamp")

        assertEquals(listOf("saved a note to your memory", "changed an entry of your memory", "removed an entry from your memory"), report.ledger)
        assertEquals(report.ledger, harness.goal.traces.filterIsInstance<TraceEntry.Did>().map { it.line })
        assertTrue(report.acted)
    }

    // The store can have the entry already when "stop" cuts the wait for its answer.
    @Test
    fun aStopWhileTheEntryIsWrittenCountsAsActed() = runTest {
        val harness = harness(add("lamp = blue"), stop)
        harness.guidance.writes.onApply = { CompletableDeferred<Unit>().await() }
        val run = launch { harness.run("Remember the lamp") }
        runCurrent()

        run.cancel(TaskCancellation(EndReason.CANCELLED))
        run.join()

        assertTrue(harness.reports.single().acted)
    }
}
