package dev.kestrel.conversation.goal

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.ChecklistItem
import dev.kestrel.agent.goal.CreditLimit
import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.goal.ResumeCause
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.SteerChannel
import dev.kestrel.agent.goal.TraceEntry
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.context.ContextBlock
import dev.kestrel.conversation.context.RecordBuilder
import dev.kestrel.conversation.model.AppUse
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.DataNote
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.model.RecordLine
import dev.kestrel.conversation.model.RecordRef
import dev.kestrel.conversation.testing.ManualConversationClock
import dev.kestrel.safety.Category
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A round's request (design 7.1, 7.6, 8.4 and 12.1 of sub-project 7; plan 7A's "Interfaces for 7B"). */
class GoalRequestsTest {
    private val id = ConversationId("0123456789abcdef0123456789abcdef")
    private val limits = GoalLimits(replies = 50, workMinutes = 5, credits = CreditLimit.Credits(10))
    private val earlier = CommandRecord(
        number = 1,
        atWall = ManualConversationClock.BASE,
        channel = InputChannel.VOICE,
        request = "Send Ana the photo",
        lines = listOf(
            RecordLine(LineKind.KESTREL_ASKED, "Which Ana?"),
            RecordLine(LineKind.OWNER_ANSWERED, "Ana Jović", InputChannel.VOICE),
            RecordLine(LineKind.OWNER_STEERED, "and Mila too", InputChannel.TEXT),
            RecordLine(LineKind.OWNER_CONTINUED, "continue", InputChannel.TEXT),
        ),
        answer = "Sent.",
        end = EndReason.FINISHED,
        allowance = setOf("sending"),
    )

    private fun plan(record: CommandRecord, earlier: List<CommandRecord>, resume: ResumeCause? = null, continuedAtWall: Long? = null, text: String = record.request, waiting: Int = 0) =
        RoundPlan(
            record, earlier, text, resume, testMode = true, continuedAtWall = continuedAtWall, limits = limits, options = emptyMap(),
            self = RecordRef(id, record.number), zone = ManualConversationClock.BELGRADE, waiting = waiting, stored = {}, model = ModelChoice.Auto,
        )

    @Test
    fun aFirstCommandHasNoBlockAndNoEarlierWords() {
        val first = CommandRecord(1, 0, InputChannel.TEXT, "Turn on Wi-Fi")

        val request = GoalRequests.request(plan(first, emptyList(), text = "Turn on Wi-Fi"), "task-1-0a1b2c3d", setOf("Ana"), ContextBlock.BUDGET, Quoting.OFF)

        // Its own number, by which finish's evidence may name its steps (plan 9A).
        assertEquals(TaskRequest("task-1-0a1b2c3d", "Turn on Wi-Fi", setOf("Ana"), limits = limits, command = 1), request)
    }

    @Test
    fun aLaterCommandGetsTheBlockTheOwnersWordsAndTheCarriedAllowance() {
        val second = CommandRecord(2, 0, InputChannel.TEXT, "And to Marko")

        val request = GoalRequests.request(plan(second, listOf(earlier), text = "And to Marko"), "task-2-0a1b2c3d", emptySet(), ContextBlock.BUDGET, Quoting.OFF)

        assertTrue(request.conversation!!.text.startsWith(TaskRequest.CONVERSATION_HEADER))
        assertEquals(listOf("Send Ana the photo", "Ana Jović", "and Mila too"), request.ownerHistory)
        assertEquals(setOf(Category.SENDING), request.carried)
        assertEquals("And to Marko", request.text)
        assertNull(request.resume)
    }

    // Only the untrusted texts that the block quotes go with the request, without marks or escapes, for the record of a
    // run (spec 16.5): a data note's values, a ledger line's quoted labels and the apps; never the owner's words, Kestrel's
    // own sentences or the model's earlier words, such as its question and its answer.
    @Test
    fun aLaterCommandCarriesOnlyTheUntrustedTextsThatTheBlockQuotes() {
        val second = CommandRecord(2, 0, InputChannel.TEXT, "And to Marko")
        val record = earlier.copy(
            data = listOf(DataNote("list_sms", 2, "from: \"Mila \\\"M\\\" Jović\" · body: \"Gate\\n4410\"", items = 1)),
            apps = listOf(AppUse("Viber", "com.viber.voip")),
            ledger = listOf("turned on \"Wi-Fi hotspot\"", "sent the message to Ana"),
            lines = earlier.lines + RecordLine(LineKind.KESTREL_SAID, "The code is \"7\""),
        )
        for (quoting in listOf(Quoting.OFF, Quoting(marked = true))) {
            val request = GoalRequests.request(plan(second, listOf(record), text = "And to Marko"), "task-2-0a1b2c3d", emptySet(), ContextBlock.BUDGET, quoting)

            assertEquals(setOf("Mila \"M\" Jović", "Gate\n4410", "Viber", "Wi-Fi hotspot"), request.conversationQuoted.toSet())
        }
    }

