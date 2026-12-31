package dev.kestrel.agent.loop

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Harness
import dev.kestrel.agent.Screens
import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.SteerChannel
import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.MemoryRecall
import dev.kestrel.agent.guidance.MemoryRefusal
import dev.kestrel.agent.guidance.MemorySource
import dev.kestrel.agent.guidance.MemorySpot
import dev.kestrel.agent.guidance.MemoryTexts
import dev.kestrel.agent.guidance.MemoryWrite
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.safety.Mode
import dev.kestrel.safety.TaskAllowance
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `memory` tool (spec 22.5.5; D44; plan 8E). */
class MemoryToolTest {
    private fun harness(vararg calls: Pair<String, Array<Pair<String, Any>>>) = Harness(
        Screens.chats(),
        calls.map { (tool, arguments) -> call(tool, null, null, null, *arguments) } + call("fail", null, null, null, "reason" to "Stop."),
    )

    private fun memory(vararg arguments: Pair<String, Any>) = "memory" to arrayOf(*arguments)

    private fun file(path: String, vararg entries: MemoryEntry, private: Boolean = false) =
        MemoryFile(path, "r-$path", path.substringAfterLast('/').substringBefore('.'), Applies.Always, private, structured = false, entries = entries.toList())

    // The model's view of a step's result: the tool result that the next request carried (the first step's: the second request's).
    private fun result(harness: Harness, request: Int = 1): String = harness.model.requests[request].messages.filterIsInstance<ChatMessage.ToolResult>().last().text

    @Test
    fun recallGivesTheMatchingEntriesBestFirst() = runTest {
        val harness = harness(memory("action" to "recall", "query" to "gate code colour"))
        harness.guidance.memory = listOf(
            file("memory/owner.md", MemoryEntry.Fact("gate colour", "blue"), MemoryEntry.Fact("gate code", "on the card by the door"), MemoryEntry.Note("I prefer Waze.")),
        )

        harness.run("What colour is the gate?")

        val text = result(harness)
        assertTrue(text.contains(GuidanceText.RECALL_HEADER))
        assertTrue(text.indexOf("gate colour = blue") < text.indexOf("gate code = on the card by the door"))
        assertFalse(text.contains("Waze"))
    }

    // Spec 22.5.5: private entries are the owner's memory too; only the matches go to the model.
    @Test
    fun recallReadsPrivateEntriesAndOnlyTheMatches() = runTest {
        val harness = harness(memory("action" to "recall", "query" to "mom"))
        harness.guidance.memory = listOf(file("memory/converted.facts", MemoryEntry.Alias("mom", "contact Mama"), MemoryEntry.Fact("bank", "Intesa"), private = true))

        harness.run("Who is mom?")

        assertTrue(result(harness).contains("mom → contact Mama"))
        assertFalse(result(harness).contains("Intesa"))
    }

    @Test
    fun aRecallWithoutAMatchSaysSo() = runTest {
        val harness = harness(memory("action" to "recall", "query" to "passport"))
        harness.guidance.memory = listOf(file("memory/owner.md", MemoryEntry.Fact("gate colour", "blue")))

        harness.run("Where is my passport?")

        assertTrue(result(harness).contains(MemoryRecall.NONE))
    }

    // Plan 8H, decision 21 (behaviour 15): who asked for a memory write is the run's own allowance at that step, never the
    // model's: the request's or the steering's verb of remembering, never an answer to the model's question.
    @Test
    fun anAddIsOwnerAskedOnlyWhileTheRunsAllowanceHoldsRemembering() = runTest {
        fun sources(harness: Harness) = harness.guidance.writes.checks.filterIsInstance<MemoryChange.Add>().map { it.source }
        val add = memory("action" to "add", "entry" to "mom → contact Mama")
        val asked = harness(add).apply { owner.answers += Answer.Yes }
        val proposed = harness(add).apply { owner.answers += Answer.Yes }
        val reminder = harness(add).apply { owner.answers += Answer.No }
        val steered = harness(add, add).apply { owner.answers += listOf(Answer.Yes, Answer.Yes) }
        var steer = true
        steered.goal.onTake = {
            if (steered.model.requests.size == 1 && steer) steered.goal.steering += Steer("and remember that mom is Mama", SteerChannel.TYPED).also { steer = false }
        }
        val answered = harness("ask_user" to arrayOf("question" to "Should I keep it?"), add).apply { owner.answers += listOf(Answer.Text("yes, remember it"), Answer.Yes) }
        val forged = harness(memory("action" to "add", "entry" to "mom → contact Mama", "source" to "owner-asked")).apply { owner.answers += Answer.Yes }

        asked.run("Remember that mom is Mama")
        proposed.run("Open Viber")
        reminder.run("Please remember not to call mom")
        steered.run("Open Viber")
        answered.run("Open Viber")
        forged.run("Open Viber")

        assertEquals(listOf(MemorySource.OWNER_ASKED), sources(asked))
        assertEquals(listOf(MemorySource.MODEL_PROPOSED), sources(proposed))
        assertEquals(listOf(MemorySource.MODEL_PROPOSED), sources(reminder))
        assertTrue(reminder.guidance.writes.applied.isEmpty())
        assertEquals(listOf(MemorySource.MODEL_PROPOSED, MemorySource.OWNER_ASKED), sources(steered))
        assertEquals(listOf(MemorySource.MODEL_PROPOSED), sources(answered))
        assertEquals(listOf(MemorySource.MODEL_PROPOSED), sources(forged))
        // Remembering changes nothing that the allowance's sentence says, so the steering's message repeats none.
        val steering = steered.goal.events.filterIsInstance<TurnEvent.MessageSent>().single { it.kind == MessageKind.STEERING }
        assertFalse(steering.text.contains(TaskAllowance.NONE.describe(Mode.STANDARD)))
    }

