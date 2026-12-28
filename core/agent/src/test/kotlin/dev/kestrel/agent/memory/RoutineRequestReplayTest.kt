package dev.kestrel.agent.memory

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Harness
import dev.kestrel.agent.Screens
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.guidance.Applies
import dev.kestrel.agent.guidance.MemoryEntry
import dev.kestrel.agent.guidance.MemoryFile
import dev.kestrel.agent.guidance.ReplayOutcome
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.tools.Tools
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.safety.SafetySettings
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 11.9 (1.4.1): a replay never uses a value that the recorded run had read, because it may be another one today. */
class RoutineRequestReplayTest {
    private val request = "Set an alarm for my first meeting tomorrow"
    private val fail = call("fail", null, null, null, "reason" to "The agent took over.")
    private val settings = AgentSettings(safety = SafetySettings(testMode = false), datamarking = false)

    private fun meeting(time: String) = DataResult.Ok(listOf(DataLine("event", listOf(DataField("title", "Stand-up"), DataField("time", time)))))

    @Test
    fun aTaskThatLookedUpItsAlarmsTimeLeavesNoRecording() = runTest {
        val harness = Harness(
            Screens.chats(),
            listOf(
                call("list_events", null, null, null, "from" to "2026-11-21", "to" to "2026-11-21"),
                call("set_alarm", null, null, null, "hour" to 7, "minute" to 30, "date" to "tomorrow"),
                call("finish", null, null, null, "summary" to "Your alarm is set.", "evidence" to listOf(mapOf("step" to 2))),
            ),
            settings,
        )
        harness.data.answer("list_events", meeting("08:00"))
        harness.data.answer("set_alarm", DataResult.Ok(listOf(DataLine("The alarm rings at 07:30.", emptyList()))))

        val report = harness.run(request)

        assertEquals(EndReason.FINISHED, report.end)
        assertNull(report.recording?.steps?.map { "${it.tool} ${it.arguments}" }?.toString(), report.recording)
    }

    @Test
    fun aRoutineOfAnEarlierVersionNeverSetsTheTimeThatItsRecordingRead() = runTest {
        val routine = Routine(
            "Meeting alarm", listOf("set an alarm for my first meeting tomorrow"), emptyList(),
            listOf(
                RoutineStep(Tools.LIST_EVENTS, arguments = buildJsonObject { put("from", "2026-11-21"); put("to", "2026-11-21") }),
                RoutineStep(Tools.SET_ALARM, arguments = buildJsonObject { put("hour", 7); put("minute", 30); put("date", "tomorrow") }),
            ),
        )
        val harness = Harness(Screens.chats(), listOf(fail), settings).apply { guidance.routines = listOf(FakeGuidance.pinned(routine)) }
        // Tomorrow's first meeting is another one now.
        harness.data.answer("list_events", meeting("10:00"))
        harness.data.answer("set_alarm", DataResult.Ok(listOf(DataLine("The alarm rings at 07:30.", emptyList()))))

        harness.run(TaskRequest(Harness.ID, request, emptySet()))

        val lines = harness.goal.events.filterIsInstance<TurnEvent.ResultSent>().mapNotNull { it.body }
        assertTrue("$lines", harness.data.calls.isEmpty())
        assertEquals(1, harness.model.requests.size)
        assertEquals(ReplayOutcome.NotCounted, harness.guidance.uses.recorded.single().routine!!.outcome)
    }

    @Test
    fun aRoutineWhoseTimeTheOwnerSaysReplaysWithoutTheModel() = runTest {
        val routine = Routine(
            "Morning alarm", listOf("get me up at half past seven tomorrow"), emptyList(),
            listOf(RoutineStep(Tools.SET_ALARM, arguments = buildJsonObject { put("hour", 7); put("minute", 30); put("date", "tomorrow") })),
        )
        val harness = Harness(Screens.chats(), emptyList(), settings).apply { guidance.routines = listOf(FakeGuidance.pinned(routine)) }
        harness.data.answer("set_alarm", DataResult.Ok(listOf(DataLine("The alarm rings at 07:30.", emptyList()))))

        val report = harness.run(TaskRequest(Harness.ID, "Get me up at half past seven tomorrow", emptySet()))

        assertEquals(EndReason.FINISHED, report.end)
        assertEquals(1, harness.data.calls.size)
        assertTrue(harness.model.requests.isEmpty())
    }

    private suspend fun replay(routine: Routine, screen: ScreenSnapshot, request: String, names: Set<String> = emptySet(), setup: Harness.() -> Unit = {}): Harness =
        Harness(screen, listOf(fail), settings).apply {
            guidance.routines = listOf(FakeGuidance.pinned(routine))
            setup()
            run(TaskRequest(Harness.ID, request, names))
        }