    @Test
    fun aResumedRoundCarriesTheChecklistTheLedgerAndTheGoalsOwnInputs() {
        val checklist = Checklist(listOf(ChecklistItem("c1", "Open Gmail", ItemState.DONE, step = 2), ChecklistItem("c2", "Archive the newsletters", ItemState.DOING)))
        val goal = CommandRecord(
            number = 2,
            atWall = 0,
            channel = InputChannel.TEXT,
            request = "Archive my newsletters",
            lines = listOf(
                RecordLine(LineKind.OWNER_STEERED, "only the ones from 2025", InputChannel.TEXT),
                RecordLine(LineKind.OWNER_CONTINUED, "continue", InputChannel.VOICE),
                RecordLine(LineKind.OWNER_STEERED, "and the ones from Mila", InputChannel.VOICE),
            ),
            ledger = listOf("opened Gmail"),
            checklist = checklist,
            allowance = setOf("deleting"),
        )

        // The last steer still waits in the goal's inbox, which gives it to the run before its first step.
        val request = GoalRequests.request(plan(goal, listOf(earlier), resume = ResumeCause.INTERRUPTION, waiting = 1), "task-3-0a1b2c3d", emptySet(), ContextBlock.BUDGET, Quoting.OFF)

        assertEquals("Archive my newsletters", request.text)
        assertEquals(ResumeNote(ResumeCause.INTERRUPTION, listOf("opened Gmail"), listOf(Steer("only the ones from 2025", SteerChannel.TYPED))), request.resume)
        assertEquals(checklist, request.checklist)
        assertEquals(listOf("Send Ana the photo", "Ana Jović", "and Mila too", "only the ones from 2025", "continue", "and the ones from Mila"), request.ownerHistory)
        assertEquals(setOf(Category.SENDING), request.carried)
        assertEquals(setOf(Category.DELETING), request.goalAllowance)
        assertTrue(!request.conversation!!.text.contains("Archive my newsletters"))
    }

    // Spec 22.6.2 (plan 8F, change to the design 4): the record keeps each name that skill loaded once, in the order of
    // its first load, also in its stored form, and gives them to a resumed round; a record stored by plan 8E has none.
    @Test
    fun theRecordKeepsEachLoadedNameOnceAndAResumedRoundGetsThem() {
        val traced = listOf("photos", "travel", "photos").fold(CommandRecord(2, 0, InputChannel.TEXT, "Send my photos")) { record, name ->
            RecordBuilder.traced(record, TraceEntry.Loaded(name), InputChannel.TEXT)
        }
        val stored = Json.decodeFromString(CommandRecord.serializer(), Json.encodeToString(CommandRecord.serializer(), traced))
        val older = Json.decodeFromString(CommandRecord.serializer(), """{"number":2,"atWall":0,"channel":"TEXT","request":"Send my photos","secretTyped":true}""")

        val request = GoalRequests.request(plan(stored, emptyList(), resume = ResumeCause.RESTART), "task-3-0a1b2c3d", emptySet(), ContextBlock.BUDGET, Quoting.OFF)

        assertEquals(listOf("photos", "travel"), stored.loaded)
        assertEquals(listOf("photos", "travel"), request.resume!!.loaded)
        assertEquals(emptyList<String>(), older.loaded)
    }

    // Plan 8H, decision 14 (behaviour 16): a command's words are its request and the owner's answers and steering in every
    // round of its goal, never an earlier command's, and no "continue".
    @Test
    fun everyRoundOfAGoalGetsItsCommandsWordsAndNoneOfAnEarlierCommand() {
        val opened = CommandRecord(2, 0, InputChannel.TEXT, "Archive my newsletters")
        val goal = opened.copy(
            lines = listOf(
                RecordLine(LineKind.KESTREL_ASKED, "Which ones?"),
                RecordLine(LineKind.OWNER_ANSWERED, "the old ones", InputChannel.TEXT),
                RecordLine(LineKind.OWNER_STEERED, "only the ones from 2025", InputChannel.TEXT),
                RecordLine(LineKind.OWNER_CONTINUED, "continue", InputChannel.VOICE),
                RecordLine(LineKind.OWNER_STEERED, "and the ones from Mila", InputChannel.VOICE),
            ),
        )

        val first = GoalRequests.request(plan(opened, listOf(earlier)), "task-2-0a1b2c3d", emptySet(), ContextBlock.BUDGET, Quoting.OFF)
        val later = GoalRequests.request(plan(goal, listOf(earlier), resume = ResumeCause.INTERRUPTION), "task-3-0a1b2c3d", emptySet(), ContextBlock.BUDGET, Quoting.OFF)

        assertEquals(listOf("Archive my newsletters"), first.commandWords)
        assertEquals(listOf("Archive my newsletters", "the old ones", "only the ones from 2025", "and the ones from Mila"), later.commandWords)
    }

    @Test
    fun aContinuedConversationsBlockSaysSoWithTheCurrentTestMode() {
        val second = CommandRecord(2, 0, InputChannel.TEXT, "And to Marko")
        val at = ManualConversationClock.BASE

        val request = GoalRequests.request(plan(second, listOf(earlier), continuedAtWall = at), "task-2-0a1b2c3d", emptySet(), ContextBlock.BUDGET, Quoting.OFF)

        assertEquals(ConversationTexts.continuedNote(at, ManualConversationClock.BELGRADE, testMode = true), request.conversation!!.text.lines()[1])
        assertEquals("This conversation was continued on Friday, 20 November 2026; test mode is on now.", request.conversation!!.text.lines()[1])
    }
}