    // Spec 22.5.5: Kestrel's code checks the entry, asks the owner, and only his yes makes Kestrel's own revision.
    @Test
    fun addAsksTheOwnerAndWritesOnlyAfterHisYes() = runTest {
        val harness = harness(memory("action" to "add", "entry" to "mom → contact Mama"))
        harness.owner.answers += Answer.Yes

        harness.run("Remember that mom is Mama")

        assertEquals(listOf<MemoryChange>(MemoryChange.Add("mom → contact Mama", "owner", MemorySource.OWNER_ASKED)), harness.guidance.writes.checks)
        assertEquals("Remember this: 'mom → contact Mama'?" to AnswerKind.MEMORY, harness.owner.asked.single())
        assertEquals(MemoryAuthor.KESTREL, harness.guidance.writes.applied.single().second)
        assertTrue(result(harness).contains("Changed with the owner's yes: memory/owner.md."))
    }

    @Test
    fun theOwnersNoWritesNothing() = runTest {
        val harness = harness(memory("action" to "remove", "entry" to "gate colour"))
        harness.owner.answers += Answer.No

        harness.run("Forget the gate colour")

        assertEquals(1, harness.owner.asked.size)
        assertTrue(harness.guidance.writes.applied.isEmpty())
        assertTrue(result(harness).contains(MemoryTexts.DECLINED))
    }

    // Spec 22.5.5: a change that Kestrel's code refuses asks the owner nothing, and the model reads why. (A placeholder that the
    // run's vault does not hold never reaches the tool: the call's own check refuses it first.)
    @Test
    fun aRefusalOfKestrelsCodeAsksNothing() = runTest {
        val harness = harness(memory("action" to "add", "entry" to "card = 4111 1111 1111 1111"))
        harness.guidance.writes.decide = { MemoryCheck.Refused(MemoryRefusal.SECRET) }

        harness.run("Remember my card")

        assertTrue(harness.owner.asked.isEmpty())
        assertTrue(result(harness).contains(MemoryTexts.refused(MemoryRefusal.SECRET)))
    }

    // Plan 8E: the text channel's "Edit…" gives the entry as the owner wants it, which Kestrel checks and asks about again,
    // in the file that the first question named.
    @Test
    fun anEditedEntryIsCheckedAndAskedAboutAgain() = runTest {
        val harness = harness(memory("action" to "add", "entry" to "mom → contact Mama"))
        harness.owner.answers += listOf(Answer.Text("mom → contact Mama Petrović"), Answer.Yes)

        harness.run("Remember mom")

        assertEquals(
            listOf(MemoryChange.Add("mom → contact Mama", "owner", MemorySource.OWNER_ASKED), MemoryChange.Edited("mom → contact Mama Petrović", "memory/owner.md", null)),
            harness.guidance.writes.checks,
        )
        assertEquals("Remember this: 'mom → contact Mama Petrović'?", harness.owner.asked[1].first)
        assertEquals("mom → contact Mama Petrović", harness.guidance.writes.applied.single().first.shown)
    }

    // Review: the edit of a change keeps the entry that the change resolved, so the yes replaces that entry and adds nothing.
    @Test
    fun anEditedChangeKeepsItsTarget() = runTest {
        val harness = harness(memory("action" to "change", "entry" to "gate colour", "replacement" to "gate colour = red"))
        harness.owner.answers += listOf(Answer.Text("gate colour = green"), Answer.Yes)

        harness.run("The gate is green now")

        val edited = harness.guidance.writes.checks[1] as MemoryChange.Edited
        assertEquals(MemorySpot("memory/owner.md", 0, "r-owner"), edited.spot)
        assertEquals("Change 'entry 0' to 'gate colour = green'?", harness.owner.asked[1].first)
    }