    // Review of 1.4.1, 1: the matcher took "Ivana" for the phrasing's "Ivan", and a number for one with another last digit.
    @Test
    fun aNameOrANumberThatIsOnlyLikeTheRoutinesRunsNoStep() = runTest {
        fun sms(number: String) = RoutineStep(Tools.COMPOSE_SMS, arguments = buildJsonObject { put("number", number); put("text", "hello") })
        val chats = Screens.chats("Ivan", "Ivana")
        val row = chats.elements.first { it.label == "Ivan" }
        val open = RoutineStep(Tools.TAP, key = row.key, label = "Ivan", className = row.className, arguments = tap)
        val ivan = Routine("Ivan", listOf("open the chat with ivan"), emptyList(), listOf(open))
        val number = Routine("Hello", listOf("text hello to 0641234567"), emptyList(), listOf(sms("0641234567")))

        assertTrue(replay(ivan, chats, "Open the chat with Ivana").screen.actions.isEmpty())
        assertEquals(1, replay(ivan, chats, "Open the chat with Ivan").screen.actions.size)
        assertTrue(replay(number, chats, "Text hello to 0641234568").data.calls.isEmpty())
        val sent = replay(number, chats, "Text hello to 0641234567") {
            data.answer(Tools.COMPOSE_SMS, DataResult.Ok(emptyList()))
            owner.confirms += ConfirmEnd.YES
        }
        assertEquals("${sent.reports}", listOf(Tools.COMPOSE_SMS), sent.data.calls)
    }

    // The same for a slot: neither the contact's name nor an alias of memory is found by likeness.
    @Test
    fun aSlotTakesNoNameThatIsOnlyLikeAContactOrAnAlias() = runTest {
        val chats = Screens.chats("Ivan", "Marko")
        val row = chats.elements.first { it.label == "Ivan" }
        val open = Routine(
            "Open", listOf("open the chat with {contact}"), listOf(Slot("contact", SlotType.CONTACT)),
            listOf(RoutineStep(Tools.TAP, key = row.key, label = "Ivan", className = row.className, arguments = tap, labelSlot = "contact")),
        )
        val alias = listOf(MemoryFile("memory/owner.md", "r1", "owner", Applies.Always, false, false, listOf(MemoryEntry.Alias("Ivana", "contact Marko"))))

        assertTrue(replay(open, chats, "Open the chat with Ivana", setOf("Ivan", "Marko")).screen.actions.isEmpty())
        val named = replay(open, chats, "Open the chat with Ivan", setOf("Ivan", "Marko")) { guidance.memory = alias }
        assertEquals(row.key, (named.screen.actions.single() as ScreenAction.Tap).key)
    }

    @Test
    fun aDestinationThatIsOnlyLikeAnAliasStaysAsTheOwnerSaidIt() = runTest {
        val drive = Routine(
            "Drive", listOf("drive to {place}"), listOf(Slot("place", SlotType.PLACE)),
            listOf(RoutineStep(Tools.NAVIGATE, arguments = buildJsonObject { put("app", "waze"); put("to", "{place}") })),
        )
        val alias = listOf(MemoryFile("memory/owner.md", "r1", "owner", Applies.Always, false, false, listOf(MemoryEntry.Alias("Ivana", "Fixture Street 12"))))
        val harness = replay(drive, Screens.chats(), "Drive to Ivan") {
            guidance.memory = alias
            data.answer(Tools.NAVIGATE, DataResult.Ok(emptyList()))
        }

        assertEquals(listOf("Ivan"), harness.data.names)
    }

    // Review of 1.4.1, 4: a row's button has no name of its own, so another row's stands in its place another day.
    @Test
    fun anElementThatIsNotUniqueOnItsScreenIsNeverPressed() = runTest {
        fun screen(rows: Int, clickable: Boolean = false, label: String = "Join") = ScreenBuilder.screen(Screens.MESSENGER) {
            val list = list("Messages", 300, 2000, viewId = "messages")
            repeat(rows) { index -> button(label, 320 + index * 140, parent = if (clickable) row("Row $index", 320 + index * 140, list) else list) }
        }
        fun routine(on: ScreenSnapshot, label: String) = Routine(
            "Press", listOf("press $label"), emptyList(),
            listOf(RoutineStep(Tools.TAP, key = on.elements.first { it.label == label }.key, label = label, className = "android.widget.Button", arguments = tap)),
        )
        val alone = ScreenBuilder.screen(Screens.MESSENGER) { button("Join", 320) }
        val two = ScreenBuilder.screen(Screens.MESSENGER) { repeat(2) { button("Join", 320 + it * 140) } }

        for ((screen, label) in listOf(screen(1) to "Join", screen(1, clickable = true, "Reschedule") to "Reschedule", screen(2) to "Join", two to "Join")) {
            val harness = replay(routine(screen, label), screen, "Press $label")
            assertTrue("$screen", harness.screen.actions.isEmpty())
            assertEquals(ReplayOutcome.NotCounted, harness.guidance.uses.recorded.single().routine!!.outcome)
            assertTrue(harness.requestText(0).contains("its element is one of several like it"))
        }
        assertEquals(1, replay(routine(alone, "Join"), alone, "Press join").screen.actions.size)
    }

    private companion object {
        val tap = buildJsonObject { put("target", 1); put("reason", "press it"); put("category", "reading") }
    }
}
