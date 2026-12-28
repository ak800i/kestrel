package dev.kestrel.agent.memory

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.Harness
import dev.kestrel.agent.Screens
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.guidance.ReplayOutcome
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.tools.Tools
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.safety.SafetySettings
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 11.9 (1.4.1): a replay never uses a value that the recorded run had read, because it may be another one today. */
class RoutineValuesReplayTest {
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
}
