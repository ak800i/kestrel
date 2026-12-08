package dev.kestrel.app.debug

import dev.kestrel.agent.Agent
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.TaskRequest
import dev.kestrel.agent.UseRecordings
import dev.kestrel.agent.goal.NoGoal
import dev.kestrel.agent.goal.NoHistory
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.port.HandOverEnd
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.testing.FakeOwner
import dev.kestrel.agent.testing.FakeRecentContacts
import dev.kestrel.agent.testing.FakeScreen
import dev.kestrel.agent.testing.FakeScreenshotConsent
import dev.kestrel.app.customization.CustomizationSpace
import dev.kestrel.app.customization.EvaluationSpaces
import dev.kestrel.app.customization.RoundCustomizations
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.app.settings.AdvancedSettings
import dev.kestrel.conversation.goal.RoundGuidance
import dev.kestrel.conversation.goal.RoundSetup
import dev.kestrel.conversation.goal.RoundStart
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import dev.kestrel.safety.HandOverKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The A71 session's stand-in round (`voice-task`; design 14.4 of sub-project 7). */
@OptIn(ExperimentalCoroutinesApi::class)
class StandInRoundTest {
    @Test
    fun aStandInRoundTakesItsSecondsAndItsWholeReplyOfAnyLengthIsTheGoalsFinalWords() = runTest {
        // As long as the A71 session's story, far beyond what a model may give as its summary or a failure's reason.
        val reply = "Once upon a time a kestrel hovered over a quiet field. ".repeat(9).trimEnd().take(STORY)
        assertEquals(STORY, reply.length)
        val standIn = StandInRound(customizations(), seconds = 3, reply = reply)

        val setup = standIn.prepare(RoundStart(1, emptyMap(), FakeOwner(), NoGoal, NoHistory, ModelChoice.Auto, RoundGuidance.PinFirst)) as RoundSetup.Ready
        // Plan 6C's whole-plan review, Minor 2: its rounds mark untrusted text as Kestrel's default says.
        assertEquals(AdvancedSettings.DATAMARKING_DEFAULT, setup.settings.datamarking)
        var report: TaskReport? = null
        Agent(setup.ports, setup.settings, UseRecordings(Dispatchers.Unconfined)).run(TaskRequest(setup.taskId, "Read me the news")) { report = it }

        val ended = report!!
        assertEquals(EndReason.FINISHED, ended.end)
        assertTrue("The round ended after $currentTime ms", currentTime >= 3_000)
        assertEquals(reply, standIn.sentence(ended))
        // Any other end keeps Kestrel's own words for it.
        assertEquals("Cancelled. I didn't change anything.", standIn.sentence(TaskReport(EndReason.CANCELLED)))
    }

    // Plan 7F's Task 14, Step 8a: with a hand-over, the round first hands the owner a payment step, which opens no page,
    // touches nothing on the phone, and after his Continue the round finishes with the reply as without it.
    @Test
    fun aStandInRoundWithAHandOverHandsTheOwnerAPaymentStepAndFinishesAfterHisContinue() = runTest {
        val standIn = StandInRound(customizations(), seconds = 2, reply = "Done.", handOver = true)
        val owner = FakeOwner().apply { handOverEnds += HandOverEnd.CONTINUED }

        val setup = standIn.prepare(RoundStart(1, emptyMap(), owner, NoGoal, NoHistory, ModelChoice.Auto, RoundGuidance.PinFirst)) as RoundSetup.Ready
        var report: TaskReport? = null
        Agent(setup.ports, setup.settings, UseRecordings(Dispatchers.Unconfined)).run(TaskRequest(setup.taskId, "Pay the bill")) { report = it }

        assertEquals(listOf(HandOverKind.PAYMENT), owner.handOvers.map { it.kind })
        assertEquals(EndReason.FINISHED, report!!.end)
        assertEquals(emptyList<ScreenAction>(), (setup.ports.screen as FakeScreen).actions)
        assertEquals("Done.", standIn.sentence(report!!))
    }

    // Review m7 of the re-check of plan 8C's fix rounds: the stand-in round takes its context by the rule of every round,
    // so a session that is not open refuses it, for a command's first round and for "save that as" alike, and an open
    // session's round runs in that session.
    @Test
    fun aStandInRoundOfASessionThatIsNotOpenIsRefusedAsARealOne() = runTest {
        val customizations = customizations()
        val standIn = StandInRound(customizations, seconds = 1, reply = "Done.")
        val named = mapOf(RoundCustomizations.OPTION to SESSION)
        fun start(guidance: RoundGuidance, options: Map<String, String> = emptyMap()) =
            RoundStart(1, options, FakeOwner(), NoGoal, NoHistory, ModelChoice.Auto, guidance)

        assertEquals(RoundCustomizations.SESSION_ENDED, standIn.prepare(start(RoundGuidance.PinFirst, named)))
        assertEquals(RoundCustomizations.SESSION_ENDED, standIn.prepare(start(RoundGuidance.Routine(CustomizationContext.Evaluation(SESSION)))))
        assertEquals(RoundCustomizations.SESSION_ENDED, standIn.prepare(start(RoundGuidance.PinFirst, mapOf(RoundCustomizations.OPTION to "../owner"))))
        val session = CustomizationContext.Evaluation(SESSION)
        customizations.evaluations = EvaluationSpaces { id -> space(session).takeIf { id == SESSION } }

        assertEquals(session, (standIn.prepare(start(RoundGuidance.PinFirst, named)) as RoundSetup.Ready).context)
        assertEquals(CustomizationContext.Owner, (standIn.prepare(start(RoundGuidance.PinFirst)) as RoundSetup.Ready).context)
    }

    // voice-task's answer names the payment step only when the round hands one over, and never the reply's words.
    @Test
    fun voiceTasksAnswerSaysWhetherTheRoundHandsOverAPaymentStep() {
        assertEquals(
            "each goal's round now takes 2 s and then answers with a reply of 5 characters, until voice-task -Clear or the " +
                "end of Kestrel's process",
            StandInRound.answer(2, 5, handOver = false),
        )
        assertEquals(
            "each goal's round now takes 2 s, first hands the owner a payment step, and then answers with a reply of 5 " +
                "characters, until voice-task -Clear or the end of Kestrel's process",
            StandInRound.answer(2, 5, handOver = true),
        )
    }

    private fun space(context: CustomizationContext) =
        CustomizationSpace(context, testStore(context, MemoryRows(), { 0L }), FakeRecentContacts(), FakeScreenshotConsent(), CustomizationsFolder.NONE, { false }) { RoundOverrides.NONE }

    private fun TestScope.customizations() = RoundCustomizations(space(CustomizationContext.Owner), backgroundScope) { _, _ -> }

    private companion object {
        const val STORY = 478
        const val SESSION = "0123456789abcdef"
    }
}
