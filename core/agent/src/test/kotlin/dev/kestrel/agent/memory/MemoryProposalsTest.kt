package dev.kestrel.agent.memory

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Harness
import dev.kestrel.agent.Screens
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.SteerChannel
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.agent.port.Answer
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.tools.Tools
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A memory entry that `finish` proposes (spec 22.8.1; plan 8H, Task 7, "Changes to the design" 14): kept only when each of
 * its words is the owner's in this command (his request, his answers and his steering in every round of its goal) or names
 * a contact that `find_contact` returned for his words, and given to the learning only after a verified finish of a round
 * that may learn from its goal.
 */
class MemoryProposalsTest {
    private val ana = Screens.chat("Ana Petrović", "Hi")

    // A finish after a tap on Ana's row that proposes [memory]; [before] and [after] are the model's steps around the tap.
    private fun finishing(memory: List<String>, before: List<JsonObject> = emptyList(), after: List<JsonObject> = emptyList()): Harness = Harness(
        Screens.chats(),
        before + call("tap", "Ana Petrović", null, null, "reason" to "open the chat", "category" to "reading") + after +
            call("finish", null, null, null, "summary" to "Opened.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Hi"))), "memory" to memory),
    ).apply { screen.onTap("Ana Petrović", ana) }

    private fun Harness.proposed(): List<String> = guidance.learning.proposedMemory.map { it.line }

    // 2. His request's and his answer's words make an entry his; a word that only the screen had drops it.
    @Test
    fun anEntryOfTheOwnersRequestAndAnswerIsKeptAndOneWithAScreensWordIsDropped() = runTest {
        val harness = finishing(
            listOf("Ana → contact Ana Petrović", "Marko → contact Marko Marković"),
            before = listOf(call("ask_user", null, null, null, "question" to "Which Ana?")),
        )
        harness.owner.answers += Answer.Text("Petrović")

        assertEquals(EndReason.FINISHED, harness.run("Open the chat with Ana").end)

        assertEquals(listOf("Ana → contact Ana Petrović"), harness.proposed())
    }

    // 3. A contact's name that find_contact returned for his words counts as his; one that it returned for the model's own
    // query does not.
    @Test
    fun aContactFoundForTheOwnersWordsCountsAndOneFoundForTheModelsQueryDoesNot() = runTest {
        val harness = Harness(
            Screens.chats(),
            listOf(
                call("find_contact", null, null, null, "name" to "Ana"),
                call("find_contact", null, null, null, "name" to "Mila"),
                call(
                    "finish", null, null, null, "summary" to "Found.", "evidence" to listOf(mapOf("step" to 1)),
                    "memory" to listOf("Ana → contact Ana Petrović", "Mila → contact Mila Jovanović"),
                ),
            ),
        )
        harness.data.answer(
            "find_contact",
            DataResult.Ok(listOf(DataLine("contact 1", listOf(DataField("name", "Ana Petrović"))))),
            DataResult.Ok(listOf(DataLine("contact 2", listOf(DataField("name", "Mila Jovanović"))))),
        )

        assertEquals(EndReason.FINISHED, harness.run("Look up Ana in my contacts").end)

        assertEquals(listOf("Ana → contact Ana Petrović"), harness.proposed())
    }

    // 4. An entry's form is not its words: an alias's separator and its value's leading `contact`, and a fact's ` = `. The
    // words of an earlier command of the conversation do not count; his steering of this command and his answer in an
    // earlier round of its goal do.
    @Test
    fun theEntrysFormIsNoWordAndOnlyThisCommandsWordsCount() = runTest {
        val his = setOf("ana", "gate", "blue")
        assertEquals(
            listOf("Ana → contact Ana", "Ana -> Ana", "gate = blue"),
            MemoryProposals.admitted(listOf("Ana → contact Ana", "Ana -> Ana", "gate = blue"), his, emptyList()).map { it.line },
        )
        // `contact` is a word of a fact's value and of a note, which only the owner's words admit.
        assertTrue(MemoryProposals.admitted(listOf("gate = contact blue", "contact Ana"), his, emptyList()).isEmpty())
        assertTrue(MemoryProposals.admitted(listOf(" → ", "="), his, emptyList()).isEmpty())

        val harness = finishing(listOf("Petrović = Jovan", "Mila = chats"))
        var steer = true
        harness.goal.onTake = { if (steer) harness.goal.steering += Steer("and Jovan too", SteerChannel.TYPED).also { steer = false } }
        val request = TaskRequest(
            Harness.ID, "Open the chats", emptySet(),
            ownerHistory = listOf("Text Mila hi"),
            commandWords = listOf("Open the chats", "Petrović"),
        )

        assertEquals(EndReason.FINISHED, harness.run(request).end)

        assertEquals(listOf("Petrović = Jovan"), harness.proposed())
    }

    // 5. An unverified finish, a goal that typed a vault value and a routine's replay propose no memory entry.
    @Test
    fun anUnverifiedFinishAVaultValueAndAReplayProposeNothing() = runTest {
        val unverified = finishing(listOf("Ana = chats"), after = listOf(call("say", null, null, null, "text" to "Almost done.")))
        unverified.owner.onSay = { unverified.screen.current = null }
        assertEquals(EndReason.UNVERIFIED, unverified.run("Open the chats of Ana").end)
        assertTrue(unverified.proposed().isEmpty())

        val secret = finishing(listOf("Ana = chats"))
        secret.goal.earlierSecret = true
        assertEquals(EndReason.FINISHED, secret.run("Open the chats of Ana").end)
        assertEquals(0, secret.guidance.learning.calls)

        val chats = Screens.chats()
        val arguments = buildJsonObject { put("target", 1); put("reason", "go on"); put("category", "reading") }
        val tap = RoutineStep(Tools.TAP, key = chats.elements.first { it.label == "Ana Petrović" }.key, label = "Ana Petrović", arguments = arguments)
        val routine = Routine("Ana", listOf("open the chats of ana petrovic", "show the chats of ana petrovic", "chats of ana petrovic now"), emptyList(), listOf(tap))
        val replayed = finishing(listOf("Ana = chats")).apply { guidance.routines = listOf(FakeGuidance.pinned(routine)) }
        assertEquals(EndReason.FINISHED, replayed.run("Open the chats of Ana Petrović").end)
        assertTrue(replayed.model.requests.isEmpty())
        assertEquals(0, replayed.guidance.learning.calls)
    }

    // 6. A verified finish's admitted entries reach the learning, and the report holds their suggestions before the routes'.
    @Test
    fun aVerifiedFinishsEntriesReachTheLearningAndTheirSuggestionsComeFirst() = runTest {
        val harness = Harness(
            Screens.chats(),
            listOf(
                call("tap", "Ana Petrović", null, null, "reason" to "open the chat", "category" to "reading"),
                call(
                    "finish", null, null, null, "summary" to "Opened.", "evidence" to listOf(mapOf("target" to mapOf("label" to "Hi"))),
                    "notes" to listOf(mapOf("app" to "Kestrel fixtures", "note" to "tap \"Ana Petrović\"")),
                    "memory" to listOf("Ana = chats"),
                ),
            ),
        ).apply { screen.onTap("Ana Petrović", ana) }
        val route = SuggestionRef.Route("s1", Screens.MESSENGER, "Kestrel fixtures", "tap \"Ana Petrović\"", "- tap \"Ana Petrović\"")
        val memory = SuggestionRef.Memory("m1", "owner", "Ana = chats")
        harness.guidance.learning.suggestions = listOf(route)
        harness.guidance.learning.memories = listOf(memory)

        val report = harness.run("Open the chats of Ana")

        assertEquals(listOf("Ana = chats"), harness.proposed())
        assertEquals(listOf(memory, route), report.suggestions)
    }
}