    // Review (D44): the owner's yes authorizes exactly what he heard or read, so an entry of 1,000 characters is asked whole.
    @Test
    fun aLongEntryIsAskedWhole() = runTest {
        val entry = "note " + "n".repeat(995)
        val harness = harness(memory("action" to "add", "entry" to entry))
        harness.owner.answers += Answer.No

        harness.run("Remember this long note")

        assertEquals("Remember this: '$entry'?" to AnswerKind.MEMORY, harness.owner.asked.single())
    }

    // The owner's yes approves what the question showed: a file that changed meanwhile is not written.
    @Test
    fun aFileThatChangedSinceTheQuestionIsNotWritten() = runTest {
        val harness = harness(memory("action" to "change", "entry" to "gate colour", "replacement" to "gate colour = red"))
        harness.owner.answers += Answer.Yes
        harness.guidance.writes.write = { MemoryWrite.Changed }

        harness.run("The gate is red now")

        assertTrue(result(harness).contains(MemoryTexts.CHANGED))
    }

    // A store that fails to write is no change of the file meanwhile: the model reads the honest failure, so that it does not
    // check again and ask the owner a second time.
    @Test
    fun aStoreThatFailsToWriteIsAFailureAfterOneQuestion() = runTest {
        val harness = harness(memory("action" to "add", "entry" to "mom → contact Mama"))
        harness.owner.answers += Answer.Yes
        harness.guidance.writes.write = { throw IllegalStateException("store") }

        harness.run("Remember that mom is Mama")

        assertEquals(1, harness.owner.asked.size)
        assertTrue(result(harness).contains(MemoryTexts.FAILED))
    }

    // A store that fails to check asks the owner nothing.
    @Test
    fun aStoreThatFailsToCheckAsksNothing() = runTest {
        val harness = harness(memory("action" to "add", "entry" to "mom → contact Mama"))
        harness.guidance.writes.decide = { throw IllegalStateException("store") }

        harness.run("Remember that mom is Mama")

        assertTrue(harness.owner.asked.isEmpty())
        assertTrue(result(harness).contains(MemoryTexts.FAILED))
    }

    // The owner's question is no store's call: a channel that fails ends the task as it does for ask_user, and nothing is written.
    @Test
    fun aChannelThatFailsEndsTheTaskAsForAskUser() = runTest {
        suspend fun failed(harness: Harness): Pair<Throwable?, EndReason> {
            harness.owner.onAsk = { throw IllegalStateException("channel") }
            val thrown = runCatching { harness.run("Remember that mom is Mama") }.exceptionOrNull()
            return thrown to harness.reports.single().end
        }
        val asking = harness("ask_user" to arrayOf<Pair<String, Any>>("question" to "Which Mama?"))
        val remembering = harness(memory("action" to "add", "entry" to "mom → contact Mama"))

        val asked = failed(asking)
        val remembered = failed(remembering)

        assertEquals("channel", asked.first?.message)
        assertEquals(EndReason.KESTREL_ERROR, asked.second)
        assertEquals(asked.first?.javaClass to asked.first?.message, remembered.first?.javaClass to remembered.first?.message)
        assertEquals(asked.second, remembered.second)
        assertTrue(remembering.guidance.writes.applied.isEmpty())
    }

    // Plan 8E: after the owner's last edit the question offers no "Edit…" any more, so that no edit goes unasked.
    @Test
    fun theLastRoundIsAskedWithoutEdit() = runTest {
        val harness = harness(memory("action" to "add", "entry" to "mom → contact Mama"))
        harness.owner.answers += listOf(Answer.Text("mom → contact Mama P."), Answer.Text("mom → contact Mama Petrović"), Answer.No)

        harness.run("Remember mom")

        assertEquals(listOf(AnswerKind.MEMORY, AnswerKind.MEMORY, AnswerKind.MEMORY_FINAL), harness.owner.asked.map { it.second })
        assertEquals("Remember this: 'mom → contact Mama Petrović'?", harness.owner.asked.last().first)
        assertTrue(harness.guidance.writes.applied.isEmpty())
        assertTrue(result(harness).contains(MemoryTexts.DECLINED))
    }

    // Spec 22.5.5: each action takes its own arguments; anything else is an invalid call, which the model reads.
    @Test
    fun anActionWithoutItsArgumentsIsAnInvalidCall() = runTest {
        val harness = harness(memory("action" to "add"), memory("action" to "remember", "entry" to "x"))

        harness.run("Remember")

        assertTrue(harness.guidance.writes.checks.isEmpty())
        assertTrue(harness.owner.asked.isEmpty())
        assertTrue(result(harness, request = 1).startsWith("The argument entry is missing.\n"))
        assertTrue(result(harness, request = 2).startsWith("The argument action must be one of: recall, add, change, remove.\n"))
    }
}
