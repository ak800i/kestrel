package dev.kestrel.conversation.local

import dev.kestrel.agent.goal.HistoryQuery
import dev.kestrel.agent.goal.TraceEntry
import dev.kestrel.agent.guidance.MemoryAuthor
import dev.kestrel.agent.guidance.MemoryChange
import dev.kestrel.agent.guidance.MemoryCheck
import dev.kestrel.agent.guidance.MemoryRefusal
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.AnswerKind
import dev.kestrel.agent.testing.FakeMemoryWrites
import dev.kestrel.agent.testing.FakeOwner
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.channel.Dialogue
import dev.kestrel.conversation.channel.RequestQuestion
import dev.kestrel.conversation.context.RecordText
import dev.kestrel.conversation.model.ChannelAnswer
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.ConversationSnapshot
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.store.ArchivedConversationStore
import dev.kestrel.conversation.store.HistorySearch
import dev.kestrel.conversation.testing.ManualConversationClock
import dev.kestrel.conversation.testing.MemoryArchive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LocalRequestsTest {
    private class FakeDialogue : Dialogue {
        val answers = ArrayDeque<ChannelAnswer>()
        val asked = mutableListOf<Triple<String, RequestQuestion, String>>()

        override suspend fun say(text: String) = Unit

        override suspend fun question(text: String, kind: RequestQuestion, spoken: String, choices: List<String>, highest: Int): ChannelAnswer {
            asked += Triple(text, kind, spoken)
            return answers.removeFirstOrNull() ?: ChannelAnswer.Silence
        }
    }

    private val day = ArchivedConversationStore.DAY_MILLIS
    private val clock = ManualConversationClock()
    private val archive = MemoryArchive()
    private val scope = TestScope()
    private val store = ArchivedConversationStore(archive, scope.backgroundScope) {}
    private val search = HistorySearch(store, { 30 }, clock)
    private val memory = FakeMemoryWrites()
    private val session = FakeMemoryWrites()
    private val owner = FakeOwner()
    private val dialogue = FakeDialogue()
    private val updates = object : RequestUpdates {
        val answers = mutableListOf<Boolean>()

        override suspend fun check(): String = "Kestrel 1.6.0 is up to date."

        override suspend fun update(agrees: suspend (String) -> Boolean): String {
            answers += agrees("Download 68 MB?")
            return if (answers.last()) "Downloading." else "Nothing downloaded."
        }
    }
    private val local = LocalRequests({ memory }, store, search, { _, _ -> null }, clock, updates) { _, error -> throw error }

    private fun id(n: Int) = ConversationId(n.toString().padStart(32, '0'))

    private suspend fun closed(n: Int, request: String, age: Long) {
        val at = clock.wallMillis() - age
        store.save(ConversationSnapshot(id(n), at, at, open = false, testMode = true, records = listOf(CommandRecord(1, at, InputChannel.TEXT, request))))
    }

    // The answer to forgetting a fact that does not exist is the record's answer: the owner's key is in its record's form
    // (review of plan 7B: C1); the memory's writes find no such entry (plan 8E).
    @Test
    fun forgettingAFactThatDoesNotExistNamesItsKeyInItsRecordsForm() = scope.runTest {
        memory.decide = { MemoryCheck.Refused(MemoryRefusal.NO_SUCH_ENTRY) }

        val outcome = local.run(LocalRequest.Forget("the code 482913"), owner, dialogue, emptyMap()) {}

        assertEquals(LocalOutcome.Reply(ConversationTexts.noFact("the code 482913")), outcome)
        assertFalse(outcome.sentence!!.contains("482913"))
        assertTrue(outcome.sentence!!.contains("a one-time code"))
        assertTrue(owner.asked.isEmpty())
    }

    // Spec 22.5.5 (plan 8E): "remember" asks the memory tool's question and writes Kestrel's own revision only after a yes.
    @Test
    fun rememberAsksAndSavesOnlyAfterYes() = scope.runTest {
        owner.answers += Answer.Yes
        assertEquals(LocalOutcome.Reply(ConversationTexts.REMEMBERED), local.run(LocalRequest.Remember("the gate code", "4321"), owner, dialogue, emptyMap()) {})
        assertEquals("Remember this: 'the gate code = 4321'?" to AnswerKind.MEMORY, owner.asked.single())
        assertEquals(listOf(MemoryChange.Remember("the gate code", "4321")), memory.applied.map { it.first.change })
        assertEquals(MemoryAuthor.KESTREL, memory.applied.single().second)

        owner.answers += Answer.No
        assertEquals(LocalOutcome.Reply(ConversationTexts.NOTHING_CHANGED), local.run(LocalRequest.Remember("the door", "blue"), owner, dialogue, emptyMap()) {})
        assertEquals(2, memory.checks.size)
        assertEquals(1, memory.applied.size)
    }

    // Spec 22.5.5 (plan 8E): a store that fails is said as that, never as a change meanwhile; a failed check asks nothing,
    // and a failed write follows the owner's one yes. The failure goes to the report.
    @Test
    fun aStoreThatFailsIsSaidAsAFailure() = scope.runTest {
        val reported = mutableListOf<Throwable>()
        val local = LocalRequests({ memory }, store, search, { _, _ -> null }, clock, updates) { _, error -> reported += error }
        memory.decide = { throw IOException("check") }

        assertEquals(LocalOutcome.Reply(ConversationTexts.MEMORY_FAILED), local.run(LocalRequest.Forget("the gate code"), owner, dialogue, emptyMap()) {})
        assertTrue(owner.asked.isEmpty())

        memory.decide = FakeMemoryWrites().decide
        memory.write = { throw IOException("apply") }
        owner.answers += Answer.Yes
        assertEquals(LocalOutcome.Reply(ConversationTexts.MEMORY_FAILED), local.run(LocalRequest.Remember("the gate code", "4321"), owner, dialogue, emptyMap()) {})
        assertEquals(1, owner.asked.size)
        assertEquals(listOf("check", "apply"), reported.map { it.message })
    }

    // Main spec 22.9.1 (plan 8C): "remember" writes the memory of its input's context, an evaluation session's here, never
    // the owner's; a session that has ended changes nothing.
    @Test
    fun rememberWritesTheMemoryOfItsInputsContext() = scope.runTest {
        val named = mapOf("customizations" to "0123456789abcdef")
        val local = LocalRequests({ options -> if (options == named) session else null }, store, search, { _, _ -> null }, clock, updates) { _, error -> throw error }
        owner.answers += Answer.Yes

        assertEquals(LocalOutcome.Reply(ConversationTexts.REMEMBERED), local.run(LocalRequest.Remember("the gate code", "4321"), owner, dialogue, named) {})
        assertEquals(LocalOutcome.Reply(ConversationTexts.SESSION_ENDED), local.run(LocalRequest.Remember("the door", "blue"), owner, dialogue, emptyMap()) {})

        assertEquals(listOf(MemoryChange.Remember("the gate code", "4321")), session.checks)
        assertEquals(1, session.applied.size)
        assertTrue(memory.checks.isEmpty())
    }

    // "Forget" deletes from its input's context's memory only, and after the session has ended it fails clearly and deletes
    // nothing, also when the owner's memory holds the same fact.
    @Test
    fun forgetDeletesFromTheMemoryOfItsInputsContextOnly() = scope.runTest {
        val named = mapOf("customizations" to "0123456789abcdef")
        val open = LocalRequests({ options -> if (options == named) session else null }, store, search, { _, _ -> null }, clock, updates) { _, error -> throw error }
        owner.answers += Answer.Yes

        assertEquals(LocalOutcome.Reply(ConversationTexts.FORGOTTEN), open.run(LocalRequest.Forget("the gate code"), owner, dialogue, named) {})
        val ended = LocalRequests({ null }, store, search, { _, _ -> null }, clock, updates) { _, error -> throw error }
        assertEquals(LocalOutcome.Reply(ConversationTexts.SESSION_ENDED), ended.run(LocalRequest.Forget("the gate code"), owner, dialogue, named) {})

        assertEquals(listOf(MemoryChange.Remove("the gate code")), session.checks)
        assertEquals(listOf(MemoryChange.Remove("the gate code")), session.applied.map { it.first.change })
        assertTrue(memory.checks.isEmpty())
        assertTrue(memory.applied.isEmpty())
        assertEquals(1, owner.asked.size)
    }

    // The key reaches the memory's writes as the owner said it; the writer finds it folded (MemoryWriterTest.removeFindsAnEntryByItsFoldedKey).
    @Test
    fun forgetPassesTheOwnersKeyToTheWritesAsSaid() = scope.runTest {
        owner.answers += Answer.Yes

        assertEquals(LocalOutcome.Reply(ConversationTexts.FORGOTTEN), local.run(LocalRequest.Forget("đorđe birthday"), owner, dialogue, emptyMap()) {})
        assertEquals(listOf(MemoryChange.Remove("đorđe birthday")), memory.checks)
        assertEquals("Forget 'đorđe birthday'?", owner.asked.single().first)
        assertEquals(1, memory.applied.size)
    }

    // Spec 22.5.5: a change that Kestrel's code refuses asks the owner nothing, and Kestrel says why.
    @Test
    fun aRememberThatKestrelsCodeRefusesAsksNothingAndSaysWhy() = scope.runTest {
        memory.decide = { MemoryCheck.Refused(MemoryRefusal.SECRET) }

        val outcome = local.run(LocalRequest.Remember("my card", "4111 1111 1111 1111"), owner, dialogue, emptyMap()) {}

        assertTrue(owner.asked.isEmpty())
        assertEquals(LocalOutcome.Reply(ConversationTexts.memoryRefused(MemoryRefusal.SECRET)), outcome)
    }

    // Plan 8E: the text channel's "Edit…" gives the entry as the owner wants it, which is asked about again.
    @Test
    fun anEditedEntryIsAskedAboutAgain() = scope.runTest {
        owner.answers += listOf(Answer.Text("the gate code = 4322"), Answer.Yes)

        local.run(LocalRequest.Remember("the gate code", "4321"), owner, dialogue, emptyMap()) {}

        assertEquals(
            listOf(MemoryChange.Remember("the gate code", "4321"), MemoryChange.Edited("the gate code = 4322", "memory/owner.md", null)),
            memory.checks,
        )
        assertEquals("the gate code = 4322", memory.applied.single().first.shown)
    }

    @Test
    fun continueTheConversationAboutXAsksAndSwitchesOnYes() = scope.runTest {
        val request = "Plan the trip to Novi Sad and book a hotel near the river for the long weekend"
        closed(1, request, day)
        dialogue.answers += ChannelAnswer.Yes

        assertEquals(LocalOutcome.Switch(id(1)), local.run(LocalRequest.ContinuePast("the trip"), owner, dialogue, emptyMap()) {})

        val (text, kind) = dialogue.asked.single()
        assertEquals(RequestQuestion.SWITCH, kind)
        assertEquals(ConversationTexts.switchQuestion("Thursday, 19 November", ScreenText.cut(request, LocalRequests.FIRST_REQUEST)), text)
        assertTrue(text.startsWith("Continue the conversation from Thursday, 19 November, about 'Plan the trip"))
    }

    @Test
    fun noAndSilenceChangeNothing() = scope.runTest {
        closed(1, "Plan the trip to Novi Sad", day)
        dialogue.answers += ChannelAnswer.No

        assertEquals(LocalOutcome.Quiet, local.run(LocalRequest.ContinuePast("trip"), owner, dialogue, emptyMap()) {})
        assertEquals(LocalOutcome.Quiet, local.run(LocalRequest.ContinuePast("trip"), owner, dialogue, emptyMap()) {})
        assertEquals(2, dialogue.asked.size)
    }

    @Test
    fun withoutAMatchKestrelSaysSo() = scope.runTest {
        closed(1, "Plan the trip to Novi Sad", day)

        assertEquals(LocalOutcome.Reply(ConversationTexts.NOT_FOUND), local.run(LocalRequest.ContinuePast("the zoo"), owner, dialogue, emptyMap()) {})
        assertTrue(dialogue.asked.isEmpty())
    }

    @Test
    fun withoutATopicTheNewestClosedConversationIsOffered() = scope.runTest {
        closed(1, "Plan the trip to Novi Sad", 2 * day)
        closed(2, "Read my latest SMS", day)
        dialogue.answers += ChannelAnswer.Yes

        assertEquals(LocalOutcome.Switch(id(2)), local.run(LocalRequest.ContinuePast(null), owner, dialogue, emptyMap()) {})
        assertTrue(dialogue.asked.single().first.endsWith("about 'Read my latest SMS'?"))
    }

    // Design 9.7 of sub-project 7: the archive's deleteAll is the whole of "delete history", the logs with the
    // conversations in one transaction (plan 7C's archive), so a no deletes nothing and a yes deletes it all through
    // the store.
    @Test
    fun deleteHistoryAsksAndDeletesTheConversationsAndTheWordsAfterYes() = scope.runTest {
        closed(1, "Ambar dinner", day)
        assertEquals(1, search.search(HistoryQuery("Ambar")).matches.size)
        dialogue.answers += listOf(ChannelAnswer.No, ChannelAnswer.Yes)

        assertEquals(LocalOutcome.Quiet, local.run(LocalRequest.DeleteHistory, owner, dialogue, emptyMap()) {})
        assertEquals(1, store.list().size)
        assertFalse(archive.keyErased)

        assertEquals(LocalOutcome.Deleted(ConversationTexts.HISTORY_DELETED), local.run(LocalRequest.DeleteHistory, owner, dialogue, emptyMap()) {})
        assertTrue(store.list().isEmpty())
        assertTrue(archive.keyErased)
        assertTrue(search.search(HistoryQuery("Ambar")).matches.isEmpty())
        val question = ConversationTexts.DELETE_HISTORY_QUESTION
        assertEquals(Triple(question, RequestQuestion.DELETE_HISTORY, question), dialogue.asked.first())
    }

    // Design 9.7 of sub-project 7: when the archive's transaction does not commit, nothing is deleted (the logs go in
    // the same transaction), every conversation stays, Kestrel says that it couldn't delete the history, and the
    // failure is reported once.
    @Test
    fun deleteHistoryThatTheArchiveCannotCommitKeepsEveryConversationSaysSoAndReportsOnce() = scope.runTest {
        closed(1, "Ambar dinner", day)
        val failure = IOException("the disk failed")
        archive.failures["deleteAll"] = failure
        val reported = mutableListOf<Throwable>()
        val local = LocalRequests({ memory }, store, search, { _, _ -> null }, clock, updates) { _, error -> reported += error }
        dialogue.answers += ChannelAnswer.Yes

        assertEquals(LocalOutcome.Reply(ConversationTexts.HISTORY_NOT_DELETED), local.run(LocalRequest.DeleteHistory, owner, dialogue, emptyMap()) {})
        assertEquals(1, reported.size)
        assertTrue(reported.single() is IOException)
        assertEquals(failure.message, reported.single().message)
        assertEquals(1, store.list().size)
        assertFalse(archive.keyErased)
    }

    // Design 9.2 and 9.6 of sub-project 7: while the index of past conversations is rebuilt, or cannot be read, Kestrel says
    // so and asks nothing.
    @Test
    fun whileTheIndexIsRebuiltOrCannotBeReadContinuingAPastConversationSaysSoAndAsksNothing() = scope.runTest {
        closed(1, "Plan the trip to Novi Sad", day)
        // The store has written the index; then it is lost.
        store.list()
        archive.shards.clear()
        archive.closedIdsGate = CompletableDeferred()
        val sentences = mapOf(null to ConversationTexts.REBUILDING_PAST, IOException("the disk failed") to ConversationTexts.PAST_UNAVAILABLE)
        for ((failure, sentence) in sentences) {
            failure?.let { archive.failures["readShards"] = it }
            val restarted = ArchivedConversationStore(archive, backgroundScope) {}
            val local = LocalRequests({ memory }, restarted, HistorySearch(restarted, { 30 }, clock), { _, _ -> null }, clock, updates) { _, error -> throw error }

            assertEquals(LocalOutcome.Reply(sentence), local.run(LocalRequest.ContinuePast("trip"), owner, dialogue, emptyMap()) {})
        }
        assertTrue(dialogue.asked.isEmpty())
    }

    @Test
    fun aMemoryRequestsQuestionAndAnswerGoIntoItsRecordRedacted() = scope.runTest {
        val traces = mutableListOf<TraceEntry>()
        owner.answers += Answer.Yes

        local.run(LocalRequest.Remember("the gate code", "482913"), RecordedOwner(owner) { traces += it }, dialogue, emptyMap()) {}

        assertEquals(listOf(TraceEntry.Asked(RecordText.of("Remember this: 'the gate code = 482913'?")), TraceEntry.Answered("yes")), traces)
        assertFalse((traces.first() as TraceEntry.Asked).text.contains("482913"))
        assertEquals(MemoryChange.Remember("the gate code", "482913"), memory.applied.single().first.change)
    }

    // D57: only a yes agrees to the download on a network that counts its data; silence does not.
    @Test
    fun theUpdatesRequestsGiveItsWordsAndOnlyAYesAgreesToTheDownload() = scope.runTest {
        dialogue.answers += listOf(ChannelAnswer.Yes, ChannelAnswer.No)

        assertEquals(LocalOutcome.Reply("Kestrel 1.6.0 is up to date."), local.run(LocalRequest.CheckForUpdates, owner, dialogue, emptyMap()) {})
        val replies = List(3) { local.run(LocalRequest.UpdateKestrel, owner, dialogue, emptyMap()) {}.sentence }

        assertEquals(listOf("Downloading.", "Nothing downloaded.", "Nothing downloaded."), replies)
        assertEquals(List(3) { Triple("Download 68 MB?", RequestQuestion.UPDATE, "Download 68 MB?") }, dialogue.asked)
    }
}
